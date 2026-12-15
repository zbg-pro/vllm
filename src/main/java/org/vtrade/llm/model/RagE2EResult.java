package org.vtrade.llm.model;

import lombok.*;

import java.util.ArrayList;
import java.util.List;

/**
 * RAG 端到端评估结果（LLM-as-a-Judge）
 * <p>
 * 对测试集中每个问题执行完整 RAG 流程（检索 → 生成答案 → LLM 裁判打分），
 * 评估两个维度：
 * <ul>
 *   <li>Faithfulness — 答案是否忠于检索到的参考资料（不编造）</li>
 *   <li>Answer Relevance — 答案是否切题回答了用户问题</li>
 * </ul>
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagE2EResult {

    /** 平均忠实度（0-1，越高越好） */
    private double avgFaithfulness;

    /** 平均切题度（0-1，越高越好） */
    private double answerRelevance;

    /** 总问题数 */
    private int totalQuestions;

    /** 评估参数 */
    private int topK;
    private double minSim;
    private boolean useBM25;
    private boolean useRerank;
    private String model;

    /** 裁判模型信息 */
    private String judgeProvider;
    private String judgeModel;

    /** 每条问题的端到端评估明细 */
    @Builder.Default
    private List<E2EDetail> details = new ArrayList<>();

    /**
     * 单条问题的端到端评估明细
     */
    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class E2EDetail {

        /** 问题文本 */
        private String question;

        /** LLM 生成的答案 */
        private String generatedAnswer;

        /** 忠实度（0-1）：答案能否从参考资料推导 */
        private double faithfulness;

        /** 切题度（0-1）：答案是否回答了问题 */
        private double answerRelevance;

        /** 裁判理由 */
        private String judgeReason;

        /** 检索到的 chunk 数量 */
        private int retrievedCount;
    }
}
