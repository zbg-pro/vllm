package org.vtrade.llm.service;

import org.vtrade.llm.model.KnowledgeDocument;

import java.util.List;
import java.util.Map;

/**
 * 向量存储抽象接口
 * <p>
 * 两种实现：
 * <ul>
 *   <li>{@link InMemoryVectorStore} — 内存 HashMap 实现（默认，重启丢失）</li>
 *   <li>{@link QdrantVectorStore} — Qdrant 向量数据库实现（持久化，需 Docker 部署）</li>
 * </ul>
 * 通过配置 <code>vllm.rag.vector-store-type=memory|qdrant</code> 切换。
 */
public interface VectorStore {

    /**
     * 检索结果
     */
    class SearchResult {
        private final KnowledgeDocument document;
        private final double similarity;
        private final String source;

        public SearchResult(KnowledgeDocument document, double similarity) {
            this(document, similarity, null);
        }

        public SearchResult(KnowledgeDocument document, double similarity, String source) {
            this.document = document;
            this.similarity = similarity;
            this.source = source;
        }

        public KnowledgeDocument getDocument() {
            return document;
        }

        public double getSimilarity() {
            return similarity;
        }

        public String getSource() {
            return source;
        }
    }

    // ==================== 写入 ====================

    /**
     * 添加文档分块到指定知识库
     */
    void add(String knowledgeBase, KnowledgeDocument doc);

    /**
     * 批量添加文档分块
     */
    void addBatch(String knowledgeBase, List<KnowledgeDocument> docs);

    // ==================== 检索 ====================

    /**
     * 向量相似度检索
     *
     * @param knowledgeBase 知识库名称
     * @param queryVector   查询向量
     * @param topK          返回最大数量
     * @param minSimilarity 最低相似度阈值
     * @return 按相似度降序排列的结果列表
     */
    List<SearchResult> search(String knowledgeBase, float[] queryVector,
                              int topK, double minSimilarity);

    // ==================== 管理 ====================

    /**
     * 列出所有知识库
     */
    List<String> listKnowledgeBases();

    /**
     * 获取知识库文档数
     */
    int getCount(String knowledgeBase);

    /**
     * 知识库名 → 存储层集合名。
     * <p>
     * 内存实现直接用库名；Qdrant 实现会做 ASCII 校验和 Base64 编码，
     * 例如 "mingchao-v1" → "kb_mingchao-v1"，"明朝那些事" → "kb_b64_..."。
     * 用于页面展示和人工核对，不参与业务逻辑。
     */
    default String getCollectionName(String knowledgeBase) {
        return knowledgeBase;
    }

    /**
     * 统计给定 chunk id 中有多少个在当前知识库真实存在。
     * <p>
     * 用于评估前校验测试集是否仍然有效：知识库重新上传后 chunk id 会变，
     * 旧测试集指向的 id 全部查不到，此时应提示重新生成而不是给出 0 分。
     * 默认实现无法校验，直接认为全部存在，避免误报。
     */
    default int countExistingIds(String knowledgeBase, java.util.Collection<String> ids) {
        return ids == null ? 0 : ids.size();
    }

    /**
     * 删除知识库
     */
    boolean deleteKnowledgeBase(String knowledgeBase);

    /**
     * 获取知识库统计信息
     */
    Map<String, Object> stats();

    /**
     * 获取知识库入库时使用的 embedding 模型信息（用于查询时一致性校验）。
     * <p>
     * 通过读取该知识库第一条记录的元数据得到。对于老数据（未记录模型信息），
     * 返回的 EmbeddingInfo 中 provider/model 为 null，调用方应放行不校验。
     *
     * @return 知识库为空时返回 null；否则返回 EmbeddingInfo（字段可能为 null）
     */
    EmbeddingInfo getEmbeddingInfo(String knowledgeBase);

    /**
     * 获取知识库所有文档分块（不含 embedding 向量，仅供评估等遍历场景使用）
     *
     * @return 文档列表（可能为空），每个文档的 embedding 字段可能为 null
     */
    List<KnowledgeDocument> getAllDocuments(String knowledgeBase);

    /**
     * Embedding 模型标识（用于入库/查询一致性校验）
     */
    class EmbeddingInfo {
        private final String provider;
        private final String model;

        public EmbeddingInfo(String provider, String model) {
            this.provider = provider;
            this.model = model;
        }

        public String getProvider() { return provider; }
        public String getModel() { return model; }
    }

    // ==================== 核心算法（静态工具方法） ====================

    /**
     * 余弦相似度
     * <pre>
     *   cos(θ) = (A · B) / (||A|| × ||B||)
     * </pre>
     *
     * @return [-1, 1] 之间的值，1 表示完全相同方向；任一向量为 null 或零向量返回 0
     */
    static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) {
            return 0.0;
        }
        double dotProduct = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dotProduct += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) return 0.0;
        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    /**
     * 欧氏距离（另一种相似度度量，越小越相似）
     */
    static double euclideanDistance(float[] a, float[] b) {
        double sum = 0.0;
        for (int i = 0; i < a.length; i++) {
            double diff = (double) a[i] - b[i];
            sum += diff * diff;
        }
        return Math.sqrt(sum);
    }
}
