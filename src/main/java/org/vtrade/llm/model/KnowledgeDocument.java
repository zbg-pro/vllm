package org.vtrade.llm.model;

import lombok.*;

import java.util.UUID;

/**
 * 知识库文档分块
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeDocument {

    /** 唯一 ID（UUID 格式，兼容 Qdrant point ID 要求） */
    @Builder.Default
    private String id = UUID.randomUUID().toString();

    /** 所属知识库名称 */
    private String knowledgeBase;

    /** 文档标题/来源 */
    private String title;

    /** 分块文本内容 */
    private String content;

    /** Embedding 向量 */
    private float[] embedding;

    /** 分块序号（在同一文档中） */
    private int chunkIndex;

    /** 上传时间戳 */
    private Long uploadedAt;

    /** 入库时使用的 embedding 提供商（用于查询时一致性校验；老数据为 null） */
    private String embeddingProvider;

    /** 入库时使用的 embedding 模型（用于查询时一致性校验；老数据为 null） */
    private String embeddingModel;

    /** 文本字符数 */
    public int contentLength() {
        return content != null ? content.length() : 0;
    }
}
