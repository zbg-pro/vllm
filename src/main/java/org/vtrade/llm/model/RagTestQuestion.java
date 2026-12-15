package org.vtrade.llm.model;

import lombok.*;

import java.util.UUID;

/**
 * RAG 评估测试问题
 * <p>
 * 由 AI 从知识库 chunk 自动生成，每条问题绑定一个 ground truth chunk（expectedDocId）。
 * 评估时用该问题跑检索，检查 expectedDocId 是否出现在 top-K 结果中。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagTestQuestion {

    @Builder.Default
    private String id = UUID.randomUUID().toString();

    /** AI 生成的问题文本 */
    private String question;

    /** ground truth：答案所在 chunk 的 id */
    private String expectedDocId;

    /** chunk 标题（方便人看） */
    private String expectedTitle;

    /** chunk 内容前 200 字（方便人看） */
    private String expectedSnippet;

    /** 所属知识库 */
    private String knowledgeBase;

    /** 生成时对应的 Qdrant 集合名（便于人工核对数据代次，旧数据可能为空） */
    private String collectionName;

    /** 生成时间（epoch 毫秒，旧数据可能为空） */
    private Long generatedAt;
}
