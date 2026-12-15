package org.vtrade.llm.model;

import lombok.*;

/**
 * RAG 模式聊天请求
 * <p>
 * 在普通聊天请求基础上，增加知识库检索参数。
 * 后端自动：embedding 查询 → 检索知识库 → 拼接上下文 → LLM 生成
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagChatRequest {

    /** 基础聊天参数（provider/model/messages/systemPrompt/sessionId 等） */
    private ChatRequest chatRequest;

    /** 要检索的知识库名称 */
    private String knowledgeBase;

    /** 检索返回的最大分块数 */
    @Builder.Default
    private int topK = 5;

    /** 相似度阈值（0-1，只返回高于此值的分块） */
    @Builder.Default
    private double minSimilarity = 0.3;

    /** embedding 提供商（null 则用默认） */
    private String embeddingProvider;

    /** embedding 模型（null 则用默认） */
    private String embeddingModel;

    /** 是否流式输出 */
    @Builder.Default
    private Boolean stream = false;

    /** 检索策略：dense（向量语义） | sparse（BM25 关键词） | hybrid（混合，默认） */
    @Builder.Default
    private String retrievalStrategy = "hybrid";

    /** 是否启用 GraphRAG 查询增强（默认 true，启用时用实体语义匹配扩展检索关键词） */
    @Builder.Default
    private Boolean graphRagEnabled = true;

    // ========== 便捷方法 ==========

    public String getProvider() {
        return chatRequest != null ? chatRequest.getProvider() : null;
    }

    public String getModel() {
        return chatRequest != null ? chatRequest.getModel() : null;
    }
}
