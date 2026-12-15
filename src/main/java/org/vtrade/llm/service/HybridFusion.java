package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Hybrid 检索融合器：使用 RRF（Reciprocal Rank Fusion）算法
 * 将 Dense（向量语义）和 Sparse（BM25 关键词）两路检索结果融合。
 * <p>
 * RRF 公式：score(doc) = sum( 1 / (k + rank_i) )，对每路检索中的排名 rank_i。
 * k 越大，对排名靠前的项权重越高（标准值 60）。
 * <p>
 * 优势：不需要分数归一化（两路分数尺度不同也能融合），只看排名。
 */
@Slf4j
@Component
public class HybridFusion {

    /**
     * RRF 融合两路检索结果
     *
     * @param denseResults  向量检索结果（已按相似度降序）
     * @param sparseResults BM25 检索结果（已按分数降序）
     * @param topK          融合后返回的最大数量
     * @param rrfK          RRF k 参数（通常 60）
     * @return 融合后的结果列表，source 标记为 "hybrid"
     */
    public List<VectorStore.SearchResult> fuse(
            List<VectorStore.SearchResult> denseResults,
            List<VectorStore.SearchResult> sparseResults,
            int topK, int rrfK) {

        Map<String, FusedEntry> fused = new LinkedHashMap<>();

        if (denseResults != null) {
            for (int rank = 0; rank < denseResults.size(); rank++) {
                VectorStore.SearchResult r = denseResults.get(rank);
                String docId = r.getDocument().getId() != null ? r.getDocument().getId()
                        : r.getDocument().getContent().hashCode() + "";
                double rrfScore = 1.0 / (rrfK + rank + 1);
                fused.computeIfAbsent(docId, k -> new FusedEntry(r.getDocument(), 0.0))
                        .addScore(rrfScore);
            }
        }

        if (sparseResults != null) {
            for (int rank = 0; rank < sparseResults.size(); rank++) {
                VectorStore.SearchResult r = sparseResults.get(rank);
                String docId = r.getDocument().getId() != null ? r.getDocument().getId()
                        : r.getDocument().getContent().hashCode() + "";
                double rrfScore = 1.0 / (rrfK + rank + 1);
                fused.computeIfAbsent(docId, k -> new FusedEntry(r.getDocument(), 0.0))
                        .addScore(rrfScore);
            }
        }

        List<VectorStore.SearchResult> results = fused.values().stream()
                .sorted(Comparator.comparingDouble(FusedEntry::getScore).reversed())
                .limit(topK)
                .map(e -> new VectorStore.SearchResult(e.getDocument(), e.getScore(), "hybrid"))
                .collect(Collectors.toList());

        log.info("[HybridFusion] Dense={}, Sparse={}, Fused={} (topK={}, rrfK={})",
                denseResults != null ? denseResults.size() : 0,
                sparseResults != null ? sparseResults.size() : 0,
                results.size(), topK, rrfK);

        return results;
    }

    private static class FusedEntry {
        final org.vtrade.llm.model.KnowledgeDocument document;
        double score;

        FusedEntry(org.vtrade.llm.model.KnowledgeDocument document, double score) {
            this.document = document;
            this.score = score;
        }

        void addScore(double delta) {
            this.score += delta;
        }

        double getScore() {
            return score;
        }

        org.vtrade.llm.model.KnowledgeDocument getDocument() {
            return document;
        }
    }
}
