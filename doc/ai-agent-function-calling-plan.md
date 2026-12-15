# 阶段三：AI Agent 开发 — Function Calling 实施计划

## 目标

在 vllm 网关中实现 Function Calling（工具调用），让 LLM 能自主决定何时调用外部工具，并将工具结果融入回答。

## 架构概览

```
用户提问 → ChatRequest(含 tools) → Provider 转发到 LLM
                                        ↓
                               LLM 返回 tool_calls
                                        ↓
                               AgentService 执行工具
                                        ↓
                               工具结果作为 tool message 回传 LLM
                                        ↓
                               LLM 生成最终文本回答（或继续调工具）
                                        ↓
                               循环直到 finishReason=stop
```

## 核心概念

### Function Calling 循环（ReAct Loop）

1. 用户发消息 + 可用工具列表给 LLM
2. LLM 判断：直接回答 OR 需要调工具
3. 如果 LLM 返回 `tool_calls` → 后端执行对应工具 → 把结果作为 `role=tool` 消息回传
4. LLM 看到工具结果后再判断：继续调工具 OR 生成最终回答
5. 循环直到 `finish_reason=stop`

### OpenAI Function Calling 协议（Qwen/DeepSeek/OpenAI 通用）

**请求**中加 `tools` 字段：
```json
{
  "model": "qwen-plus",
  "messages": [...],
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "getMarketPrice",
        "description": "查询加密货币当前市场价格",
        "parameters": {
          "type": "object",
          "properties": {
            "symbol": { "type": "string", "description": "交易对，如 BTC/USDT" }
          },
          "required": ["symbol"]
        }
      }
    }
  ]
}
```

**响应**中 LLM 返回 `tool_calls`：
```json
{
  "choices": [{
    "message": {
      "role": "assistant",
      "content": null,
      "tool_calls": [{
        "id": "call_abc123",
        "type": "function",
        "function": {
          "name": "getMarketPrice",
          "arguments": "{\"symbol\": \"BTC/USDT\"}"
        }
      }]
    },
    "finish_reason": "tool_calls"
  }]
}
```

**回传工具结果**（在 messages 中加 role=tool）：
```json
{
  "role": "tool",
  "tool_call_id": "call_abc123",
  "content": "{\"symbol\": \"BTC/USDT\", \"price\": 67234.5, \"change24h\": 2.3}"
}
```

---

## 实施任务

### Task 1: 模型层 — 新增 Function Calling 数据模型

**文件：**
- 修改: `vllm/src/main/java/org/vtrade/llm/model/ChatRequest.java`
- 修改: `vllm/src/main/java/org/vtrade/llm/model/ChatMessage.java`
- 修改: `vllm/src/main/java/org/vtrade/llm/model/ChatResponse.java`
- 新增: `vllm/src/main/java/org/vtrade/llm/model/ToolDefinition.java`
- 新增: `vllm/src/main/java/org/vtrade/llm/model/ToolCall.java`

**ChatRequest 新增字段：**
```java
/** 可用工具列表（Function Calling） */
private List<ToolDefinition> tools;
```

**ChatMessage 新增字段：**
```java
/** tool_calls（assistant 消息携带的工具调用请求） */
private List<ToolCall> toolCalls;

/** tool_call_id（tool 角色消息必须携带，关联到 assistant 的 tool_calls[].id） */
private String toolCallId;
```

**ChatResponse 新增字段：**
```java
/** 工具调用请求（LLM 要求调用工具时返回） */
private List<ToolCall> toolCalls;
```

**ToolDefinition（工具定义）：**
```java
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ToolDefinition {
    private String type;              // 固定 "function"
    private FunctionDef function;     // 函数定义

    @Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
    public static class FunctionDef {
        private String name;                    // 函数名
        private String description;             // 函数描述（LLM 看到的）
        private Map<String, Object> parameters; // JSON Schema 参数定义
    }

    public static ToolDefinition function(String name, String description,
                                           Map<String, Object> parameters) {
        return ToolDefinition.builder()
                .type("function")
                .function(FunctionDef.builder()
                        .name(name).description(description)
                        .parameters(parameters).build())
                .build();
    }
}
```

**ToolCall（工具调用）：**
```java
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ToolCall {
    private String id;            // 调用 ID（如 "call_abc123"）
    private String type;          // 固定 "function"
    private FunctionCall function;

    @Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
    public static class FunctionCall {
        private String name;       // 函数名
        private String arguments;  // JSON 字符串参数
    }
}
```

---

### Task 2: Provider 层 — 支持 tools 参数和 tool_calls 解析

**文件：**
- 修改: `vllm/src/main/java/org/vtrade/llm/provider/OpenAiCompatibleProvider.java`

**改动点：**

1. `buildRequestBody()` — 当 `request.getTools()` 不为空时，将 tools 序列化到请求 body
2. `parseChatResponse()` — 解析响应中的 `tool_calls` 和 `finish_reason=tool_calls`
3. `extractContentFromChunk()` — 流式模式下解析 delta 中的 `tool_calls`

**buildRequestBody 改动：**
```java
if (request.getTools() != null && !request.getTools().isEmpty()) {
    body.put("tools", request.getTools());
}
```

**parseChatResponse 改动 — 提取 tool_calls：**
```java
// 在解析 choices[0].message 时增加：
List<Map<String, Object>> rawToolCalls = (List<Map<String, Object>>) message.get("tool_calls");
if (rawToolCalls != null) {
    List<ToolCall> toolCalls = new ArrayList<>();
    for (Map<String, Object> tc : rawToolCalls) {
        Map<String, Object> fn = (Map<String, Object>) tc.get("function");
        toolCalls.add(ToolCall.builder()
                .id((String) tc.get("id"))
                .type((String) tc.get("type"))
                .function(ToolCall.FunctionCall.builder()
                        .name((String) fn.get("name"))
                        .arguments((String) fn.get("arguments"))
                        .build())
                .build());
    }
    response.toolCalls(toolCalls);
}
```

---

### Task 3: Agent 服务层 — 工具注册与执行循环

**文件：**
- 新增: `vllm/src/main/java/org/vtrade/llm/service/AgentService.java`
- 新增: `vllm/src/main/java/org/vtrade/llm/service/ToolHandler.java`（接口）
- 新增: `vllm/src/main/java/org/vtrade/llm/service/ToolRegistry.java`

**ToolHandler（工具处理器接口）：**
```java
public interface ToolHandler {
    /** 工具名称，对应 ToolDefinition.function.name */
    String getName();

    /** 执行工具，返回 JSON 字符串结果 */
    String execute(Map<String, Object> arguments);
}
```

**ToolRegistry（工具注册表）：**
```java
@Service
public class ToolRegistry {
    private final Map<String, ToolHandler> handlers = new ConcurrentHashMap<>();
    private final Map<String, ToolDefinition> definitions = new ConcurrentHashMap<>();

    /** 注册工具 */
    public void register(ToolHandler handler, ToolDefinition definition);

    /** 执行工具 */
    public String execute(String toolName, Map<String, Object> args);

    /** 获取所有已注册的工具定义（传给 LLM 的） */
    public List<ToolDefinition> getAllDefinitions();

    /** 获取指定工具的定义 */
    public ToolDefinition getDefinition(String name);
}
```

**AgentService（核心 — Function Calling 循环）：**
```java
@Service
public class AgentService {
    @Autowired private AiGatewayService gatewayService;
    @Autowired private ToolRegistry toolRegistry;
    @Autowired private LlmProperties properties;

    /**
     * Agent 聊天（非流式）
     * 循环: LLM → tool_calls → 执行 → 回传 → LLM → ... → 最终回答
     */
    public Mono<ChatResponse> agentChat(ChatRequest request) {
        if (request.getTools() == null || request.getTools().isEmpty()) {
            request.setTools(toolRegistry.getAllDefinitions());
        }
        return agentLoop(request, 0);
    }

    private Mono<ChatResponse> agentLoop(ChatRequest request, int iteration) {
        int maxIterations = properties.getAgent().getMaxIterations();
        if (iteration >= maxIterations) {
            return Mono.just(buildStopResponse("工具调用次数超限（" + maxIterations + "）"));
        }
        return gatewayService.chat(request).flatMap(response -> {
            if (response.getToolCalls() == null || response.getToolCalls().isEmpty()) {
                return Mono.just(response); // LLM 给出最终文本回答
            }
            // 把 assistant 的 tool_calls 消息加入历史
            ChatMessage assistantMsg = ChatMessage.builder()
                    .role("assistant")
                    .content(null)
                    .toolCalls(response.getToolCalls())
                    .build();
            request.getMessages().add(assistantMsg);

            // 执行每个 tool_call，加入 tool 消息
            for (ToolCall tc : response.getToolCalls()) {
                String result = toolRegistry.execute(
                        tc.getFunction().getName(),
                        parseArgs(tc.getFunction().getArguments()));
                request.getMessages().add(ChatMessage.builder()
                        .role("tool")
                        .toolCallId(tc.getId())
                        .content(result)
                        .build());
            }
            // 继续循环
            return agentLoop(request, iteration + 1);
        });
    }
}
```

---

### Task 4: 实现具体工具（精确定义 + 通用 Shell）

分两类工具：

**A. 精确工具（默认启用，安全可控）**

**文件：**
- 新增: `vllm/src/main/java/org/vtrade/llm/tool/MarketPriceTool.java`
- 新增: `vllm/src/main/java/org/vtrade/llm/tool/MarketNewsTool.java`
- 新增: `vllm/src/main/java/org/vtrade/llm/tool/KnowledgeSearchTool.java`

**MarketPriceTool（行情查询）：**
- 调用 CoinGecko 公开 API（免费，无需 API Key）
- `GET https://api.coingecko.com/api/v3/simple/price?ids=bitcoin&vs_currencies=usd&include_24hr_change=true`
- 返回：当前价格、24h 涨跌幅

**MarketNewsTool（新闻检索）：**
- 调用 CryptoCompare 新闻 API（免费层级）
- 返回：最近相关新闻标题和摘要

**KnowledgeSearchTool（知识库检索）：**
- 复用现有 `KnowledgeService.search()`
- 让 Agent 能检索已上传的知识库文档

---

**B. 通用 Shell 工具（默认关闭，像 Claude Code 一样执行任意命令）**

**文件：**
- 新增: `vllm/src/main/java/org/vtrade/llm/tool/ShellTool.java`
- 修改: `vllm/src/main/java/org/vtrade/llm/config/LlmProperties.java` — 新增 agent 配置
- 修改: `vllm/src/main/resources/application.yml` — 新增 agent 配置

**设计理念：**

像 Claude Code / Cursor 那样，给 LLM 一个 "万能工具"——执行任意 Shell 命令。LLM 自己判断需要 `curl`、`cat`、`pip install` 还是写脚本执行。这不是"LLM 发明工具"，而是开发者定义了一个足够通用的工具，让 LLM 能操作本地系统。

**⚠️ 安全约束（重要）：**

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `vllm.agent.shell-enabled` | `false` | 默认关闭，生产环境永远不开 |
| `vllm.agent.shell-timeout` | `30` | 单条命令超时 30 秒 |
| `vllm.agent.shell-blocked` | `rm, mkfs, dd, shutdown, reboot` | 命令黑名单 |

**application.yml 配置：**
```yaml
vllm:
  agent:
    shell-enabled: false         # 开启后 LLM 可执行任意 shell 命令（危险！仅开发调试用）
    shell-timeout: 30            # 单条命令超时秒数
    shell-blocked: rm,mkfs,dd,shutdown,reboot,halt  # 禁止执行的命令前缀
    max-iterations: 5            # 工具调用最大循环次数
```

**LlmProperties 新增 AgentConfig：**
```java
@Data
public static class AgentConfig {
    /** 是否启用通用 Shell 工具（默认关闭，危险！） */
    private boolean shellEnabled = false;

    /** Shell 命令超时秒数 */
    private int shellTimeout = 30;

    /** 禁止执行的命令前缀（逗号分隔） */
    private String shellBlocked = "rm,mkfs,dd,shutdown,reboot,halt";

    /** 工具调用最大循环次数 */
    private int maxIterations = 5;
}
```

**ShellTool 实现：**
```java
/**
 * 通用 Shell 执行工具
 *
 * 像 Claude Code 一样，让 LLM 能在本地执行任意命令。
 * 通过配置 vllm.agent.shell-enabled=true 开启（默认关闭）。
 *
 * 安全机制：
 * 1. 配置开关：默认关闭，生产环境永远不开
 * 2. 命令黑名单：rm/mkfs/dd 等危险命令直接拒绝
 * 3. 超时限制：单条命令 30 秒超时
 * 4. 输出截断：超过 10000 字符的输出截断
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "vllm.agent.shell-enabled", havingValue = "true")
public class ShellTool implements ToolHandler {

    @Autowired
    private LlmProperties properties;

    @Override
    public String getName() { return "executeShell"; }

    @Override
    public String execute(Map<String, Object> arguments) {
        String command = (String) arguments.get("command");
        if (command == null || command.trim().isEmpty()) {
            return error("command 参数不能为空");
        }

        // 1. 命令黑名单检查
        String blocked = properties.getAgent().getShellBlocked();
        for (String banned : blocked.split(",")) {
            if (command.trim().startsWith(banned.trim())) {
                return error("命令被禁止: " + banned);
            }
        }

        // 2. 执行命令（带超时）
        int timeout = properties.getAgent().getShellTimeout();
        log.warn("[ShellTool] 执行命令: {} (timeout={}s)", command, timeout);

        try {
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", command);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            String output = new String(process.getInputStream().readAllBytes());
            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);

            if (!finished) {
                process.destroyForcibly();
                return error("命令超时（" + timeout + "s）");
            }

            // 3. 截断过长输出
            if (output.length() > 10000) {
                output = output.substring(0, 10000) + "\n... (输出截断，共 " + output.length() + " 字符)";
            }

            return output;
        } catch (Exception e) {
            return error("执行失败: " + e.getMessage());
        }
    }
}
```

**ShellTool 的 ToolDefinition：**
```java
ToolDefinition.function(
    "executeShell",
    "在本地 shell 执行任意命令（如 curl/cat/grep/python3 等）。可用于查询 API、读取文件、执行脚本等。",
    Map.of(
        "type", "object",
        "properties", Map.of(
            "command", Map.of(
                "type", "string",
                "description", "要执行的 shell 命令，如 'curl -s https://api.example.com'"
            )
        ),
        "required", List.of("command")
    )
)
```

**开启后的能力示例（LLM 自主决定）：**

| 用户提问 | LLM 可能执行的命令 |
|---------|-------------------|
| "查一下 BTC 价格" | `curl -s https://api.coingecko.com/api/v3/simple/price?ids=bitcoin&vs_currencies=usd` |
| "看看本地有没有装 python3" | `which python3 && python3 --version` |
| "分析这个日志文件" | `tail -100 /var/log/app.log \| grep ERROR` |
| "写个脚本测试 API" | `cat > /tmp/test.py << 'EOF'\n...\nEOF\npython3 /tmp/test.py` |

**工具自动注册：** Spring `@PostConstruct` 时扫描所有 `ToolHandler` Bean，自动注册到 `ToolRegistry`。ShellTool 因 `@ConditionalOnProperty` 默认不注册。

---

### Task 5: API 端点 + 前端 Agent 聊天视图

**后端文件：**
- 修改: `vllm/src/main/java/org/vtrade/llm/controller/ChatController.java`
  - 新增 `POST /api/v1/chat/agent` — Agent 模式非流式聊天
  - 新增 `POST /api/v1/chat/agent/stream` — Agent 模式流式聊天
- 修改: `vllm/src/main/java/org/vtrade/llm/service/AiGatewayService.java`
  - 新增 `agentChat()` / `agentChatStream()` 方法

**前端文件：**
- 修改: `chat-ui/src/stores/chat.js` — 新增 `sendAgent()` 方法
- 修改: `chat-ui/src/views/ChatView.vue` 或新增 `AgentChatView.vue`
  - Agent 模式开关（开启后显示工具调用过程）
  - 显示中间步骤：`🔧 调用工具 getMarketPrice("BTC/USDT") → 返回价格 67234.5`

---

### Task 6: 编译验证 + 集成测试

- 后端 `mvn compile`
- 前端 `npm run build`
- 手动测试：Agent 模式提问 "BTC 现在多少钱" → 验证 LLM 自主调用 getMarketPrice 工具

---

## 实施顺序与依赖

```
Task 1 (模型层)
    ↓
Task 2 (Provider 层)
    ↓
Task 3 (Agent 服务层)
    ↓
Task 4 (具体工具)
    ↓
Task 5 (API + 前端)
    ↓
Task 6 (验证)
```

## 工具体系总览

| 工具 | 类型 | 默认状态 | 能力 |
|------|------|---------|------|
| `getMarketPrice` | 精确工具 | 始终启用 | 查询加密货币价格（CoinGecko API） |
| `getMarketNews` | 精确工具 | 始终启用 | 查询加密货币新闻 |
| `searchKnowledge` | 精确工具 | 始终启用 | 检索知识库（复用 RAG） |
| `executeShell` | 通用工具 | **默认关闭** | 执行任意 Shell 命令（`vllm.agent.shell-enabled=true` 开启） |

**安全原则**：精确工具是白名单模式（只能做定义好的事），Shell 工具是黑名单模式（能做任何事，但禁止危险命令）。生产环境永远不开 Shell 工具。

---

## 关键约束

- Java 11 + Spring Boot 2.7 + WebFlux
- OpenAI 兼容协议（Qwen/DeepSeek/OpenAI 都支持 Function Calling）
- 最大工具调用循环 5 次（可配置 `vllm.agent.max-iterations`）
- 工具执行超时 30 秒
- Shell 工具默认关闭（`vllm.agent.shell-enabled=false`），仅开发调试用
- Shell 工具命令黑名单：rm/mkfs/dd/shutdown/reboot/halt
- Agent 非流式优先（流式 Agent 需要处理 tool_calls 中断流再恢复，复杂度高，后续迭代）
