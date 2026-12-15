# Multi-Agent 协作 — 原理与实现

> 阶段 3.2 学习文档：从单 Agent（ReAct 循环）进化到多 Agent 协作（Orchestrator-Worker 模式）

---

## 一、单 Agent 回顾（你现在有的）

### 调用链

```
用户: "BTC 现在多少钱"

① AgentService.agentChat(request)
   ├── toolRegistry.getAllDefinitions()       // 拿到全部工具定义
   │   → [getMarketPrice, getMarketNews, searchKnowledge, executeShell]
   │
   └── agentLoop(request, iteration=0)
       │
   ┌───┤  ② gatewayService.chat(request)       // 第 1 次调 LLM（带 tools）
   │   │     LLM 语义判断 → "需要查价格"
   │   │     返回: tool_calls=[{name:"getMarketPrice", args:{coinId:"bitcoin"}}]
   │   │
   │   └── ③ toolRegistry.execute("getMarketPrice", ...)
   │         → MarketPriceTool.execute() → HTTP 调 CoinGecko
   │         → 返回 {"price_usd": 67000, "change_24h_pct": 2.5}
   │   │
   └───┤  ④ agentLoop(iteration=1)             // 第 2 次调 LLM（带工具结果）
   │   │     LLM 看到价格数据，生成最终回答
   │   │     返回: content="BTC 当前 $67,000，24h 涨幅 2.5%"
   │   │
   └── ⑤ finishReason=stop → 返回给用户
```

**本质：一个 LLM 会话 + 一组工具，LLM 自己决定用哪个工具、循环 N 次。**

---

## 二、单 Agent 的瓶颈

| 问题 | 说明 |
|------|------|
| 工具太多 | 20+ 工具塞给一个 LLM，容易选错或忘记 |
| 角色冲突 | 一个 Prompt 既要分析行情又要评估风险，互相干扰 |
| 上下文爆炸 | 所有工具结果都堆在一个 messages 数组里 |
| 不可扩展 | 加一个功能 = 改一个巨型 Prompt |

---

## 三、Multi-Agent 四种核心模式

### 模式 1：Orchestrator-Worker（编排者-执行者）⭐ 最实用

```
用户: "分析 BTC 市场并给出交易建议"

         ┌─────────────────┐
         │ Orchestrator    │  ← 编排者（本身也是 LLM Agent）
         │ (编排者 Agent)   │     它的"工具"就是其他子 Agent
         └────┬───────┬─────┘
              │       │
     ┌────────▼─┐  ┌──▼──────────┐
     │ Market   │  │ Risk        │
     │ Analyst  │  │ Analyst     │  ← 各自独立的 ReAct 循环
     │ Agent    │  │ Agent       │     各自有不同的 Prompt + Tools
     │(行情工具) │  │(知识库工具)  │
     └──────────┘  └─────────────┘
              │       │
         ┌────▼───────▼─────┐
         │ Orchestrator     │  ← 收集结果，综合回答
         └──────────────────┘
```

### 模式 2：Sequential Pipeline（流水线）

```
Agent A (翻译) → 输出 → Agent B (数据提取) → 输出
```

前一个 Agent 的输出 = 后一个 Agent 的输入。

### 模式 3：Parallel / Map-Reduce（并行归并）

```
         ┌──────────┐ ┌──────────┐ ┌──────────┐
         │ BTC Agent│ │ ETH Agent│ │ SOL Agent│  ← 并行跑
         └────┬─────┘ └────┬─────┘ └────┬─────┘
         ┌────▼────────────▼────────────▼─────┐
         │        合并/对比 Agent              │
         └────────────────────────────────────┘
```

### 模式 4：Debate（辩论）

```
Bull Agent (看多) ←→ Bear Agent (看空)  ← 互相辩论 N 轮
         │
    Judge Agent (裁判) → 最终决策
```

---

## 四、Orchestrator-Worker 详细调用链

核心思想：**子 Agent 就是一个"会思考的工具"**。

```
用户: "分析 BTC 市场并给出交易建议"

① AgentOrchestrator.orchestratorChat(request)
   │
   ├── 设置编排者 systemPrompt
   ├── 构建 tools = [callMarketAnalyst, callRiskAnalyst]  ← 子 Agent 包装成 Tool
   │
   └── orchestratorLoop(request, iteration=0)
       │
   ┌───┤  ② gatewayService.chat(request)          // 编排者调 LLM
   │   │     LLM 看到 tools=[callMarketAnalyst, callRiskAnalyst]
   │   │     LLM 判断 → "需要市场分析 + 风险评估"
   │   │     返回: tool_calls=[
   │   │       {name:"callMarketAnalyst", args:{question:"BTC当前趋势"}},
   │   │       {name:"callRiskAnalyst", args:{question:"BTC买入风险"}}
   │   │     ]
   │   │
   │   └── ③ 对每个 tool_call，调用 callSubAgent()
   │         │
   │         ├── callSubAgent("callMarketAnalyst", "BTC当前趋势")
   │         │   │
   │         │   ├── 构建子 ChatRequest:
   │         │   │   systemPrompt = "你是专业市场分析师..."
   │         │   │   tools = [getMarketPrice, getMarketNews]  ← 只有行情工具
   │         │   │   messages = [{role:"user", content:"BTC当前趋势"}]
   │         │   │
   │         │   └── agentService.agentChat(subRequest)  // 嵌套 agentLoop！
   │         │       ├── LLM → tool_calls: getMarketPrice
   │         │       ├── 执行 → $67,000
   │         │       ├── LLM → tool_calls: getMarketNews
   │         │       ├── 执行 → "机构持续买入..."
   │         │       └── LLM → "BTC当前$67,000，趋势看涨..."  ← 子 Agent 最终回答
   │         │
   │         ├── callSubAgent("callRiskAnalyst", "BTC买入风险")
   │         │   └── 同上，但用风控 Prompt + 知识库工具
   │         │       → "当前波动率较高，建议仓位不超过..."
   │         │
   │   │     两个子 Agent 结果都作为 tool message 加入编排者的 messages
   │   │
   └───┤  ④ orchestratorLoop(iteration=1)         // 编排者第 2 次调 LLM
   │   │     LLM 看到两个专家的分析结果
   │   │     综合后返回: "综合市场分析和风险评估，BTC当前..."
   │   │     无 tool_calls → 编排者结束
   │   │
   └── ⑤ 返回给用户
```

---

## 五、单 Agent vs 多 Agent 对比

| 维度 | 单 Agent | 多 Agent (Orchestrator-Worker) |
|------|---------|-------------------------------|
| 工具返回 | **原始数据** `{"price":67000}` | **加工后分析** "BTC趋势看涨，机构持续买入" |
| 谁在思考 | 一个 LLM 做所有事 | 每个 Agent 独立思考，编排者做综合 |
| System Prompt | 一个 | 每个子 Agent 各自一个（分析师 vs 风控专家） |
| 工具集 | 所有工具给一个 LLM | 每个 Agent 只看自己相关的 2-3 个工具 |
| LLM 调用次数 | 1 × N 轮循环 | (1 + 子Agent数) × M 轮循环 |
| 适用场景 | 简单工具调用 | 复杂分析、多角度论证 |

---

## 六、项目实现

### 架构

```
ChatController
  ├── /chat           → AiGatewayService          (普通聊天)
  ├── /chat/agent     → AgentService              (单 Agent)
  └── /chat/orchestrator → AgentOrchestrator      (多 Agent) ← 新增
                          ├── gatewayService.chat()   (编排者 LLM)
                          └── agentService.agentChat() (子 Agent 嵌套)
```

### 新增文件

| 文件 | 说明 |
|------|------|
| `model/AgentDefinition.java` | 子 Agent 定义（名称/描述/Prompt/工具集） |
| `service/AgentOrchestrator.java` | 编排者服务（编排循环 + 子 Agent 调度） |
| `config/LlmProperties.java` (修改) | 新增 MultiAgentConfig 配置类 |

### 配置 (application.yml)

```yaml
vllm:
  multi-agent:
    enabled: true
    agents:
      - name: marketAnalyst
        description: "市场分析师Agent，擅长分析加密货币行情趋势和价格走势"
        system-prompt: "你是一位专业的加密货币市场分析师..."
        allowed-tools: [getMarketPrice, getMarketNews]
      - name: riskAnalyst
        description: "风控分析师Agent，擅长评估投资风险和给出仓位建议"
        system-prompt: "你是一位专业的风险评估专家..."
        allowed-tools: [searchKnowledge]
```

### API

| 端点 | 说明 |
|------|------|
| `POST /api/v1/chat/orchestrator` | 多 Agent 编排聊天 |
| `GET /api/v1/orchestrator/agents` | 查看已配置的子 Agent 列表 |

---

## 七、关键设计决策

### 为什么子 Agent 不注册到全局 ToolRegistry？

1. **避免循环依赖**：SubAgent → AgentService → ToolRegistry → SubAgent
2. **工具隔离**：子 Agent 只看到自己的 allowedTools，不会递归调用其他子 Agent
3. **职责清晰**：ToolRegistry 管理原子工具，AgentOrchestrator 管理子 Agent

### 为什么用 .block() 调用子 Agent？

现有代码中 `toolRegistry.execute()` 已经是同步阻塞的（MarketPriceTool 内部做同步 HTTP 调用）。
子 Agent 调用使用 `.block()` 保持一致性。生产环境应改为完全响应式（Flux/Mono 链式）。

### 子 Agent 的 agentLoop 复用

子 Agent 调用 `AgentService.agentChat()`，完全复用现有的 ReAct 循环逻辑，零代码重复。
