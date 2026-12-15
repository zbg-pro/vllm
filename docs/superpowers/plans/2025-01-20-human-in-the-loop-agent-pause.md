# Human-in-the-Loop (Agent 自主暂停询问) 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 Agent 在对话过程中自主判断何时需要暂停询问人类确认，通过调用 `askHuman` 工具实现关键决策点的人类审批，而非硬编码的阶段状态机。

**Architecture:** 新增 `AskHumanTool` 作为特殊工具，Agent 在推理过程中自主决定调用时机。`AgentService.agentLoop` 检测到该工具调用后暂停循环，返回 `finishReason: "needs_human_input"` 给前端。前端展示问题卡片和选项，用户回答后调用 `/chat/resume` 接口恢复循环。

**Tech Stack:** Spring Boot 3.3.5 + WebFlux, Java 17, Lombok, Jackson, JUnit 5, reactor-test, Vue 3

## Global Constraints

- Java 版本: 17
- Spring Boot 版本: 3.3.5
- 响应式编程: WebFlux + Reactor
- 测试框架: JUnit 5 + reactor-test
- JSON 处理: Jackson
- 前端框架: Vue 3 + Composition API

---

## 文件结构

| 文件路径 | 职责 |
|----------|------|
| `src/main/java/org/vtrade/llm/tool/AskHumanTool.java` | 新增 - 人类询问工具，Agent 调用后暂停循环 |
| `src/main/java/org/vtrade/llm/model/HumanQuestion.java` | 新增 - 人类问题数据模型 |
| `src/main/java/org/vtrade/llm/model/ResumeRequest.java` | 新增 - 恢复对话请求模型 |
| `src/main/java/org/vtrade/llm/service/PendingHumanSession.java` | 新增 - 待确认会话状态管理 |
| `src/main/java/org/vtrade/llm/service/AgentService.java` | 修改 - agentLoop 增加 askHuman 暂停逻辑 |
| `src/main/java/org/vtrade/llm/controller/ChatController.java` | 修改 - 新增 /chat/resume 接口 |
| `src/main/java/org/vtrade/llm/model/ChatResponse.java` | 修改 - 新增 humanQuestion 字段 |
| `src/test/java/org/vtrade/llm/tool/AskHumanToolTest.java` | 新增 - AskHumanTool 单元测试 |
| `src/test/java/org/vtrade/llm/service/AgentServiceHitlTest.java` | 新增 - Agent HITL 集成测试 |
| `chat-ui/src/views/AgentChatView.vue` | 修改 - 新增人类问题展示和回答 UI |

---

## Task 1: 创建 HumanQuestion 数据模型

**Files:**
- Create: `src/main/java/org/vtrade/llm/model/HumanQuestion.java`

**Interfaces:**
- Consumes: 无
- Produces: `HumanQuestion` 类，包含 question/options/recommendation 字段

- [ ] **Step 1: 创建 HumanQuestion 模型**

```java
package org.vtrade.llm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Agent 向人类提出的问题
 * <p>
 * 当 Agent 在推理过程中遇到关键决策点时，
 * 通过 askHuman 工具向人类提问，等待确认后再继续。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HumanQuestion {
    
    /** Agent 提出的问题 */
    private String question;
    
    /** 建议选项列表（2-3 个） */
    private List<String> options;
    
    /** Agent 推荐的选项 */
    private String recommendation;
    
    /** 推荐理由 */
    private String recommendationReason;
    
    /** 会话标识（用于恢复对话） */
    private String sessionId;
}
```

- [ ] **Step 2: 验证编译通过**

Run: `mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add src/main/java/org/vtrade/llm/model/HumanQuestion.java
git commit -m "feat(model): add HumanQuestion data model for HITL"
```

---

## Task 2: 创建 ResumeRequest 请求模型

**Files:**
- Create: `src/main/java/org/vtrade/llm/model/ResumeRequest.java`

**Interfaces:**
- Consumes: 无
- Produces: `ResumeRequest` 类，包含 sessionId/answer 字段

- [ ] **Step 1: 创建 ResumeRequest 模型**

```java
package org.vtrade.llm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 恢复对话请求
 * <p>
 * 用户回答 Agent 的问题后，调用 /chat/resume 接口恢复对话。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResumeRequest {
    
    /** 会话标识 */
    private String sessionId;
    
    /** 用户的回答（自由文本） */
    private String answer;
    
    /** 用户选择的选项索引（如果从选项中选择） */
    private Integer selectedOptionIndex;
    
    /** 原始聊天请求（包含 provider/model/messages 等） */
    private ChatRequest originalRequest;
}
```

- [ ] **Step 2: 验证编译通过**

Run: `mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add src/main/java/org/vtrade/llm/model/ResumeRequest.java
git commit -m "feat(model): add ResumeRequest for HITL resume API"
```

---

## Task 3: 创建 PendingHumanSession 会话管理

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/PendingHumanSession.java`

**Interfaces:**
- Consumes: `ChatRequest`, `HumanQuestion`
- Produces: 会话存储/查询/删除方法

- [ ] **Step 1: 创建 PendingHumanSession 服务**

```java
package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.HumanQuestion;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待人类确认的会话管理
 * <p>
 * 当 Agent 调用 askHuman 工具后，保存当前会话状态，
 * 等待用户回答后恢复。
 * <p>
 * 使用内存存储（ConcurrentHashMap），生产环境可替换为 Redis。
 */
@Slf4j
@Service
public class PendingHumanSession {
    
    /** sessionId -> PendingSession */
    private final Map<String, PendingSession> sessions = new ConcurrentHashMap<>();
    
    /**
     * 保存待确认会话
     */
    public void save(String sessionId, ChatRequest request, HumanQuestion question) {
        sessions.put(sessionId, new PendingSession(request, question));
        log.info("[PendingHumanSession] Saved session: {}, question: {}", 
                sessionId, truncate(question.getQuestion(), 50));
    }
    
    /**
     * 获取待确认会话
     */
    public PendingSession get(String sessionId) {
        return sessions.get(sessionId);
    }
    
    /**
     * 移除会话（用户回答后）
     */
    public void remove(String sessionId) {
        sessions.remove(sessionId);
        log.info("[PendingHumanSession] Removed session: {}", sessionId);
    }
    
    /**
     * 检查会话是否存在
     */
    public boolean exists(String sessionId) {
        return sessions.containsKey(sessionId);
    }
    
    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }
    
    /**
     * 待确认会话数据
     */
    @lombok.Data
    @lombok.AllArgsConstructor
    public static class PendingSession {
        private final ChatRequest request;
        private final HumanQuestion question;
    }
}
```

- [ ] **Step 2: 验证编译通过**

Run: `mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add src/main/java/org/vtrade/llm/service/PendingHumanSession.java
git commit -m "feat(service): add PendingHumanSession for HITL state management"
```

---

## Task 4: 创建 AskHumanTool 工具

**Files:**
- Create: `src/main/java/org/vtrade/llm/tool/AskHumanTool.java`
- Test: `src/test/java/org/vtrade/llm/tool/AskHumanToolTest.java`

**Interfaces:**
- Consumes: `ToolHandler` 接口
- Produces: `askHuman` 工具，返回特殊标记触发暂停

- [ ] **Step 5: 编写 AskHumanTool 失败测试**

```java
package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AskHumanTool 单元测试
 */
@DisplayName("AskHumanTool 人类询问工具测试")
class AskHumanToolTest {

    private AskHumanTool tool;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        tool = new AskHumanTool();
    }

    @Test
    @DisplayName("工具名为 askHuman")
    void testName() {
        assertEquals("askHuman", tool.getName());
    }

    @Test
    @DisplayName("工具定义包含 question 必填参数")
    void testDefinition() {
        assertNotNull(tool.getDefinition());
        assertNotNull(tool.getDefinition().getFunction());
        assertEquals("askHuman", tool.getDefinition().getFunction().getName());

        @SuppressWarnings("unchecked")
        Map<String, Object> params = tool.getDefinition().getFunction().getParameters();
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");
        assertNotNull(properties.get("question"));
        assertNotNull(properties.get("options"));

        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) params.get("required");
        assertTrue(required.contains("question"));
    }

    @Test
    @DisplayName("question 为 null 时返回 error JSON")
    void testNullQuestion() throws Exception {
        String result = tool.execute(new HashMap<>());
        Map<String, Object> parsed = mapper.readValue(result, Map.class);
        assertNotNull(parsed.get("error"));
    }

    @Test
    @DisplayName("question 为空字符串时返回 error JSON")
    void testEmptyQuestion() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("question", "");
        String result = tool.execute(args);
        Map<String, Object> parsed = mapper.readValue(result, Map.class);
        assertNotNull(parsed.get("error"));
    }

    @Test
    @DisplayName("有效参数返回 WAITING_HUMAN 标记")
    void testValidArgs() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("question", "请选择认证方案？");
        args.put("options", Arrays.asList("JWT", "Session"));
        args.put("recommendation", "JWT");
        args.put("recommendationReason", "无状态，易于扩展");

        String result = tool.execute(args);
        
        // 返回特殊标记，agentLoop 检测后暂停
        assertTrue(result.startsWith(AskHumanTool.WAITING_HUMAN_PREFIX));
        
        // 解析标记后的 JSON
        String json = result.substring(AskHumanTool.WAITING_HUMAN_PREFIX.length());
        Map<String, Object> parsed = mapper.readValue(json, Map.class);
        assertEquals("请选择认证方案？", parsed.get("question"));
        assertEquals(Arrays.asList("JWT", "Session"), parsed.get("options"));
    }

    @Test
    @DisplayName("options 为空时使用默认选项")
    void testEmptyOptions() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("question", "确认继续？");

        String result = tool.execute(args);
        assertTrue(result.startsWith(AskHumanTool.WAITING_HUMAN_PREFIX));
    }
}
```

- [ ] **Step 6: 运行测试验证失败**

Run: `mvn test -Dtest=AskHumanToolTest -q`
Expected: FAIL - "cannot find symbol: class AskHumanTool"

- [ ] **Step 7: 实现 AskHumanTool**

```java
package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.util.*;

/**
 * 人类询问工具
 * <p>
 * Agent 在推理过程中遇到关键决策时调用此工具，
 * 向人类提问并等待回答。
 * <p>
 * 执行后返回特殊标记 {@link #WAITING_HUMAN_PREFIX}，
 * AgentService.agentLoop 检测到后暂停循环，返回前端等待用户输入。
 */
@Slf4j
@Component
public class AskHumanTool implements ToolHandler {

    /**
     * 特殊标记前缀，表示需要等待人类输入
     */
    public static final String WAITING_HUMAN_PREFIX = "__WAITING_HUMAN__:";

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String getName() {
        return "askHuman";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "askHuman",
                "当你需要做关键决策时，调用此工具向用户提问。"
                        + "你应当给出 2-3 个建议选项，并说明推荐理由。"
                        + "用户回答后你会继续工作。"
                        + "适用场景：技术选型确认、方案审批、风险决策等。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("question", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "要向用户提出的问题");
                        }});
                        put("options", new LinkedHashMap<String, Object>() {{
                            put("type", "array");
                            put("items", new LinkedHashMap<String, Object>() {{
                                put("type", "string");
                            }});
                            put("description", "建议选项列表（2-3 个）");
                        }});
                        put("recommendation", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "你推荐的选项");
                        }});
                        put("recommendationReason", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "推荐理由");
                        }});
                    }});
                    put("required", Collections.singletonList("question"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String question = (String) arguments.get("question");
        if (question == null || question.trim().isEmpty()) {
            return toJsonError("question 参数不能为空");
        }

        @SuppressWarnings("unchecked")
        List<String> options = (List<String>) arguments.get("options");
        String recommendation = (String) arguments.get("recommendation");
        String recommendationReason = (String) arguments.get("recommendationReason");

        // 如果 options 为空，设置默认选项
        if (options == null || options.isEmpty()) {
            options = Arrays.asList("同意", "不同意", "需要更多信息");
        }

        log.info("[AskHuman] Agent asking human: {} (options: {})", 
                truncate(question, 50), options);

        // 构建返回数据
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("question", question);
        data.put("options", options);
        data.put("recommendation", recommendation);
        data.put("recommendationReason", recommendationReason);

        try {
            // 返回特殊标记 + JSON 数据
            return WAITING_HUMAN_PREFIX + mapper.writeValueAsString(data);
        } catch (Exception e) {
            log.error("[AskHuman] Failed to serialize: {}", e.getMessage());
            return toJsonError("序列化失败: " + e.getMessage());
        }
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    private String toJsonError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"unknown error\"}";
        }
    }
}
```

- [ ] **Step 8: 运行测试验证通过**

Run: `mvn test -Dtest=AskHumanToolTest -q`
Expected: All tests PASS

- [ ] **Step 9: Commit**

```bash
git add src/main/java/org/vtrade/llm/tool/AskHumanTool.java
git add src/test/java/org/vtrade/llm/tool/AskHumanToolTest.java
git commit -m "feat(tool): add AskHumanTool for HITL pause mechanism"
```

---

## Task 5: 扩展 ChatResponse 模型

**Files:**
- Modify: `src/main/java/org/vtrade/llm/model/ChatResponse.java`

**Interfaces:**
- Consumes: `HumanQuestion`
- Produces: `ChatResponse` 新增 `humanQuestion` 字段

- [ ] **Step 10: 读取 ChatResponse 文件**

Run: `cat src/main/java/org/vtrade/llm/model/ChatResponse.java`

- [ ] **Step 11: 添加 humanQuestion 字段**

在 ChatResponse 类中添加以下字段（在现有字段后）：

```java
    /** HITL: Agent 向人类提出的问题（当 finishReason="needs_human_input" 时） */
    private HumanQuestion humanQuestion;
```

- [ ] **Step 12: 验证编译通过**

Run: `mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 13: Commit**

```bash
git add src/main/java/org/vtrade/llm/model/ChatResponse.java
git commit -m "feat(model): add humanQuestion field to ChatResponse for HITL"
```

---

## Task 6: 修改 AgentService.agentLoop 支持暂停

**Files:**
- Modify: `src/main/java/org/vtrade/llm/service/AgentService.java:276-350`

**Interfaces:**
- Consumes: `AskHumanTool.WAITING_HUMAN_PREFIX`, `PendingHumanSession`, `HumanQuestion`
- Produces: agentLoop 在检测到 askHuman 调用后暂停，返回 `finishReason: "needs_human_input"`

- [ ] **Step 14: 读取 AgentService 文件**

Run: `cat src/main/java/org/vtrade/llm/service/AgentService.java`

- [ ] **Step 15: 添加 PendingHumanSession 依赖注入**

在 AgentService 类顶部添加字段：

```java
    @Autowired
    private PendingHumanSession pendingHumanSession;
```

- [ ] **Step 16: 修改 agentLoop 方法，在工具执行前检查 askHuman**

找到 `agentLoop` 方法中的工具执行部分（约第 325 行），在 `Flux.fromIterable(response.getToolCalls()).concatMap(tc -> {` 内部添加检查：

```java
            // 2. 执行每个 tool_call（在弹性线程池执行，避免阻塞 Netty）
            return Flux.fromIterable(response.getToolCalls())
                    .concatMap(tc -> {
                        String toolName = tc.getFunction().getName();
                        Map<String, Object> args = parseArgs(tc.getFunction().getArguments());
                        log.info("[Agent] Iteration {}: calling tool {} ({})", iteration, toolName, args);

                        // HITL: 检查是否是 askHuman 工具
                        if ("askHuman".equals(toolName)) {
                            return handleAskHuman(tc.getId(), args, request, toolSteps);
                        }

                        return Mono.fromCallable(() -> toolRegistry.execute(toolName, args))
                                .subscribeOn(Schedulers.boundedElastic())
                                .map(result -> {
                                    Map<String, Object> step = new LinkedHashMap<>();
                                    step.put("iteration", iteration);
                                    step.put("tool", toolName);
                                    step.put("arguments", args);
                                    step.put("result", truncate(result, 500));
                                    toolSteps.add(step);

                                    request.getMessages().add(ChatMessage.builder()
                                            .role("tool")
                                            .toolCallId(tc.getId())
                                            .content(truncateToolResult(result))
                                            .build());
                                    return result;
                                });
                    })
                    .then(agentLoop(request, iteration + 1, toolSteps));
```

- [ ] **Step 17: 添加 handleAskHuman 方法**

在 AgentService 类中添加新方法：

```java
    /**
     * 处理 askHuman 工具调用
     * <p>
     * 暂停 agentLoop，保存会话状态，返回给前端等待用户输入。
     */
    private Mono<ChatResponse> handleAskHuman(String toolCallId, Map<String, Object> args,
                                               ChatRequest request, 
                                               List<Map<String, Object>> toolSteps) {
        String question = (String) args.get("question");
        @SuppressWarnings("unchecked")
        List<String> options = (List<String>) args.get("options");
        String recommendation = (String) args.get("recommendation");
        String recommendationReason = (String) args.get("recommendationReason");

        // 生成会话 ID
        String sessionId = UUID.randomUUID().toString();

        // 构建 HumanQuestion
        HumanQuestion humanQuestion = HumanQuestion.builder()
                .question(question)
                .options(options != null ? options : Arrays.asList("同意", "不同意"))
                .recommendation(recommendation)
                .recommendationReason(recommendationReason)
                .sessionId(sessionId)
                .build();

        // 保存会话状态（包含当前 request，用于恢复）
        pendingHumanSession.save(sessionId, request, humanQuestion);

        log.info("[Agent] HITL: Pausing for human input, sessionId={}, question={}", 
                sessionId, truncate(question, 50));

        // 构建响应
        ChatResponse response = ChatResponse.builder()
                .provider(request.getProvider())
                .model(request.getModel())
                .content("等待您的确认：" + question)
                .finishReason("needs_human_input")
                .humanQuestion(humanQuestion)
                .toolSteps(toolSteps)
                .created(System.currentTimeMillis())
                .build();

        return Mono.just(response);
    }
```

- [ ] **Step 18: 添加 UUID import**

在文件顶部添加：

```java
import java.util.UUID;
```

- [ ] **Step 19: 验证编译通过**

Run: `mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 20: Commit**

```bash
git add src/main/java/org/vtrade/llm/service/AgentService.java
git commit -m "feat(agent): add HITL pause logic in agentLoop for askHuman tool"
```

---

## Task 7: 添加 /chat/resume 恢复接口

**Files:**
- Modify: `src/main/java/org/vtrade/llm/controller/ChatController.java`

**Interfaces:**
- Consumes: `ResumeRequest`, `PendingHumanSession`, `AgentService`
- Produces: POST `/api/v1/chat/resume` 接口

- [ ] **Step 21: 读取 ChatController 文件**

Run: `cat src/main/java/org/vtrade/llm/controller/ChatController.java`

- [ ] **Step 22: 添加 PendingHumanSession 依赖注入**

在 ChatController 类中添加字段：

```java
    @Autowired
    private PendingHumanSession pendingHumanSession;
```

- [ ] **Step 23: 添加 resumeChat 方法**

在 ChatController 类中添加新方法：

```java
    /**
     * 恢复对话（用户回答 Agent 的问题后）
     * <p>
     * 当 Agent 调用 askHuman 工具暂停后，用户回答此问题，
     * 调用此接口恢复对话继续执行。
     * <pre>
     * POST /api/v1/chat/resume
     * {
     *   "sessionId": "uuid",
     *   "answer": "用户的回答",
     *   "selectedOptionIndex": 0,
     *   "originalRequest": { ... }
     * }
     * </pre>
     */
    @PostMapping("/chat/resume")
    public Mono<ChatResponse> resumeChat(@RequestBody ResumeRequest request) {
        String sessionId = request.getSessionId();
        log.info("[api] Resume Chat: sessionId={}, answer={}", 
                sessionId, truncate(request.getAnswer(), 50));

        // 1. 获取待确认会话
        PendingHumanSession.PendingSession pending = pendingHumanSession.get(sessionId);
        if (pending == null) {
            return Mono.error(new IllegalArgumentException("会话不存在或已过期: " + sessionId));
        }

        // 2. 构建用户回答作为 tool result
        String userAnswer = request.getAnswer();
        if (userAnswer == null && request.getSelectedOptionIndex() != null 
                && pending.getQuestion().getOptions() != null) {
            int idx = request.getSelectedOptionIndex();
            if (idx >= 0 && idx < pending.getQuestion().getOptions().size()) {
                userAnswer = pending.getQuestion().getOptions().get(idx);
            }
        }
        if (userAnswer == null || userAnswer.trim().isEmpty()) {
            return Mono.error(new IllegalArgumentException("请提供回答或选择选项"));
        }

        // 3. 恢复 request，添加用户的回答作为 tool result
        ChatRequest restoredRequest = pending.getRequest();
        
        // 找到最后一个 assistant 消息中的 askHuman tool_call
        List<ChatMessage> messages = restoredRequest.getMessages();
        String toolCallId = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if ("assistant".equals(msg.getRole()) && msg.getToolCalls() != null) {
                for (ToolCall tc : msg.getToolCalls()) {
                    if ("askHuman".equals(tc.getFunction().getName())) {
                        toolCallId = tc.getId();
                        break;
                    }
                }
                if (toolCallId != null) break;
            }
        }

        if (toolCallId == null) {
            return Mono.error(new IllegalStateException("未找到 askHuman 工具调用"));
        }

        // 添加 assistant 消息（如果还没有）和 tool result
        // 注意：request 中应该已经有 assistant 的 tool_calls 消息
        messages.add(ChatMessage.builder()
                .role("tool")
                .toolCallId(toolCallId)
                .content("用户回答: " + userAnswer)
                .build());

        // 4. 移除待确认会话
        pendingHumanSession.remove(sessionId);

        // 5. 继续 agentLoop
        return agentService.resumeAgentLoop(restoredRequest);
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }
```

- [ ] **Step 24: 添加 ResumeRequest import**

在文件顶部添加：

```java
import org.vtrade.llm.model.ResumeRequest;
```

- [ ] **Step 25: 在 AgentService 中添加 resumeAgentLoop 方法**

在 AgentService 类中添加：

```java
    /**
     * 恢复 Agent 循环（HITL 用户回答后）
     */
    public Mono<ChatResponse> resumeAgentLoop(ChatRequest request) {
        log.info("[Agent] Resuming agent loop after human input");
        return agentLoop(request, 0, new ArrayList<>());
    }
```

- [ ] **Step 26: 验证编译通过**

Run: `mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 27: Commit**

```bash
git add src/main/java/org/vtrade/llm/controller/ChatController.java
git add src/main/java/org/vtrade/llm/service/AgentService.java
git commit -m "feat(api): add /chat/resume endpoint for HITL continuation"
```

---

## Task 8: 编写 AgentService HITL 集成测试

**Files:**
- Create: `src/test/java/org/vtrade/llm/service/AgentServiceHitlTest.java`

**Interfaces:**
- Consumes: `AgentService`, `AskHumanTool`, `PendingHumanSession`
- Produces: HITL 流程测试用例

- [ ] **Step 28: 编写 HITL 集成测试**

```java
package org.vtrade.llm.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.*;
import org.vtrade.llm.tool.AskHumanTool;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * AgentService HITL (Human-in-the-Loop) 集成测试
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AgentService HITL 人类确认流程测试")
class AgentServiceHitlTest {

    @Mock
    private AiGatewayService gatewayService;
    
    @Mock
    private ToolRegistry toolRegistry;
    
    @Mock
    private SessionMemoryService sessionMemoryService;
    
    @Mock
    private TokenMeterService tokenMeterService;

    private LlmProperties properties;
    private AgentService agentService;
    private PendingHumanSession pendingHumanSession;
    private AskHumanTool askHumanTool;

    @BeforeEach
    void setUp() {
        properties = new LlmProperties();
        LlmProperties.AgentConfig agentConfig = new LlmProperties.AgentConfig();
        agentConfig.setMaxIterations(10);
        properties.setAgent(agentConfig);
        
        pendingHumanSession = new PendingHumanSession();
        askHumanTool = new AskHumanTool();
        
        agentService = new AgentService();
        // 使用反射注入依赖（或使用 @InjectMocks）
        injectField(agentService, "gatewayService", gatewayService);
        injectField(agentService, "toolRegistry", toolRegistry);
        injectField(agentService, "properties", properties);
        injectField(agentService, "pendingHumanSession", pendingHumanSession);
    }

    @Test
    @DisplayName("askHuman 工具调用后返回 needs_human_input")
    void testAskHumanPause() {
        // 准备：LLM 返回 askHuman 工具调用
        ChatResponse llmResponse = ChatResponse.builder()
                .content(null)
                .toolCalls(Arrays.asList(
                        ToolCall.builder()
                                .id("call_1")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("askHuman")
                                        .arguments("{\"question\":\"请选择认证方案？\",\"options\":[\"JWT\",\"Session\"]}")
                                        .build())
                                .build()
                ))
                .build();

        when(gatewayService.chat(any())).thenReturn(reactor.core.publisher.Mono.just(llmResponse));

        // 执行
        ChatRequest request = ChatRequest.builder()
                .provider("openai")
                .model("gpt-4")
                .messages(Arrays.asList(
                        ChatMessage.builder().role("user").content("帮我设计登录功能").build()
                ))
                .build();

        var result = agentService.agentChat(request).block();

        // 验证
        assertNotNull(result);
        assertEquals("needs_human_input", result.getFinishReason());
        assertNotNull(result.getHumanQuestion());
        assertEquals("请选择认证方案？", result.getHumanQuestion().getQuestion());
        assertTrue(pendingHumanSession.exists(result.getHumanQuestion().getSessionId()));
    }

    @Test
    @DisplayName("会话保存后可查询")
    void testPendingSessionSave() {
        ChatRequest request = ChatRequest.builder()
                .provider("openai")
                .messages(new ArrayList<>())
                .build();
        
        HumanQuestion question = HumanQuestion.builder()
                .question("确认继续？")
                .options(Arrays.asList("是", "否"))
                .build();

        pendingHumanSession.save("test-session-1", request, question);

        assertTrue(pendingHumanSession.exists("test-session-1"));
        var pending = pendingHumanSession.get("test-session-1");
        assertNotNull(pending);
        assertEquals("确认继续？", pending.getQuestion().getQuestion());
    }

    @Test
    @DisplayName("会话移除后不存在")
    void testPendingSessionRemove() {
        ChatRequest request = ChatRequest.builder()
                .provider("openai")
                .messages(new ArrayList<>())
                .build();
        
        HumanQuestion question = HumanQuestion.builder()
                .question("确认？")
                .build();

        pendingHumanSession.save("test-session-2", request, question);
        assertTrue(pendingHumanSession.exists("test-session-2"));
        
        pendingHumanSession.remove("test-session-2");
        assertFalse(pendingHumanSession.exists("test-session-2"));
    }

    // 辅助方法：反射注入字段
    private void injectField(Object target, String fieldName, Object value) {
        try {
            var field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException("Failed to inject field: " + fieldName, e);
        }
    }
}
```

- [ ] **Step 29: 运行测试**

Run: `mvn test -Dtest=AgentServiceHitlTest -q`
Expected: All tests PASS

- [ ] **Step 30: Commit**

```bash
git add src/test/java/org/vtrade/llm/service/AgentServiceHitlTest.java
git commit -m "test(agent): add HITL integration tests for askHuman flow"
```

---

## Task 9: 前端 UI - 人类问题展示和回答

**Files:**
- Modify: `chat-ui/src/views/AgentChatView.vue`

**Interfaces:**
- Consumes: `ChatResponse.humanQuestion`, `/api/v1/chat/resume` API
- Produces: 问题卡片 UI、选项按钮、回答输入框

- [ ] **Step 31: 读取 AgentChatView.vue 文件**

Run: `cat chat-ui/src/views/AgentChatView.vue | head -200`

- [ ] **Step 32: 添加人类问题相关状态**

在 `<script setup>` 中添加响应式变量（约第 460 行附近）：

```javascript
// HITL 状态
const pendingHumanQuestion = ref(null)
const humanAnswer = ref('')
const humanSessionId = ref('')
```

- [ ] **Step 33: 添加问题检测和展示逻辑**

在 `sendMessage` 函数中，处理响应时添加 HITL 检测（在 `assistantMsg.content = data.content` 后）：

```javascript
      // HITL: 检查是否需要人类确认
      if (data.finishReason === 'needs_human_input' && data.humanQuestion) {
        pendingHumanQuestion.value = data.humanQuestion
        humanSessionId.value = data.humanQuestion.sessionId
        // 保存原始请求用于恢复
        pendingHumanQuestion.value._originalRequest = {
          provider: currentProvider.value,
          model: currentModel.value,
          messages: JSON.parse(JSON.stringify(messages)),
        }
      }
```

- [ ] **Step 34: 添加回答提交函数**

在 `<script setup>` 中添加函数：

```javascript
// 提交人类回答
async function submitHumanAnswer() {
  if (!pendingHumanQuestion.value || !humanSessionId.value) return
  
  const answer = humanAnswer.value.trim()
  if (!answer) {
    alert('请输入您的回答')
    return
  }

  // 添加用户回答到消息列表
  messages.push({
    role: 'user',
    content: `💬 回答: ${answer}`,
    timestamp: new Date().toLocaleTimeString(),
  })

  // 清空输入
  humanAnswer.value = ''
  const question = pendingHumanQuestion.value
  const sessionId = humanSessionId.value
  pendingHumanQuestion.value = null

  // 显示加载状态
  loading.value = true

  try {
    // 调用恢复接口
    const resp = await fetch(`${API_BASE}/chat/resume`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        sessionId: sessionId,
        answer: answer,
        originalRequest: question._originalRequest,
      }),
    })

    const data = await resp.json()
    
    if (data.error) {
      appendSystemMessage(`❌ 恢复失败: ${data.error}`)
      return
    }

    // 添加 Agent 继续的回复
    messages.push({
      role: 'assistant',
      content: data.content || '(Agent 继续处理...)',
      timestamp: new Date().toLocaleTimeString(),
      toolSteps: data.toolSteps,
    })

    // 检查是否又有新的 HITL 问题
    if (data.finishReason === 'needs_human_input' && data.humanQuestion) {
      pendingHumanQuestion.value = data.humanQuestion
      humanSessionId.value = data.humanQuestion.sessionId
      pendingHumanQuestion.value._originalRequest = question._originalRequest
    }

  } catch (e) {
    appendSystemMessage(`❌ 恢复请求失败: ${e.message}`)
  } finally {
    loading.value = false
  }
}

// 选择选项
function selectOption(option) {
  humanAnswer.value = option
  submitHumanAnswer()
}
```

- [ ] **Step 35: 添加问题卡片 UI 模板**

在 `<template>` 中的消息列表后、输入框前添加（约第 350 行附近）：

```vue
    <!-- HITL: 人类问题卡片 -->
    <div v-if="pendingHumanQuestion" class="max-w-3xl mx-auto mt-4 px-4">
      <div class="bg-amber-900/30 border border-amber-600/50 rounded-xl p-4 space-y-3">
        <div class="flex items-center gap-2 text-amber-400 font-medium">
          <span class="text-lg">🤔</span>
          <span>Agent 需要您的确认</span>
        </div>
        
        <div class="text-white text-sm">
          {{ pendingHumanQuestion.question }}
        </div>

        <!-- 推荐选项 -->
        <div v-if="pendingHumanQuestion.recommendation" class="text-xs text-amber-300">
          💡 推荐: {{ pendingHumanQuestion.recommendation }}
          <span v-if="pendingHumanQuestion.recommendationReason" class="text-gray-400">
            - {{ pendingHumanQuestion.recommendationReason }}
          </span>
        </div>

        <!-- 选项按钮 -->
        <div v-if="pendingHumanQuestion.options && pendingHumanQuestion.options.length > 0" 
             class="flex flex-wrap gap-2">
          <button
            v-for="(option, idx) in pendingHumanQuestion.options"
            :key="idx"
            @click="selectOption(option)"
            class="px-3 py-1.5 text-sm rounded-lg transition-colors"
            :class="option === pendingHumanQuestion.recommendation 
              ? 'bg-amber-600 hover:bg-amber-500 text-white' 
              : 'bg-gray-700 hover:bg-gray-600 text-gray-200'"
          >
            {{ option }}
          </button>
        </div>

        <!-- 自由输入 -->
        <div class="flex gap-2">
          <input
            v-model="humanAnswer"
            type="text"
            placeholder="或输入您的回答..."
            class="flex-1 bg-gray-800 border border-gray-600 rounded-lg px-3 py-2 text-sm text-white placeholder-gray-500 focus:outline-none focus:border-amber-500"
            @keyup.enter="submitHumanAnswer"
          />
          <button
            @click="submitHumanAnswer"
            :disabled="!humanAnswer.trim()"
            class="px-4 py-2 bg-amber-600 hover:bg-amber-500 disabled:bg-gray-600 disabled:cursor-not-allowed text-white text-sm font-medium rounded-lg transition-colors"
          >
            确认
          </button>
        </div>
      </div>
    </div>
```

- [ ] **Step 36: 验证前端构建**

Run: `cd chat-ui && npm run build`
Expected: Build complete without errors

- [ ] **Step 37: Commit**

```bash
git add chat-ui/src/views/AgentChatView.vue
git commit -m "feat(ui): add HITL question card and answer input in AgentChatView"
```

---

## Task 10: 端到端测试验证

**Files:**
- 无新增文件

**Interfaces:**
- Consumes: 完整 HITL 流程
- Produces: 验证文档

- [ ] **Step 38: 启动后端服务**

Run: `mvn spring-boot:run`

- [ ] **Step 39: 启动前端服务**

Run: `cd chat-ui && npm run dev`

- [ ] **Step 40: 手动测试 HITL 流程**

1. 打开浏览器访问 http://localhost:5173/agent
2. 切换到 Agent 模式
3. 发送消息: "帮我设计一个用户登录系统，但我需要你确认一些关键决策"
4. 观察 Agent 是否调用 askHuman 工具
5. 验证前端展示问题卡片和选项
6. 点击选项或输入回答
7. 验证 Agent 继续处理

- [ ] **Step 41: 验证 API 响应**

```bash
# 测试 askHuman 工具
curl -X POST http://localhost:8080/api/v1/chat/agent \
  -H "Content-Type: application/json" \
  -d '{
    "provider": "openai",
    "model": "gpt-4",
    "messages": [{"role": "user", "content": "帮我设计登录功能，需要确认技术方案"}]
  }'

# 期望响应包含:
# "finishReason": "needs_human_input"
# "humanQuestion": { "question": "...", "options": [...], ... }
```

- [ ] **Step 42: 最终 Commit**

```bash
git add .
git commit -m "feat: complete HITL implementation - Agent自主暂停询问人类确认"
```

---

## 完成标准

- [ ] AskHumanTool 单元测试全部通过
- [ ] AgentService HITL 测试全部通过
- [ ] 前端 UI 能正确展示问题卡片
- [ ] 用户回答后 Agent 能继续执行
- [ ] 端到端流程验证通过

---

## 后续优化（可选）

1. **Redis 持久化**: 将 `PendingHumanSession` 改为 Redis 存储，支持服务重启后恢复
2. **超时机制**: 添加 HITL 超时处理，长时间未回答自动取消
3. **多轮确认**: 支持同一会话中多次 HITL 暂停
4. **审批历史**: 记录所有 HITL 交互历史，支持审计
