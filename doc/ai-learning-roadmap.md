# AI 应用开发学习路线 — 从聊天网关到 AI Agent

> 针对有 10+ 年 Java/Go 后端经验、HTML/JQuery 前端经验、Vue 半通的工程师
> 起点：已完成 vllm AI 聊天网关（Spring WebFlux + Vue 3 SSE）
> 目标：掌握现代 AI 应用全栈开发，具备独立构建 AI Agent 系统的能力

---

## 当前已完成 ✅

| 模块 | 技术 | 状态 |
|------|------|------|
| AI Gateway 后端 | Spring WebFlux + SSE 流式 | ✅ 多提供商切换 |
| Chat UI 前端 | Vue 3 + EventSource + Tailwind | ✅ 流式对话 + Markdown |
| 会话记忆 | SessionMemoryService (Redis/Local) | ✅ 多轮对话上下文 |
| CORS/SSE 适配 | GET SSE + charset=UTF-8 | ✅ 浏览器兼容 |

---

## 阶段一：巩固现有 + Vue 3 进阶（1-2 周）

> 目标：把半通的 Vue 变成精通，前端不再是短板

### 1.1 Vue 3 核心补课

**必学清单**（按优先级）：

| 主题 | 学习重点 | 实践任务 |
|------|---------|---------|
| Composition API | `ref/reactive/computed/watch` 生命周期 | 重构 App.vue，拆出 `useChat` composable |
| 组件化 | props/emits/slot/动态组件 | 拆分 MessageList/InputBar/Sidebar 组件 |
| Pinia 状态管理 | store/action/getter | 会话状态迁移到 Pinia store |
| Vue Router | 路由/守卫/懒加载 | 添加 `/chat/:id` 路由，支持 URL 分享会话 |
| Teleport/Transition | 模态框/过渡动画 | 添加设置弹窗、消息发送动画 |

**推荐资源**：
- Vue 3 官方文档 https://cn.vuejs.org/（中文，质量极高）
- 从你现有的 App.vue 入手，边改边学，不要脱离项目空学

### 1.2 重构 Chat UI（实战） ✅ 已完成

已完成全部清单，当前项目结构：

```
chat-ui/src/
├── stores/
│   └── chat.js                ✅ Pinia: 会话/消息/提供商状态
├── composables/
│   ├── useSSE.js              ✅ SSE 流式连接管理（回调模式）
│   ├── useChatApi.js          ✅ HTTP API 交互（健康检查/参数构造/降级）
│   └── useMarkdown.js         ✅ Markdown 渲染逻辑
├── components/
│   ├── ChatSidebar.vue        ✅ 侧边栏（会话列表）
│   ├── ChatMessage.vue        ✅ 单条消息（含 Markdown）
│   ├── ChatInput.vue          ✅ 输入框 + 发送/停止按钮
│   ├── ChatMessages.vue       ✅ 消息列表容器
│   ├── ProviderSelect.vue     ✅ 提供商/模型/System Prompt 选择
│   └── ConnectionStatus.vue   ✅ 连接状态指示器
│   └── ChatHeader.vue         ✅ 标题栏 + 状态 + 移动端菜单
├── views/
│   └── ChatView.vue           ✅ 主聊天页面
├── router/
│   └── index.js               ✅ Vue Router 配置
└── App.vue                    ✅ 简化为 RouterView 容器
```

---

## 阶段二：Prompt Engineering + RAG 基础（2-3 周） ✅ 已完成

> 目标：从"调用 API"进化到"设计 AI 行为"，让 AI 回答更精准

### 2.1 Prompt Engineering 系统化

| 技术 | 说明 | 实践 |
|------|------|------|
| System Prompt 设计 | 角色/约束/输出格式 | 在 Chat UI 添加 Prompt 模板库 |
| Few-shot Examples | 给 AI 参考案例 | 金融场景：汇率查询、交易分析模板 |
| Chain-of-Thought | 让 AI 分步推理 | 复杂问题要求 AI "先分析再回答" |
| 输出格式控制 | JSON/表格/代码格式 | vllm 后端添加 responseFormat 参数 |
| Prompt 变量模板 | 动态替换变量 | 后端 PromptTemplateService |

**实践任务**：在 vllm 后端添加 Prompt 模板功能

```java
// 新增: PromptTemplateService
// 模板示例:
// "你是一个${role}，请用${language}回答以下${domain}问题：${question}"
// 支持预设模板 + 自定义模板 + 前端模板库 UI
```

### 2.2 RAG（检索增强生成）入门

RAG 是让 AI 回答时先检索相关文档，再基于文档生成回答。这是企业 AI 应用的核心。

**架构**：

```
用户提问 → Embedding 向量化 → Vector DB 检索相似文档 → 拼接 Prompt → LLM 生成回答
```

**技术选型**：

| 组件 | 推荐 | 说明 |
|------|------|------|
| Embedding 模型 | OpenAI text-embedding-3-small 或 Qwen | 把文本转为向量 |
| Vector DB | Milvus（Go 写的，你熟悉）/ pgvector / Chroma | 存储和检索向量 |
| 文档解析 | Apache Tika / Unstructured.io | PDF/Word/HTML → 文本 |
| 分块策略 | 512-1024 token chunks + overlap | 控制检索精度 |

方案一：Apache Tika（推荐）
项	说明
原理	Tika 是 Apache 基金会的万能文档解析库，一个 jar 支持几十种格式
PDF/Word/HTML	全部原生支持，内部封装了 PDFBox、POI 等
依赖	tika-core + tika-parsers-standard-package（约 60MB，含所有解析器）
优点	一个依赖搞定所有格式；Java 生态成熟；解析质量高；你的 Spring 项目直接集成
缺点	依赖较重；PDF 解析偶有格式丢失（表格/图片），但纯文本知识够用

方案二：外部服务 Unstructured.io
项	说明
原理	Docker 部署 Unstructured API，HTTP 调用解析
优点	解析质量最高（表格、图片、OCR）；不增加 Java 依赖
缺点	需要额外部署 Docker 服务；网络调用延迟；对于当前阶段过重

**实践任务**：在 vllm 添加 RAG 端点

```
新增 API:
  POST /api/v1/chat/rag         — RAG 模式聊天
  POST /api/v1/knowledge/upload — 上传知识文档
  GET  /api/v1/knowledge/search — 检索知识库
```

**推荐资源**：
- LangChain RAG 文档 https://python.langchain.com/（概念层面）
- Milvus 官方文档 https://milvus.io/docs/（你 Go 背景会很快上手）

---

## 阶段三：AI Agent 开发（3-4 周） ✅ 已完成

> 目标：让 AI 不只是聊天，而是能执行操作、调用工具、自主完成任务

### 3.1 Function Calling（工具调用）

各大 LLM 提供商都支持 Function Calling，让 AI 决定何时调用外部工具。

**架构**：

```
用户提问 → LLM 判断是否需要调用工具 → 返回 tool_calls → 后端执行工具 → 结果回传 LLM → 生成最终回答
```

**后端实现（Java）**：

```java
// ChatRequest 新增字段
List<ToolDefinition> tools;     // 可用工具列表
// ChatResponse 新增字段
List<ToolCall> toolCalls;       // AI 决定调用的工具
// 新增 ToolExecutor
Map<String, ToolHandler> toolRegistry;
```

**可实现的工具示例**：

| 工具 | 说明 | 对接 |
|------|------|------|
| 查询资金余额 | `getAccountBalance(userId, currencyId)` | 直接调 Fund RPC |
| 查询交易记录 | `getTradeHistory(userId, marketId)` | 直接调 Trade RPC |
| 查询市场行情 | `getMarketPrice(symbol)` | 调外部行情 API |
| 执行 Shell 命令 | `executeCommand(cmd)` | 安全沙箱执行 |
| 查询数据库 | `queryDatabase(sql)` | 只允许 SELECT |

### 3.2 Multi-Agent 协作

复杂任务拆分给多个专业 Agent：

```
用户: "分析 BTC 市场并给出交易建议"
→ Market Analyst Agent（分析行情）
→ Risk Analyst Agent（评估风险）
→ Strategy Agent（综合建议）
→ 最终回答
```

**实践任务**：在 vllm 实现 Agent 调度框架

```
新增:
  AgentService — Agent 注册/调度
  AgentDefinition — 名称/角色/工具/Prompt
  AgentOrchestrator — 多 Agent 协作编排
```

**推荐资源**：
- OpenAI Function Calling 文档
- Anthropic Tool Use 文档
- 吴恩达 AI Agent 课程 (DeepLearning.AI)

### 3.3 Agent 交互体验升级 ✅ 已完成

> 目标：对标 ChatGPT/Claude 的交互体验，让 Agent 页面从"能用"变成"好用"

对标主流 AI 产品的差距分析：

| 功能             | 优先级 | 说明                                               | 学习价值                 |
| -------------- | --- | ------------------------------------------------ | -------------------- |
| **流式 SSE 输出**  | ⭐⭐⭐ | Agent 页面目前用 fetch+await 整体等待，改为 SSE 逐 token 流式输出 | 理解流式传输是现代 AI 应用的核心能力 |
| **Token 用量统计** | ⭐⭐⭐ | 后端已返回 token 数据，前端需展示每条消息的 token 消耗               | 理解 AI 成本和上下文窗口       |
| **消息操作**       | ⭐⭐  | 复制消息 / 重新生成 / 编辑后重发                              | 学习现代 AI 对话交互模式       |
| **代码块增强**      | ⭐⭐  | AI 返回代码时显示语言标签 + 一键复制                            | 提升开发效率               |
| **对话导出**       | ⭐   | 导出当前对话为 Markdown 文件                              | 实用功能                 |
| **上下文窗口指示器**   | ⭐   | 显示当前 token 用量占模型上限的百分比                           | 理解 LLM 上下文限制         |

#### 3.3.1 流式 SSE 输出（Agent 模式）✅

当前问题：Agent 页面 `sendMessage` 使用 `fetch + await resp.json()`，用户必须等整个回答（含工具循环）完成后才能看到任何内容。多 Agent 模式下可能等待 2-3 分钟白屏。

改进方案：后端 `/chat/agent/stream` 端点返回 SSE 事件流，前端逐 token 渲染。

```
后端事件类型:
  event: thinking    → "正在分析..."
  event: tool_call   → {tool:"getMarketPrice", args:{...}}
  event: tool_result → {tool:"getMarketPrice", result:{...}}
  event: content     → "BTC 当前价格"（逐 token）
  event: done        → {toolSteps:[...], tokens:{...}}
```

#### 3.3.2 Token 用量统计 ✅ 已完成

每条 AI 消息底部显示 token 消耗：

```
🤖 BTC 当前价格 $62,843...
─────────────────────────────
📝 3509 → 4218 tokens · 耗时 11.3s · qwen-plus
```

数据来源：后端 `ChatResponse` 已返回 `promptTokens` / `completionTokens`。

#### 3.3.3 消息操作 ✅ 已完成

每条 AI 消息 hover 时显示操作按钮：
- 📋 复制 — 复制消息文本到剪贴板
- 🔄 重新生成 — 基于相同问题重新请求
- ✏️ 编辑用户消息 — 编辑后重新发送

#### 3.3.4 代码块增强

Markdown 渲染的代码块添加：
- 右上角语言标签（java/python/vue 等）
- 一键复制按钮

---

## 阶段四：生产级 AI 应用（2-3 周）

> 目标：把实验项目变成可靠的生产系统

### 4.1 后端生产化

| 主题             | 改进点                                     | 优先级 |
| -------------- | --------------------------------------- | --- |
| 限流✅ 已完成        | 按用户/provider 限流，防 API Key 超额            | ⭐⭐⭐ |
| Token 计量 ✅ 已完成 | 记录 promptTokens/completionTokens，核算成本   | ⭐⭐⭐ |
| 错误重试           | Provider 不可用时自动切换（qwen→deepseek→openai） | ⭐⭐⭐ |
| 缓存             | 相同 Prompt 缓存回答（节省 Token 费用）             | ⭐⭐  |
| 异步日志           | AI 交互日志写入 MySQL/Kafka，便于审计              | ⭐⭐  |
| API Key 加密     | 配置中的 Key 改用 Vault 或环境变量                 | ⭐⭐  |

### 4.2 前端生产化

| 主题 | 改进点 | 优先级 |
|------|--------|--------|
| 部署 | `npm run build` → Nginx/CDN 部署 | ⭐⭐⭐ |
| 认证 | 用户登录 → JWT → 会话绑定 userId | ⭐⭐⭐ |
| 移动端适配 | PWA / 响应式优化 | ⭐⭐ |
| 暗色/亮色主题 | Tailwind dark mode 切换 | ⭐ |
| 国际化 | vue-i18n 中英文切换 | ⭐ |

### 4.3 监控与运维

| 监控项 | 方案 |
|--------|------|
| LLM 调用耗时 | Prometheus + Grafana |
| Token 消耗统计 | 按 provider/user 统计 |
| 错误率 | Provider 调用失败率 |
| 会话活跃度 | 在线会话数/消息量 |

---

## 阶段五：前沿拓展（持续）

> 目标：保持技术敏感度，跟进 AI 生态最新进展

### 5.1 推荐持续关注

| 方向                           | 为什么关注                             |
| ---------------------------- | --------------------------------- |
| MCP (Model Context Protocol) | Anthropic 推出的 Agent 通信标准，正在成为行业共识 |
| Local LLM (Ollama/vLLM)      | 本地部署大模型，数据不出网络，适合金融场景             |
| Embedding + Vector DB 生态     | Milvus/Qdrant/pgvector 快速迭代       |
| 多模态                          | 图/文/音/视频混合理解（GPT-4o/Qwen-VL）      |
| AI 安全                        | 金融场景合规、数据隐私、输出审查                  |

### 5.2 推荐社区/资讯

| 资源 | 频率 | 说明 |
|------|------|------|
| Hacker News AI 板块 | 每日 | 最新论文和产品 |
| GitHub Trending AI | 每周 | 开源项目动态 |
| 吴恩达 DeepLearning.AI 短课 | 每月1门 | 概念速览，1-2小时 |
| 各 LLM 提供商博客 | 每周 | OpenAI/Anthropic/阿里云更新 |

---

## 时间规划总览

```
Week 1-2   阶段一：Vue 3 进阶 + Chat UI 重构
Week 3-5   阶段二：Prompt Engineering + RAG 基础
Week 6-9   阶段三：AI Agent + Function Calling + Multi-Agent
Week 10-12 阶段四：生产化（限流/计量/认证/监控）
Week 13+   阶段五：前沿拓展（持续学习）
```

## 核心原则

1. **始终在 vllm 项目上实战** — 不要脱离项目空学理论
2. **后端优先发挥优势** — 你的 Java/Go 经验是核心竞争力，AI 后端比前端复杂得多
3. **前端够用就行** — Vue 3 精通到能独立写中等复杂度 UI 即可，不必追求前端专家
4. **每个阶段产出可运行的功能** — 不是"学完了"，而是"做完了"
5. **金融场景是最好的实践场** — vfund 项目本身就是绝佳的 AI + 金融实验平台

---

## 下一步立即行动

> 不用等，现在就可以开始

1. **拆 App.vue** — 把 460 行拆成 5 个组件 + Pinia store（阶段一第一个任务）
2. **添加 Prompt 模板库** — 后端 PromptTemplateService + 前端模板选择 UI
3. **研究 Milvus** — 为 RAG 做技术储备，你 Go 背景上手很快

做完这三件事，你就从"能调 API"进化到了"能设计 AI 行为"。