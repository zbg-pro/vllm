# RAG 知识碎片全景图

> 记录当前 vllm 项目中 RAG 各环节的学习进度，标注已完成/缺失的碎片，指导下一步学习方向。
>
> 更新时间：2026-07-23（第七层评估体系完成）

---

## 全链路分层总览

```
文档入库          检索              查询处理         编排           生成          评估
─────────      ────────          ────────       ──────        ──────       ──────
✅ 解析         ✅ Dense           ✅ 改写          ✅ 基础RAG      ✅ Prompt     ✅ 测试集
✅ 分块         ✅ BM25            ✅ 多轮迭代       ✅ Agentic      ✅ 幻觉控制    ✅ 检索指标
❌ 元数据标签    ✅ 混合OR          ❌ 查询路由       ✅ Agent对比    ✅ 降级       ⚠️ 端到端评估
❌ 语义分块      ⚠️ RRF(未启用)                                    ⚠️ 引用溯源    ✅ 参数调优
                ⚠️ Rerank(未启用)
                                                              ▲
                                                              │
                                                           当前位置
```

**七层骨架已完整闭环，核心 RAG 能力全部掌握。剩余碎片为进阶优化。**

---

## 第 1 层 — 文档处理（入库）

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| 文档解析 | `DocumentParserService` | ✅ | 支持 PDF / Word / TXT |
| 固定分块 | `application.yml` chunk-size=600, overlap=350 | ✅ | 按固定字符数 + 滑动窗口 |
| **元数据/标签打标** | — | ❌ | 上传时标注文档类型（人物/事件/制度），检索时可按标签过滤 |
| **语义分块** | — | ❌ | 按标题/段落/语义边界切分，而非固定字符数 |
| Parent-Child 分块 | — | ❌ | 高级：小块检索命中后返回所属大块给 LLM |

## 第 2 层 — Embedding 与存储

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| Embedding 服务 | `EmbeddingService` + bge-m3 | ✅ | 本地 Ollama 调用 |
| 内存向量库 | `InMemoryVectorStore` (cosine) | ✅ | 余弦相似度，全内存计算 |
| 外部向量库 | `QdrantVectorStore` | ✅ | 生产级向量数据库 |
| 向量空间一致性校验 | `KnowledgeService.search()` | ✅ | 入库/查询 embedding 模型不一致时拒绝并提示 |

## 第 3 层 — 检索策略

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| Dense（向量语义检索） | `InMemoryVectorStore.search()` | ✅ | cosine 相似度，范围 [0, 1] |
| Sparse（BM25 关键词检索） | `LuceneBM25Store.search()` | ✅ | Lucene BM25，关键词精确匹配 |
| 混合检索（双路 OR + 去重） | `AgenticRagService.mergeResults()` | ✅ | BM25 先入优先，Dense 补充，按 docId 去重 |
| RRF 融合算法 | `HybridFusion.fuse()` | ⚠️ 已实现未接入 | 按排名融合 `1/(60+rank)`，两路都命中的文档分数叠加 |
| **Rerank 重排序** | `RerankService`（disabled） | ⚠️ 半成品 | 代码存在但配置中未启用，需接入 reranker 模型 |

### Dense vs BM25 分数差异（关键认知）

| | Dense（向量） | BM25（Lucene） |
|---|---|---|
| 算法 | 余弦相似度 (cosine) | BM25 公式 (TF-IDF 变体) |
| 范围 | **固定 [0, 1]** | **无上界 [0, +∞)** |
| 可比性 | 不同 query 间可比 | 同一 query 内可比，**跨 query 不可比** |
| 归一化 | 天然 0-1 | **不能简单除以固定值**，分数大小取决于查询长度/词频/IDF |

**结论**：BM25 分数不做数值归一化，当前架构用"OR 判断"策略（BM25 有结果=命中，Dense≥0.4=命中）是合理的。

### 评估实测：Hybrid vs Dense only（2026-07-23）

| 指标 | Hybrid (Dense+BM25) | Dense only | BM25 带来的提升 |
|------|-------------------|------------|----------------|
| Recall@5 | **84.9%** | 74.0% | **+10.9%** |
| MRR | **0.621** | 0.532 | +0.089 |
| Precision@5 | 17.0% | 14.8% | +2.2% |
| 未命中数 | 10 | 20 | **少一半** |

**关键发现**：Dense only 的 20 个未命中中，19 个是带具体人名/地名的精确查询（张璁、杨一清、张士诚等）。向量检索把"张璁"和"朝廷大臣"的向量搞混了，BM25 直接按关键词精确命中。**BM25 的核心价值在人名/地名等关键词查询场景。**

### 当前阈值设置

| 参数 | 值 | 作用 |
|------|---|------|
| `minSim`（候选集门槛） | 0.3 | `search()` 返回结果的最低门槛 |
| `SIMILARITY_THRESHOLD`（命中判断） | 0.4 | 是否触发"检索成功"的决策线 |
| `topK` | 5 | 每轮返回最大文档数 |

bge-m3 经验参考：0.3 宽松 / 0.4 适中 / 0.5-0.6 偏严 / 0.7+ 容易漏召回。当前 0.4 合理。

## 第 4 层 — 查询处理

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| 查询改写 | `QueryRewriteTool.rewrite()` | ✅ | LLM 生成 3-5 条改写查询 |
| 多轮迭代改写 | `AgenticRagService` Round 1-2 | ✅ | 每轮不同 prompt，Dense-only 检索 |
| **查询分类/路由** | — | ❌ | 问"冬凉夏暖是谁说的"→人物查询，优先 BM25；问"明朝经济制度"→语义查询，优先 Dense |
| **HyDE（假设性文档生成）** | — | ❌ | 进阶：让 LLM 先生成假设答案，用答案的向量去检索 |

## 第 5 层 — 编排策略

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| 基础 RAG | `RagService` | ✅ | 单轮检索 → 生成，前端"基础RAG"模式 |
| 固定编排 Agentic RAG | `AgenticRagService` | ✅ | 检索 → 改写 → 重检 → 降级，前端"智能问答"模式 |
| Agent 自由编排 | `AgentService` + `AgentOrchestrator` | ✅ | ReAct 模式，LLM 自主调用工具（qwen3:8b 上不稳定） |
| 三种模式对比 | 前端可切换 | ✅ | 学习目的：对比三种编排的优劣 |

### AgenticRagService 编排流程

```
Round 0: BM25 + Dense 双路并行检索
    ├─ BM25 有结果 OR Dense maxSim ≥ 0.4 → 命中 → 生成回答
    └─ 都没命中
Round 1: 查询改写 → Dense-only 检索 → 合并去重
    ├─ maxSim ≥ 0.4 → 呡中 → 生成回答
    └─ 未命中
Round 2: 再次改写 → Dense-only 检索 → 合并去重
    ├─ maxSim ≥ 0.4 → 命中 → 生成回答
    └─ 未命中
降级: LLM 自身知识回答，明确标注"知识库未找到"
```

## 第 6 层 — 生成控制

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| Context 构建 Prompt | `KnowledgeService.buildContext()` 7 条规则 | ✅ | 忠实原文/专注当前问题/禁止臆测/标注来源/知识库缺失/结构化/语言 |
| 幻觉控制 | Prompt 规则 1+3 | ✅ | 【忠实原文】保留语气不美化，【禁止臆测】不加原理解释 |
| 知识缺失降级 | `AgenticRagService` fallback | ✅ | 知识库未找到时标注"模型自身知识，请注意核实" |
| **引用溯源到具体文档** | 只标注 [参考资料 n] | ⚠️ | 目前只有编号标注，无文档级链接/高亮 |

## 第 7 层 — 评估体系

| 碎片 | 实现文件 | 状态 | 说明 |
|------|---------|------|------|
| 测试 Question 集 | `RagEvalService.generateTestSet()` | ✅ | AI 从 chunk 自动生成，大库采样 100 个，LLM 重试 3 次 |
| 检索质量指标 | `RagEvalService.runEvaluation()` | ✅ | Recall@K / MRR / Precision@K |
| 参数调优对比 | 前端页面可切换 Dense/Hybrid、调 topK/minSim | ✅ | 用数据驱动参数选择 |
| 端到端评估 | — | ⚠️ | Faithfulness（回答是否忠于原文）、Answer Relevance（回答是否切题）— 尚未实现 |

### 评估系统文件清单

| 文件                                  | 职责                              |
| ----------------------------------- | ------------------------------- |
| `model/RagTestQuestion.java`        | 测试问题数据模型                        |
| `model/RagEvalResult.java`          | 评估结果（含 EvalDetail 明细）           |
| `service/RagEvalService.java`       | 核心：生成测试集 + 跑评估 + 算指标 + JSON 持久化 |
| `controller/RagEvalController.java` | REST API（6 个接口）                 |
| `chat-ui/src/stores/ragEval.js`     | 前端 Pinia store                  |
| `chat-ui/src/views/RagEvalView.vue` | 评估页面（四步流程可视化）                   |
|                                     |                                 |

### 指标含义

| 指标 | 全称 | 算什么 | 通俗解释 |
|------|------|--------|---------|
| Recall@K | 召回率 | 正确 chunk 在不在 top-K 里 | "大海捞针，针在不在你捞上来的那批里" |
| MRR | 平均倒数排名 | 正确 chunk 排第几 | "排第 1 名得 1 分，第 2 名得 0.5 分，第 5 名得 0.2 分" |
| Precision@K | 精确率 | top-K 里有多少是对的 | "你捞上来的 5 个里有几个是针不是垃圾" |

### 评估 API

```
GET    /api/v1/rag-eval/testset?kb=xxx           查看测试集
POST   /api/v1/rag-eval/testset/generate          生成测试集
DELETE /api/v1/rag-eval/testset?kb=xxx            清空测试集
DELETE /api/v1/rag-eval/testset/question/{id}     删除单条问题
POST   /api/v1/rag-eval/run                        跑评估
GET    /api/v1/rag-eval/result?kb=xxx             查看上次结果
```

---

## 七层之外的进阶方向

| 方向                        | 当前状态              | 行业里在做什么                                     |
| ------------------------- | ----------------- | ------------------------------------------- |
| 多模态 RAG                   | 纯文本               | 图片/表格/PDF 图表也做 embedding 检索                 |
| GraphRAG                  | 没有                | 知识图谱 + 向量检索，回答跨文档推理问题                       |
| Self-RAG / Corrective RAG | 固定编排              | LLM 自己判断检索结果够不够，主动触发二次检索                    |
| 长上下文 vs RAG               | 没思考过              | 128K context window 后 RAG 还有必要吗？（有必要，但场景变了） |
| 生产工程                      | 内存存储              | 增量更新、版本管理、AB 测试、监控告警、灰度发布                   |
| Agent + RAG 深度结合          | 尝试过但 qwen3:8b 不稳定 | 更强的模型做多步推理检索                                |

## 剩余可做的优化碎片

### 1. 上传知识库打标签属性（第 1 层 — 元数据管理）

**解决什么**：上传文档时标注类型（人物/事件/制度），检索时可按标签过滤，减少噪声。

**怎么做**：
- `KnowledgeDocument` 增加 `tags` / `category` 字段
- 上传接口支持手动标注或 LLM 自动分类
- 检索时支持 `filter(tags=["人物"])` 参数

### 2. 提问类型判别属性（第 4 层 — 查询分类/路由）

**解决什么**：不同类型的问题适合不同检索策略，分类后路由到最优路径。

**怎么做**：
- LLM 对用户问题分类：关键词精确型 / 语义理解型 / 时间线型 / 人物关系型
- 关键词型 → BM25 优先；语义型 → Dense 优先
- 或：不分类，直接两路都跑（当前策略，已经够用）

### 3. Rerank 重排序接入（第 3 层）

**解决什么**：检索召回 top-K 后，用 reranker 模型重新打分排序，把最相关的排到前面。

**怎么做**：
- 启用 `bge-reranker-v2-m3`（已下载在 `models/` 目录）
- `RerankService` 接入检索流程，对 Hybrid 结果重排
- 用评估系统对比 Rerank 前/后的 MRR 变化

### 4. 端到端生成质量评估（第 7 层进阶）

**解决什么**：检索指标只能评估"找得准不准"，无法评估"回答好不好"。

**怎么做**：
- Faithfulness：LLM 判断回答是否忠于检索到的参考资料
- Answer Relevance：LLM 判断回答是否切题
- 类似 RAGAS 框架的思路，用 LLM-as-a-Judge

---

## 水平定位

七层全部完成（含评估实测数据），处于 **"能独立搭建和调优 RAG 系统的初级+"** 水平：
- 面试能过 RAG 这关
- 能独立负责一个小项目的 RAG 部分
- 用数据驱动的方式调优，而非拍脑袋

距"RAG 工程师"还差：生产化工程经验 + 前沿技术实践。
