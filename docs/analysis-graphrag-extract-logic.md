# GraphRAG 实体抽取逻辑分析

- 日期：2026-12-10
- 报告人：张玲（zhangling@bitv.com）
- 分析人：HighBlock-小叮当
- 结论：抽取确实按知识库 chunk 块数进行；每块一次 LLM 调用，最多抽 10 个实体；块数超过 100 时全量随机洗牌后取 100 块。

## 一、入口与链路

页面：`chat-ui/src/views/GraphRagView.vue`（`/graph`）→ store `chat-ui/src/stores/graphRag.js` → 后端 `POST /api/v1/graph/extract`（`GraphRagController.java:66`）→ `GraphRagService.extractEntities`。

```mermaid
flowchart LR
    A[GraphRagView 点开始抽取] --> B[POST /api/v1/graph/extract]
    B --> C[checkOllama 可用性]
    C --> D[smokeTestModel 冒烟测试]
    D --> E[getAllDocuments 取该 kb 全部 chunk]
    E --> F{chunk 数 > 100?}
    F -- 是 --> G[Collections.shuffle 随机打乱<br/>subList 0-100 采样]
    F -- 否 --> H[全部 chunk]
    G --> I[异步逐块抽取<br/>并发 2 路]
    H --> I
    I --> J[每块 1 次 LLM 调用<br/>最多抽 10 个实体]
    J --> K[按实体名合并去重<br/>sourceDocIds 累加]
    K --> L[持久化并展示实体卡]
```

## 二、采样规则（GraphRagService.java:156-163）

```java
List<KnowledgeDocument> docs = allDocs;
boolean sampled = false;
if (allDocs.size() > MAX_SAMPLE_CHUNKS) {   // MAX_SAMPLE_CHUNKS = 100
    Collections.shuffle(allDocs);            // 全量随机洗牌
    docs = allDocs.subList(0, MAX_SAMPLE_CHUNKS);
    sampled = true;
}
```

- 块数 ≤ 100：全部抽取，不采样。
- 块数 > 100：`Collections.shuffle` 对全量列表随机洗牌（Fisher-Yates），取前 100 块。是纯随机采样，不是按间距或按文档顺序取。
- 采样只影响实体抽取阶段；检索问答时仍是全库 chunk 参与。

## 三、每块抽取逻辑（GraphRagService.java:774-837）

- 每块一次独立 LLM 调用（Ollama `/chat/completions`）。
- 内容超过 1500 字符时只送前 1500 字符给模型（`snippet`）。
- 系统提示词要求抽出六类实体：PERSON / ORGANIZATION / EVENT / TIME / PLACE / CONCEPT。
- 提示词第 5 条：**最多提取 10 个最重要的实体**，防止输出过长被截断。
- `temperature=0.3`，`max_tokens=1000`（10 个实体约 800 token）。
- 不是每块固定 1 个实体：一块可能 0 个、几个或最多 10 个，由内容决定。
- 调用失败最多重试 2 次（共 3 次尝试，间隔 3 秒），超时 300 秒。
- 抽取并发默认 2（`rag.graphrag.extraction-concurrency`）。
- 返回 JSON 整体损坏时逐条抢救实体，坏一丢一。

## 四、实体合并（GraphRagService.java:229-254）

同一实体名（小写）合并为一张卡，`sourceDocIds` 累加记录出现在哪些块中；已有描述非空时保留首个描述。

## 五、对用户问题的逐条回答

| 问题 | 回答 |
| --- | --- |
| 是否按知识库 chunks 块数抽？ | 是，先取该 kb 全部 chunk，再按块数决定是否采样 |
| md-doc-test 39 个块，每块抽 1 个实体？ | 不是固定 1 个。每块一次 LLM 调用，抽 0-10 个实体，由内容决定 |
| 1000 个块是否随机最多抽 100？ | 是。全部随机洗牌后取前 100 块，纯随机采样 |
| 39 个块怎么抽？ | 39 ≤ 100，不采样，39 块全部逐块抽取 |

## 六、数据佐证

日志 `logs/spring.log` 中 `mingchao-naxieshi-V1` 共 1709 个 chunk，抽取时固定输出 `Sampled 100/1709 chunks`，与代码逻辑一致。`md-doc-test` 今日日志无抽取记录，块数以知识库页面展示为准。

## 七、附注

- 文档导入时切块：`KnowledgeService.chunkText` 按段落（`\n\n+`）拆分，单段超过 1200 字符（`chunkSize` 默认值）再按句子级拆分，相邻块保留 overlap。因此"页面数"与"chunk 数"不一定相等，以实际入库块数为准。
- 39 块全量抽取的耗时≈39 次调用 ÷ 并发 2，单块约 10 秒起，Ollama 较慢时更久，属正常。
