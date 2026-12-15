package org.vtrade.llm.model;

import lombok.*;

import java.util.ArrayList;
import java.util.List;

/**
 * RAG 检索评估结果
 * <p>
 * 对测试集中每个问题跑检索后，汇总计算三个核心指标：
 * <ul>
 *   <li>Recall@K — 正确 chunk 出现在 top-K 中的比例</li>
 *   <li>MRR — 平均倒数排名（1/rank 的平均）</li>
 *   <li>Precision@K — top-K 中正确 chunk 的平均占比</li>
 * </ul>
 * 同时保留每条问题的明细，用于页面展示哪些没命中。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagEvalResult {

    /** Recall@K：正确 chunk 在 top-K 里的问题占比 */
    private double recallAtK;

    /** MRR：平均倒数排名 */
    private double mrr;

    /** Precision@K：top-K 中正确 chunk 的平均占比 */
    private double precisionAtK;

    /** 总问题数 */
    private int totalQuestions;

    /** 命中数（正确 chunk 在 top-K 内） */
    private int hitCount;

    /** 未命中数 */
    private int missCount;

    /** 评估参数 */
    private int topK;
    private double minSim;
    private boolean useBM25;
    private boolean useRerank;
    /** 是否启用 GraphRAG 扩词（组合维度之一） */
    private boolean graphRagEnabled;

    /** 评估完成时间（毫秒时间戳），用于历史结果按时间展示 */
    private long evaluatedAt;

    /** 组合标识，如 hybrid-rerank-graphrag，用于同组合覆盖 */
    private String comboKey;

    /** 前置校验未通过时的提示（如测试集已失效），非空时各项指标无意义 */
    private String warning;

    /** 每条问题的评估明细 */
    @Builder.Default
    private List<EvalDetail> details = new ArrayList<>();

    /**
     * 单条问题的评估明细
     */
    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalDetail {

        /** 问题文本 */
        private String question;

        /** 期望的 chunk id */
        private String expectedDocId;

        /** 期望的 chunk 标题 */
        private String expectedTitle;

        /** 期望的 chunk 内容摘要 */
        private String expectedSnippet;

        /** 正确 chunk 在结果中的排名（从 1 开始，-1 = 未命中） */
        private int foundRank;

        /** 是否在 top-K 内命中 */
        private boolean hit;

        /** 实际检索到的 top-K 文档标题列表 */
        @Builder.Default
        private List<String> retrievedTitles = new ArrayList<>();

        /** 实际检索到的 top-K 文档内容摘要列表 */
        @Builder.Default
        private List<String> retrievedSnippets = new ArrayList<>();

        /** 实际检索到的 top-K 文档相似度列表 */
        @Builder.Default
        private List<Double> retrievedScores = new ArrayList<>();
    }
}
