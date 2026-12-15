package org.vtrade.llm.service;

import org.vtrade.llm.model.KnowledgeDocument;

import java.util.List;

/**
 * BM25 稀疏检索抽象接口（与 {@link VectorStore} 对称，但接收文本而非向量）。
 * <p>
 * 实现目前为 {@code LuceneBM25Store}（Lucene + HanLP 中文分词）。
 * 在 RAG 场景中与 {@link VectorStore} 配合实现 Hybrid Search：
 * <pre>
 *   Dense（向量语义） + Sparse（BM25 关键词） → RRF 融合 → Rerank
 * </pre>
 */
public interface BM25Store {

    /**
     * 批量写入文档分块到 Lucene 倒排索引
     *
     * @param knowledgeBase 知识库名称
     * @param docs          分块文档列表（需包含 content 字段用于索引）
     */
    void addBatch(String knowledgeBase, List<KnowledgeDocument> docs);

    /**
     * BM25 关键词检索
     *
     * @param knowledgeBase 知识库名称
     * @param queryText     查询文本（原始文本，内部分词）
     * @param topK          返回最大数量
     * @return 按 BM25 分数降序排列的结果，source 标记为 "sparse"
     */
    List<VectorStore.SearchResult> search(String knowledgeBase, String queryText, int topK);

    /**
     * 删除指定知识库的 Lucene 索引
     *
     * @return 是否删除成功
     */
    boolean deleteKnowledgeBase(String knowledgeBase);

    /**
     * 列出所有已创建 Lucene 索引的知识库名称
     */
    List<String> listKnowledgeBases();
}
