# 问题报告：GraphRAG 实体索引从未写入 Qdrant，检索增强实际未生效

- 日期：2026-12-10
- 报告人：张玲（zhangling@bitv.com）
- 分析人：HighBlock-小叮当
- 结论：**前置缺陷**。实体抽取成功（663 个），但向量索引写入失败（POST 语义错误），导致 GraphRAG 查询增强永远返回空。采样 100 块是否足够的问题，在修复此缺陷前无法评估。

## 一、现象

`mingchao-naxieshi-V1` 抽取完成：`抽取完成：663 个实体（人物 279、组织 58、事件 18、时间 37、地点 68、概念 203），失败块 0/100`，页面实体卡也正常展示。

但调用 `POST /api/v1/graph/enhance`：

```json
{"question":"朱棣为什么迁都北京","matchedEntities":[],"enhancedKeywords":[]}
```

实体列表中明明存在「朱棣」「迁都北京」「靖难之役」「海瑞」「夺门之变」「李自成」，却一个都匹配不到。

## 二、根因链路

```mermaid
sequenceDiagram
    participant G as GraphRagService
    participant Q as Qdrant 1.19.0
    G->>G: 抽取 663 实体 → 持久化 JSON 成功
    G->>Q: POST /collections/kb_xxx_entities/points（upsert）
    Q-->>G: 400 {"status":{"error":"missing field `ids`"}}
    G->>G: 557 行 (String) 强转 status 抛 ClassCastException
    G->>G: catch 吞掉，只打 ERROR，流程仍报 Done
    Note over Q: 实体 collection points_count=0
```

1. **API 用错方法**：`GraphRagService.java:1025` 用 `HttpUtil.createPost` 做 upsert。Qdrant 1.19.0 中 `POST /collections/{name}/points` 是 **retrieve（按 ids 取点）**，upsert 必须用 `PUT`。该版本返回 400 `Format error in JSON body: missing field 'ids'`。
2. **错误被强转吞掉**：`GraphRagService.java:557` 直接 `(String) respMap.get("status")`，而错误响应里 `status` 是对象，抛 `ClassCastException`，被 565 行 catch 打成一条 ERROR，调用方无感知，最终仍打印 `Done`。
3. **实体检索自然为空**：`searchEntities` 发现 collection 为空（创建了但没有点），`enhanceQuery` 返回空列表。

## 三、证据

| 证据 | 内容 |
| --- | --- |
| 应用日志 | `16:46:21 ERROR [GraphRAG] Entity indexing failed ...: class java.util.LinkedHashMap cannot be cast to class java.lang.String` |
| 抽取进度 | `phase=DONE, entityCount=663, failedChunks=0/100, elapsedMs=1510778`（约 25 分钟） |
| Qdrant 版本 | `1.19.0` |
| 实体集合 | `kb_mingchao-naxieshi-V1_entities` points_count=0 |
| 复现 POST | `POST .../points` → HTTP 400 `{"status":{"error":"Format error in JSON body: missing field 'ids'..."}}` |
| 复现 PUT | `PUT .../points` → HTTP 200 `{"status":"ok"}` |
| 对照代码 | chunk 入库 `QdrantVectorStore.java:164` 用的正是 `HttpRequest.put`，1709 个 chunk 写入成功 |

## 四、影响

- GraphRAG 查询增强（`RagService.retrieve` 中 `getEnhancedKeywords`）当前对任何知识库都无效。
- 前端实体卡展示不受影响（读 JSON 文件），容易造成"抽取成功"的错觉。
- 用户感知的"GraphRAG 作用有限"实际是"GraphRAG 完全未生效"。
- 采样 100 块 vs 全量的效果对比，也必须在修复后才能做。

## 五、修复建议（待确认后执行）

1. `GraphRagService.upsertPoints`：`HttpUtil.createPost` → `HttpRequest.put`，与 `QdrantVectorStore` 保持一致。
2. `GraphRagService.java:557` status 解析改为 `instanceof String` 防护，与 `searchEntities` 第 616-618 行同款写法。
3. 可选加固：索引失败时把进度标记为 `FAILED`/`warnings`，不再报 `DONE`，避免再次静默。

## 六、修复后的验证

- 重新对 `mingchao-naxieshi-V1` 做一次抽取（或单独补建索引），确认 `points_count=663`。
- 调 `POST /api/v1/graph/enhance`，"海瑞为什么被弹劾""夺门之变是怎么发生的"应能匹配到实体并返回关键词。
- 再按方案 C 对比开关 GraphRAG 的检索命中率，决定是否投入全量抽取改造。
