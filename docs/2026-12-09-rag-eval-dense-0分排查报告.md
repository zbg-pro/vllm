# rag-eval 选 Dense only 得 0 分排查报告

排查时间：2026-12-09
环境：本机 8090 / Qdrant 6333 (1.19.0) / Lucene `./data/lucene`
知识库：明朝那些事

## 结论

不是向量检索坏了。是评估测试集记录的文档 id 与 Qdrant 当前文档 id 完全对不上。测试集生成于 2026-07-26，Qdrant 里的 1709 条点在 2026-07-29 18:24 被整体重传过，全部换了新 UUID。命中判定用 id 精确相等，所以 dense 永远 0 命中。

## 证据

1. 检索本身正常。14:38 那次评估的日志显示每道题都召回了结果：

```
[Embedding] Calling http://127.0.0.1:11434/v1/embeddings, model=bge-m3, inputs=1
[QdrantVectorStore] Search kb='明朝那些事': found 7 results
[Knowledge] Search kb='明朝那些事': query='雒于仁的父亲曾师从哪位历史人物？', found 7 results (topK=7, minSim=0.3)
```

2. 测试集 id 与 Qdrant id 交集为 0：

```
测试集 expectedDocId 个数: 17
与 Qdrant id 的交集: 0
Qdrant 总点数: 1709，uploadedAt 全部为 2026-07-29 18:24
测试集文件时间: 2026-07-26 00:09
```

3. Lucene 索引仍是旧数据，所以 BM25 能命中：

```
Lucene numDocs = 2910
dce02270-b25e-4214-8790-914aea5747c1 （测试集里的旧 id）→ hits=1
00242ec1-5c66-4d8f-8948-15612b15f820 （Qdrant 当前 id）→ hits=0
```

结论：BM25 的 31/41 命中，是两个旧数据互相对上了，不是 BM25 比 dense 强。同时 Lucene 2910 条多于 Qdrant 1709 条，说明 Lucene 里还累积了历史重复块。

## 影响

- Dense only 评估结果恒为 0，不能作为向量检索质量的判断依据。
- Hybrid 评估偏高，因为 BM25 命中的是旧 id 的块，内容虽同但 id 体系已分裂。
- /rag 页面的正常问答不受影响，因为问答不校验 id，只看召回内容。

## 根因

知识库在 2026-07-29 被重新上传或重建过，Qdrant 的 collection 被清空重写，每个 chunk 重新生成 UUID。测试集与 Lucene 索引都没有同步重建。

## 修复方案（待确认）

方案 A：修测试集 id 映射（推荐，保留 41 题基准）
按 content 把测试集里的旧 id 映射到 Qdrant 里的新 id，写回 `data/rag-eval/明朝那些事__testset.json`。不动向量库，历史题面不变。

方案 B：重建 Lucene 索引
清空 `data/lucene/kb_b64_5piO5pyd6YKj5Lqb5LqL`，从 Qdrant 导出全部 1709 条按原 id 写回，消除两份存储的 id 分裂和 1201 条重复。做完再配合方案 A 或重新生成测试集。

方案 C：重新上传文档 + 重新生成测试集
最彻底，但会丢掉现有 41 题基准，历史评估数据不可比。

## 建议执行顺序

先做方案 A，让 dense 评估恢复可用；再评估是否需要方案 B 清理 Lucene 的 1201 条重复。

## 已实施的改进（2026-12-09 16:10）

1. 集合名可见化
   - `VectorStore` 新增 `getCollectionName(kb)`，Qdrant 实现复用 `toCollectionName`。
   - `/api/v1/knowledge/stats` 新增 `collections` 字段：库名 → Qdrant 集合名。
   - `/upload` 与 `/upload-file` 响应新增 `collectionName`。
   - `/rag-eval/testset` 响应新增当前库的 `collectionName`。

2. 上传页引导
   - 库名输入框下实时预览「写入 Qdrant 集合：kb_xxx」。
   - 库名含中文时提示改用英文，并显示会变成的 b64 名。
   - 左侧知识库列表每条显示集合名。

3. 测试集元信息
   - `RagTestQuestion` 新增 `collectionName`、`generatedAt`，旧 JSON 缺字段可正常读取。
   - 生成时写入这两个字段；页面测试集头部显示库名、集合名、生成时间、题数。

4. 评估前置校验
   - `VectorStore` 新增 `countExistingIds(kb, ids)`，Qdrant 用批量取点接口实现。
   - 评估开始时先校验测试集 id 是否存在于当前集合，一个都查不到就返回 `warning`，前端直接提示「测试集已失效」，不再输出误导性的 0 分。

5. 顺带修掉集合名解析的一个坑
   - `stripHashSuffix` 原来会把 `mingchao_2026` 这类以「下划线+数字」结尾的库名截成 `mingchao`。
   - 现在要求出现连续下划线（旧格式特征）才截断，新库名可以安全使用下划线数字。

## 重新上传操作要求

1. 先在 `/knowledge` 删除旧知识库（会同时清空 Qdrant 集合与 Lucene 索引，避免重复块）。
2. 库名使用小写英文加连字符，例如 `mingchao-v1`。
3. 上传后在列表确认集合名是 `kb_mingchao-v1`。
4. 重新生成测试集，再跑 Dense only 评估。

