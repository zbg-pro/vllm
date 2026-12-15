# RAG 评估体系开发计划

> 目标：从知识库自动生成测试 Q&A 集，跑检索得到 Recall@K / MRR / Precision@K 指标，
> 用数据驱动检索参数调优（阈值、chunk-size、BM25 开关等）。

---

## 一、整体流程（用户视角）

```
① 选知识库 → ② AI 生成测试集 → ③ 查看测试集 → ④ 跑评估 → ⑤ 看指标
                (可清空重来)     (可人工删差题)              (可调参数重跑)
```

### 页面效果草图

```
┌──────────────────────────────────────────────────────────────┐
│  📊 RAG 检索评估                                                │
├──────────────────────────────────────────────────────────────┤
│                                                                │
│  知识库: [明朝那些事儿 ▼]   chunk 数: 42                         │
│                                                                │
│  ┌─────────────────────────────────────────────────┐          │
│  │  Step 1：生成测试集                                 │          │
│  │                                                   │          │
│  │  每个 chunk 生成问题数: [3 ▼]                       │          │
│  │  LLM 模型: qwen3:8b                                │          │
│  │                                                   │          │
│  │  [🚀 生成测试集]  [🗑️ 清空]                         │          │
│  │                                                   │          │
│  │  状态: 已生成 126 个问题 (42 chunk × 3)               │          │
│  └─────────────────────────────────────────────────┘          │
│                                                                │
│  ┌─────────────────────────────────────────────────┐          │
│  │  Step 2：测试集预览 (可编辑/删除)                      │          │
│  │                                                   │          │
│  │  #1   Q: 永乐帝为什么要迁都北京？                      │          │
│  │       ← chunk #12 《迁都北京》                       │          │
│  │  #2   Q: 明朝哪个皇帝把首都迁到了北京？                   │          │
│  │       ← chunk #12 《迁都北京》                       │          │
│  │  ...                                              │          │
│  └─────────────────────────────────────────────────┘          │
│                                                                │
│  ┌─────────────────────────────────────────────────┐          │
│  │  Step 3：跑评估                                     │          │
│  │                                                   │          │
│  │  检索模式: (○) Dense only  (●) Hybrid( Dense+BM25) │          │
│  │  topK: [5]   minSim: [0.3]                         │          │
│  │                                                   │          │
│  │  [▶ 开始评估]                                      │          │
│  │                                                   │          │
│  │  进度: ████████░░░░ 84/126 (66%)                     │          │
│  └─────────────────────────────────────────────────┘          │
│                                                                │
│  ┌─────────────────────────────────────────────────┐          │
│  │  Step 4：评估结果                                   │          │
│  │                                                   │          │
│  │   Recall@5: ████████░░ 82%                         │          │
│  │   MRR:      ██████░░░░ 0.61                        │          │
│  │   Precision@5: ███████░░░ 64%                      │          │
│  │                                                   │          │
│  │   ❌ 未命中的问题 (22 个):                           │          │
│  │   #15  Q: 王守仁的心学核心观点是什么？                  │          │
│  │        期望: chunk #8 | 实际: 未找到                  │          │
│  │   ...                                              │          │
│  └─────────────────────────────────────────────────┘          │
│                                                                │
└──────────────────────────────────────────────────────────────┘
```

---

## 二、技术方案

### 数据结构

```java
// 一条测试问题
RagTestQuestion {
    String id;              // UUID
    String question;        // AI 生成的问题
    String expectedDocId;   // ground truth：答案所在 chunk 的 id
    String expectedTitle;   // chunk 标题（方便人看）
    String expectedContent; // chunk 内容前 200 字（方便人看）
    String knowledgeBase;   // 所属知识库
}

// 一次评估结果
RagEvalResult {
    // 指标汇总
    double recallAtK;       // 正确 chunk 在 top-K 里的比例
    double mrr;             // 平均倒数排名
    double precisionAtK;    // top-K 里正确 chunk 的比例
    int totalQuestions;
    int hitCount;

    // 明细（用于页面展示哪些没命中）
    List<EvalDetail> details;
}

EvalDetail {
    String question;
    String expectedDocId;
    String expectedTitle;
    int foundRank;          // 正确 chunk 在结果中排第几（-1 = 未命中）
    boolean hit;            // 是否在 top-K 里
    List<String> retrievedDocIds;   // 实际检索到的 top-K
    List<String> retrievedTitles;
}
```

### 存储方案

测试集用 JSON 文件持久化到磁盘（重启不丢）：

```
data/
└── rag-eval/
    └── 明朝那些事儿__testset.json    ← 按知识库隔离
```

### 后端 API 设计

| 接口 | 方法 | 作用 |
|------|------|------|
| `/api/v1/rag-eval/testset` | GET | 查看当前知识库的测试集 |
| `/api/v1/rag-eval/testset/generate` | POST | 生成测试集（参数：kb, questionsPerChunk, model） |
| `/api/v1/rag-eval/testset/clear` | DELETE | 清空知识库的测试集 |
| `/api/v1/rag-eval/testset/question/{id}` | DELETE | 删除单条问题 |
| `/api/v1/rag-eval/run` | POST | 跑评估（参数：kb, topK, minSim, useBM25） |
| `/api/v1/rag-eval/result` | GET | 查看上次评估结果 |

### 后端文件清单

| 文件 | 职责 |
|------|------|
| `model/RagTestQuestion.java` | 测试问题数据模型 |
| `model/RagEvalResult.java` | 评估结果数据模型（含 EvalDetail） |
| `service/RagEvalService.java` | 核心：生成测试集 + 跑评估 + 算指标 |
| `controller/RagEvalController.java` | REST API |

### 前端文件清单

| 文件 | 职责 |
|------|------|
| `chat-ui/src/stores/ragEval.js` | Pinia store，管理测试集/评估状态 |
| `chat-ui/src/views/RagEvalView.vue` | 评估页面（四步流程） |
| `chat-ui/src/router/index.js` | 加路由 `/rag-eval` |
| 各 View 的导航栏 | 加入"📊 评估"入口 |

### VectorStore 接口需新增方法

当前 `VectorStore` 接口没有"获取所有文档"的方法，生成测试集需要遍历 chunk：

```java
// VectorStore.java 新增
List<KnowledgeDocument> getAllDocuments(String knowledgeBase);
```

`InMemoryVectorStore` 和 `QdrantVectorStore` 各实现一份。

---

## 三、核心逻辑详解

### 3.1 生成测试集（RagEvalService.generateTestSet）

```
输入：knowledgeBase, questionsPerChunk (默认3), model (默认qwen3:8b)

1. vectorStore.getAllDocuments(knowledgeBase) → 拿到所有 chunk
2. 对每个 chunk，调 LLM 生成问题：
   Prompt: "以下是知识库的一个片段，请基于它生成 {n} 个不同的提问，
            要求问题可以用这个片段的内容直接回答。
            不要在问题中提及'片段'或'资料'，要像用户真实提问。
            返回 JSON 数组格式：["问题1", "问题2", "问题3"]"
   
   chunk.content 作为上下文
3. 解析 LLM 返回的 JSON，每个问题创建 RagTestQuestion
   - expectedDocId = chunk.id
4. 存入 JSON 文件
```

### 3.2 跑评估（RagEvalService.runEvaluation）

```
输入：knowledgeBase, topK (默认5), minSim (默认0.3), useBM25 (默认true)

1. 加载测试集
2. 对每条 RagTestQuestion：
   a. knowledgeService.search(kb, question, topK, minSim) → Dense 结果
   b. 如果 useBM25：bm25Store.search(kb, question, topK) → BM25 结果
   c. 合并结果（复用 AgenticRagService.mergeResults 逻辑）
   d. 在合并结果中找 expectedDocId：
      - 找到了 → foundRank = 它的排名(从1开始), hit = rank <= topK
      - 没找到 → foundRank = -1, hit = false
3. 汇总指标：
   - Recall@K = hit数 / 总问题数
   - MRR = Σ(1/foundRank) / 总问题数  （未命中的贡献0）
   - Precision@K = Σ(正确chunk数/topK) / 总问题数
```

### 3.3 指标公式

```
假设 3 个问题，topK=5：

Q1: 正确 chunk 排第 1 → hit=true,  rank=1,  1/rank=1.0
Q2: 正确 chunk 排第 3 → hit=true,  rank=3,  1/rank=0.33
Q3: 正确 chunk 不在   → hit=false, rank=-1, 1/rank=0

Recall@5    = 2/3 = 0.667       (2个命中 / 3个总数)
MRR         = (1.0+0.33+0)/3 = 0.444
Precision@5 = (1/5 + 1/5 + 0/5)/3 = 0.133  (top-5里正确chunk占比)
```

---

## 四、开发顺序（4 个阶段）

### 阶段 1：后端核心（无 UI，API 可测）

1. `VectorStore.getAllDocuments()` — 接口 + 两个实现
2. `RagTestQuestion.java` + `RagEvalResult.java` — 数据模型
3. `RagEvalService.java` — 生成测试集 + 跑评估 + 算指标 + JSON 持久化
4. `RagEvalController.java` — REST API
5. curl 验证：生成 → 查看 → 评估 → 结果

### 阶段 2：前端页面（Step 1-2：测试集管理）

6. `ragEval.js` store — API 调用封装
7. `RagEvalView.vue` — 页面布局 + 选知识库 + 生成测试集 + 测试集预览
8. 路由 + 导航入口
9. 页面验证：生成测试集 → 查看列表 → 删除单条 → 清空重建

### 阶段 3：前端页面（Step 3-4：评估 + 指标展示）

10. 评估表单（检索模式 / topK / minSim / useBM25）
11. 进度条（SSE 或轮询）
12. 指标展示（Recall / MRR / Precision 柱状条）
13. 未命中问题列表（带期望 chunk 和实际检索结果对比）

### 阶段 4：调参实验（学习价值）

14. 用评估系统做对比实验：
    - Dense only vs Hybrid (开关 BM25)
    - minSim 0.3 vs 0.4 vs 0.5
    - chunk-size 400 vs 600 vs 800（需重新入库）
    - 改写开 vs 关
15. 把实验结论记录到 `doc/rag-eval-experiments.md`

---

## 五、注意事项

1. **LLM 生成问题的质量**：qwen3:8b 可能生成太简单/太难的问题，允许用户在页面上删除差题
2. **生成耗时**：42 chunk × 3 问题 = 126 次 LLM 调用，需要异步执行 + 进度反馈
3. **chunk.id 一致性**：InMemoryVectorStore 的 id 是 UUID，重启后会变（重新入库）。评估应在同一次运行周期内完成，或用 Qdrant 持久化存储
4. **不修改现有代码**：评估系统是只读消费者，只调现有的 `search()` 方法，不改检索逻辑
