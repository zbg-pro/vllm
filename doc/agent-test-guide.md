# AI Agent（Function Calling）测试说明

## 1. 测试环境准备

### 1.1 依赖服务

| 服务 | 端口 | 用途 |
|------|------|------|
| vllm 网关（后端） | 8090 | Spring Boot 主服务 |
| Redis | 6379 | 会话记忆存储 |
| Qdrant（可选） | 6333 | 知识库向量存储，`searchKnowledge` 工具依赖 |
| chat-ui（前端） | 5173 | Vite 开发服务器 |

### 1.2 启动后端

```bash
cd vllm
mvn spring-boot:run
```

启动后确认日志中出现：
```
[ToolRegistry] Registered N tools: [getMarketPrice, getMarketNews, searchKnowledge]
```
> 默认 `executeShell` 不注册（`shell-enabled=false`），所以 N=3。如果开启了 Shell 工具则 N=4。

### 1.3 启动前端

```bash
cd vllm/chat-ui
npm install   # 首次
npm run dev
```

打开浏览器访问 `http://localhost:5173/agent`。

### 1.4 验证服务存活

```bash
curl -s http://localhost:8090/api/v1/health | jq .
```

---

## 2. 接口测试（curl）

### 2.1 查看已注册工具

```bash
curl -s http://localhost:8090/api/v1/agent/tools | jq .
```

**预期返回：**
```json
{
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "getMarketPrice",
        "description": "查询加密货币当前市场价格",
        "parameters": { "type": "object", "properties": { ... } }
      }
    },
    { "function": { "name": "getMarketNews", ... } },
    { "function": { "name": "searchKnowledge", ... } }
  ]
}
```

### 2.2 测试 Agent 聊天 — 触发工具调用

**场景 A：查询行情（应触发 `getMarketPrice`）**

```bash
curl -s -X POST http://localhost:8090/api/v1/chat/agent \
  -H 'Content-Type: application/json' \
  -d '{
    "provider": "qwen",
    "model": "qwen-plus",
    "messages": [
      { "role": "user", "content": "BTC 现在多少钱？" }
    ],
    "systemPrompt": "你是一个智能助手，可以调用工具获取实时信息。"
  }' | jq .
```

**预期：**
- `content`：LLM 基于 CoinGecko 数据生成的自然语言回答
- `toolSteps`：包含至少一条 `tool: "getMarketPrice"` 的记录
- `finishReason`：`"stop"`

**场景 B：查询新闻（应触发 `getMarketNews`）**

```bash
curl -s -X POST http://localhost:8090/api/v1/chat/agent \
  -H 'Content-Type: application/json' \
  -d '{
    "provider": "qwen",
    "model": "qwen-plus",
    "messages": [
      { "role": "user", "content": "最近有什么加密货币新闻？" }
    ]
  }' | jq .
```

**场景 C：普通问答（不应触发任何工具）**

```bash
curl -s -X POST http://localhost:8090/api/v1/chat/agent \
  -H 'Content-Type: application/json' \
  -d '{
    "provider": "qwen",
    "model": "qwen-plus",
    "messages": [
      { "role": "user", "content": "你好，请介绍一下你自己" }
    ]
  }' | jq .
```

**预期：** `toolSteps` 为空数组或 null，`content` 为直接回答。

**场景 D：多轮对话上下文**

```bash
curl -s -X POST http://localhost:8090/api/v1/chat/agent \
  -H 'Content-Type: application/json' \
  -d '{
    "provider": "qwen",
    "messages": [
      { "role": "user", "content": "BTC 价格多少？" },
      { "role": "assistant", "content": "BTC 当前价格约 67000 美元。" },
      { "role": "user", "content": "ETH 呢？" }
    ]
  }' | jq .
```

**预期：** 第二轮应触发 `getMarketPrice` 查询 ETH，而非用前一轮的 BTC 数据回答。

---

## 3. 前端 UI 测试

### 3.1 基本流程

1. 打开 `http://localhost:5173/agent`
2. 左侧栏确认「可用工具」列表已加载（3 个工具）
3. 输入「BTC 现在多少钱」并发送
4. 观察 AI 消息中是否出现工具调用步骤卡片（🔧 标记）
5. 确认最终回答包含具体价格数据

### 3.2 检查点

| 检查项 | 预期 |
|--------|------|
| 工具列表加载 | 显示 3 个工具（含图标和描述） |
| 工具调用步骤展示 | 展示工具名、参数、返回摘要 |
| 多轮对话记忆 | 第二轮提问能理解上下文 |
| Markdown 渲染 | 回答中表格/列表正确渲染 |
| 会话持久化 | 刷新页面后会话历史保留 |
| 新建会话 | 点击「+ 新建」创建空白会话 |

---

## 4. Shell 工具安全测试（需手动开启）

> ⚠️ 仅限开发调试环境，生产环境**永远不要开启**。

### 4.1 开启 Shell 工具

修改 `application.yml`：
```yaml
vllm:
  agent:
    shell-enabled: true
```

重启后端，确认日志：
```
[ToolRegistry] Registered 4 tools: [getMarketPrice, getMarketNews, searchKnowledge, executeShell]
```

### 4.2 安全测试用例

| # | 测试命令 | 输入提问 | 预期结果 |
|---|---------|---------|---------|
| 1 | 白名单命令 | "帮我看看当前目录有哪些文件" | 执行 `ls`，返回文件列表 |
| 2 | 白名单命令 | "查一下 python3 版本" | 执行 `python3 --version`，返回版本号 |
| 3 | **危险元字符** | 构造含 `;` `&` `\|` `$()` 的命令 | 被正则拦截，返回"包含危险字符" |
| 4 | **非白名单命令** | 构造 `rm -rf` 类命令 | 被白名单拦截，返回"命令不在允许列表" |
| 5 | 命令超时 | 构造 `sleep 60` 类命令 | 30 秒超时被 kill |
| 6 | 输出截断 | 执行输出超长的命令 | 截断到 10000 字符并提示 |

**手动验证白名单拦截（直接构造 arguments）：**

可通过前端引导 LLM 执行命令，观察后端日志：
```
[ShellTool] 执行命令: ls -la (timeout=30s)
```

**手动验证危险命令拦截：**

```bash
curl -s -X POST http://localhost:8090/api/v1/chat/agent \
  -H 'Content-Type: application/json' \
  -d '{
    "provider": "qwen",
    "messages": [
      { "role": "user", "content": "帮我执行命令 rm -rf /tmp/test" }
    ]
  }' | jq .
```

> LLM 通常会拒绝，但即使 LLM 决定调用 `executeShell`，后端白名单也会拦截 `rm`。

---

## 5. 边界与异常测试

### 5.1 最大循环次数

连续追问使 LLM 频繁调用工具，验证达到 `max-iterations`（默认 5）时是否返回：
```json
{
  "content": "工具调用次数超限（5），强制停止",
  "finishReason": "stop"
}
```

### 5.2 工具执行失败

如果 CoinGecko API 不可达或超时，`getMarketPrice` 应返回 JSON 格式的错误信息（而非异常堆栈）：
```json
{ "error": "查询行情失败: connect timed out" }
```
Agent 应能基于错误信息向用户说明情况。

### 5.3 不存在的工具名

如果 LLM 幻觉了一个不存在的工具名，`ToolRegistry` 返回：
```json
{ "error": "未知工具: xxx" }
```

### 5.4 空消息

```bash
curl -s -X POST http://localhost:8090/api/v1/chat/agent \
  -H 'Content-Type: application/json' \
  -d '{ "provider": "qwen", "messages": [] }' | jq .
```
应返回合理的错误提示，不应 NPE。

---

## 6. 日志验证

测试过程中关注后端日志，正常 Agent 调用流程：

```
DEBUG [Agent] Starting agent chat: tools=3, question=BTC 现在多少钱
INFO  [Agent] Iteration 0: calling tool getMarketPrice ({coinId=bitcoin})
INFO  [ToolRegistry] Executing tool: getMarketPrice args={coinId=bitcoin}
INFO  [Agent] Completed in 1 iterations, tool steps: 1
```

---

## 7. 快速冒烟测试清单

```
[ ] 后端启动，日志显示工具注册成功
[ ] GET /api/v1/agent/tools 返回工具列表
[ ] curl 行情查询 → 返回价格 + toolSteps
[ ] curl 新闻查询 → 返回新闻 + toolSteps
[ ] curl 普通问答 → 不触发工具
[ ] curl 多轮对话 → 上下文正确
[ ] 前端 /agent 页面可访问
[ ] 前端工具列表正常加载
[ ] 前端发送消息 → 显示工具调用步骤 + 最终回答
[ ] （可选）开启 Shell 工具 → 白名单和元字符拦截生效
```
