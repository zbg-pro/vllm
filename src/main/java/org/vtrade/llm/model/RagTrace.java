package org.vtrade.llm.model;

import lombok.*;
import org.vtrade.llm.service.VectorStore;

import java.util.*;
import java.util.stream.Collectors;

/**
 * RAG 请求追踪记录（一次完整的 RAG 查询的全生命周期数据）
 * <p>
 * 用于可观测性：记录从用户提问到最终回答的每一步，
 * 包括检索到的 chunk、相似度分数、各阶段延迟、token 消耗。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagTrace {

    private String id;
    private long timestamp;
    private String mode;
    private String model;
    private String provider;
    private String knowledgeBase;
    private String query;

    private String retrievalStrategy;
    private long retrievalMs;
    private List<ChunkDetail> chunks;

    private int promptTokens;
    private int completionTokens;
    private long llmMs;
    private long totalMs;

    private String answer;

    private boolean badCase;
    private String badCaseCategory;
    private String badCaseNote;

    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChunkDetail {
        private String title;
        private double score;
        private String contentPreview;

        public static List<ChunkDetail> fromResults(List<VectorStore.SearchResult> results) {
            if (results == null) return Collections.emptyList();
            return results.stream()
                    .map(r -> {
                        String content = r.getDocument().getContent();
                        String preview = content != null && content.length() > 150
                                ? content.substring(0, 150) + "..." : content;
                        return ChunkDetail.builder()
                                .title(r.getDocument().getTitle())
                                .score(r.getSimilarity())
                                .contentPreview(preview)
                                .build();
                    })
                    .collect(Collectors.toList());
        }
    }

    public static final String BAD_RECALL_MISS = "RECALL_MISS";
    public static final String BAD_GENERATION = "GENERATION_FAIL";
    public static final String BAD_ANSWER_QUALITY = "ANSWER_QUALITY";
}
