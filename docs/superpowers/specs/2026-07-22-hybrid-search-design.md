# 设计文档：Lucene + HanLP + BM25 混合检索

- **状态**：已批准
- **日期**：2026-07-22
- **基线**：`chore/sb3-migration` 分支（JDK 17 + SB 3.3.5）
- **关联**：子项目 2（子项目 1 升级已完成）

---

## 一、架构

### 1.1 检索流程

```
用户问题
   |
   +-- retrievalStrategy = "dense"  --> Qdrant 向量检索 --> Rerank --> TopK
   |
   +-- retrievalStrategy = "sparse" --> Lucene BM25 检索 --> TopK
   |
   +-- retrievalStrategy = "hybrid" --> Qdrant + Lucene 并行检索
                                           |
                                       RRF 融合 (k=60)
                                           |
                                       Rerank (可选)
                                           |
                                        TopK
```

### 1.2 写入流程（双写）

```
KnowledgeService.upload()
   |
   +-- 1. chunkText() 分块
   +-- 2. embeddingService.embedBatch() 向量化
   +-- 3. 构建 KnowledgeDocument 列表
   +-- 4. vectorStore.addBatch()    --> Qdrant（向量索引）
   +-- 5. bm25Store.addBatch()      --> Lucene（倒排索引）[NEW]
```

### 1.3 关键设计决策

| 决策 | 理由 |
|------|------|
| BM25Store 独立接口，不复用 VectorStore | 语义不同：BM25 接收 query 文本，VectorStore 接收 query 向量 |
| SearchResult 新增 source 字段而非新建子类 | 最小改动，兼容现有代码 |
| RRF k=60 | 学术标准值，Elasticsearch 默认值 |
| hybrid 时 dense/sparse 各取 topK，RRF 后截断 | 简单有效，避免 candidateK 概念泛滥 |
| Lucene 索引持久化到磁盘 `./data/lucene/{kb}/` | 重启不丢失，与 Qdrant 对称 |
| 不回填旧数据 | 简化范围，旧库仅 dense，新上传才有双路 |

---

## 二、文件结构

### 2.1 新建文件

| 文件 | 职责 |
|------|------|
| `service/BM25Store.java` | BM25 检索抽象接口 |
| `service/LuceneBM25Store.java` | Lucene + HanLP 实现 |
| `service/HybridFusion.java` | RRF 融合算法 |

### 2.2 修改文件

| 文件 | 改动 |
|------|------|
| `service/VectorStore.java` | SearchResult 新增 `source` 字段 + getter |
| `service/KnowledgeService.java` | upload() 双写；deleteKnowledgeBase() 同步删 Lucene |
| `service/RagService.java` | retrieveWithRerank 改为 retrieve，支持三种策略 |
| `model/RagChatRequest.java` | 新增 `retrievalStrategy` 字段 |
| `config/LlmProperties.java` | RagConfig 新增 bm25 配置项 |
| `controller/KnowledgeController.java` | search 接口返回 source 信息 |
| `chat-ui/src/stores/ragChat.js` | 新增 retrievalStrategy ref |
| `chat-ui/src/views/RagChatView.vue` | 新增检索策略下拉选择 |
| `pom.xml` | 新增 lucene-core + hanlp 依赖 |

---

## 三、接口设计

### 3.1 BM25Store 接口

```java
public interface BM25Store {
    void addBatch(String knowledgeBase, List<KnowledgeDocument> docs);
    List<VectorStore.SearchResult> search(String knowledgeBase, String queryText, int topK);
    boolean deleteKnowledgeBase(String knowledgeBase);
    List<String> listKnowledgeBases();
}
```

### 3.2 SearchResult 变更

```java
class SearchResult {
    private final KnowledgeDocument document;
    private final double similarity;
    private final String source;  // "dense" | "sparse" | "hybrid"

    // 新增带 source 的构造器，旧构造器默认 source=null（兼容）
}
```

### 3.3 RagChatRequest 变更

```java
@Builder.Default
private String retrievalStrategy = "hybrid";  // dense | sparse | hybrid
```

### 3.4 RagConfig 变更

```yaml
vllm:
  rag:
    bm25-enabled: true
    lucene-index-path: ./data/lucene
    hybrid-rrf-k: 60
```

### 3.5 HybridFusion（RRF）

```java
public class HybridFusion {
    /**
     * RRF 融合：score = sum( 1 / (k + rank) )
     * 两路结果按 doc.getId() 去重，同 id 分数累加
     */
    public List<SearchResult> fuse(
        List<SearchResult> denseResults,
        List<SearchResult> sparseResults,
        int topK, int rrfK);
}
```

---

## 四、依赖

```xml
<!-- Lucene 核心 -->
<dependency>
    <groupId>org.apache.lucene</groupId>
    <artifactId>lucene-core</artifactId>
    <version>9.12.1</version>
</dependency>
<!-- Lucene 查询解析 -->
<dependency>
    <groupId>org.apache.lucene</groupId>
    <artifactId>lucene-queryparser</artifactId>
    <version>9.12.1</version>
</dependency>
<!-- HanLP 中文分词 -->
<dependency>
    <groupId>com.hankcs</groupId>
    <artifactId>hanlp</artifactId>
    <version>portable-1.8.4</version>
</dependency>
```
