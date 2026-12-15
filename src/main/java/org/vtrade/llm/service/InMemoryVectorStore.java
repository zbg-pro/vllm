package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.model.KnowledgeDocument;

import java.util.*;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 内存向量存储实现（默认）
 * <p>
 * 基于余弦相似度的轻量向量检索引擎。
 * 适合学习和小规模知识库场景（< 10万条）。
 * <p>
 * <b>⚠️ 重启丢失</b>：数据存在 JVM 内存中，服务重启后清空。
 * 生产环境请使用 {@link QdrantVectorStore}。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "vllm.rag.vector-store-type", havingValue = "memory", matchIfMissing = true)
public class InMemoryVectorStore implements VectorStore {

    /**
     * 知识库 → 文档分块列表
     * kbName → [KnowledgeDocument, ...]
     */
    private final Map<String, List<KnowledgeDocument>> store = new ConcurrentHashMap<>();

    // ==================== 写入 ====================

    @Override
    public void add(String knowledgeBase, KnowledgeDocument doc) {
        store.computeIfAbsent(knowledgeBase, k -> Collections.synchronizedList(new ArrayList<>()))
                .add(doc);
        log.debug("[InMemoryVectorStore] Added chunk '{}' to kb='{}' (total: {})",
                doc.getId(), knowledgeBase, getCount(knowledgeBase));
    }

    @Override
    public void addBatch(String knowledgeBase, List<KnowledgeDocument> docs) {
        if (docs == null || docs.isEmpty()) return;
        store.computeIfAbsent(knowledgeBase, k -> Collections.synchronizedList(new ArrayList<>()))
                .addAll(docs);
        log.info("[InMemoryVectorStore] Added {} chunks to kb='{}' (total: {})",
                docs.size(), knowledgeBase, getCount(knowledgeBase));
    }

    // ==================== 检索 ====================

    @Override
    public List<SearchResult> search(String knowledgeBase, float[] queryVector,
                                     int topK, double minSimilarity) {
        List<KnowledgeDocument> docs = store.get(knowledgeBase);
        if (docs == null || docs.isEmpty()) {
            return Collections.emptyList();
        }

        // 复制快照避免并发修改异常（synchronizedList 在 parallelStream 遍历时
        // 若同时有 add 操作，sorted/limit 等有状态操作可能抛 CME）
        @SuppressWarnings("unchecked")
        KnowledgeDocument[] snapshot = docs.toArray(new KnowledgeDocument[0]);

        return Arrays.stream(snapshot)
                .parallel()
                .filter(doc -> doc != null && doc.getEmbedding() != null)
                .map(doc -> {
                    double sim = VectorStore.cosineSimilarity(queryVector, doc.getEmbedding());
                    return new SearchResult(doc, sim);
                })
                .filter(r -> r.getSimilarity() >= minSimilarity)
                .sorted((a, b) -> Double.compare(b.getSimilarity(), a.getSimilarity()))
                .limit(topK)
                .collect(Collectors.toList());
    }

    // ==================== 管理 ====================

    @Override
    public List<String> listKnowledgeBases() {
        return new ArrayList<>(store.keySet());
    }

    @Override
    public int getCount(String knowledgeBase) {
        List<KnowledgeDocument> docs = store.get(knowledgeBase);
        return docs != null ? docs.size() : 0;
    }

    @Override
    public boolean deleteKnowledgeBase(String knowledgeBase) {
        List<KnowledgeDocument> removed = store.remove(knowledgeBase);
        if (removed != null) {
            log.info("[InMemoryVectorStore] Deleted kb='{}' ({} chunks)", knowledgeBase, removed.size());
            return true;
        }
        return false;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("type", "memory");
        stats.put("totalKbs", store.size());
        int totalChunks = store.values().stream().mapToInt(List::size).sum();
        stats.put("totalChunks", totalChunks);
        Map<String, Integer> kbStats = new LinkedHashMap<>();
        store.forEach((name, docs) -> kbStats.put(name, docs.size()));
        stats.put("knowledgeBases", kbStats);
        return stats;
    }

    @Override
    public EmbeddingInfo getEmbeddingInfo(String knowledgeBase) {
        List<KnowledgeDocument> docs = store.get(knowledgeBase);
        if (docs == null || docs.isEmpty()) {
            return null;
        }
        KnowledgeDocument sample = docs.get(0);
        return new EmbeddingInfo(sample.getEmbeddingProvider(), sample.getEmbeddingModel());
    }

    @Override
    public List<KnowledgeDocument> getAllDocuments(String knowledgeBase) {
        List<KnowledgeDocument> docs = store.get(knowledgeBase);
        if (docs == null || docs.isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<>(docs);
    }
}
