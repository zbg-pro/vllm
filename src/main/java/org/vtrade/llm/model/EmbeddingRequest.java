package org.vtrade.llm.model;

import lombok.*;

import java.util.Collections;
import java.util.List;

/**
 * Embedding 请求模型（调用 OpenAI 兼容 /v1/embeddings）
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmbeddingRequest {

    /** 要向量化的文本 */
    private String input;

    /** 要向量化的文本列表（批量模式） */
    @Builder.Default
    private List<String> inputs = Collections.emptyList();

    /** Embedding 模型名称 */
    private String model;

    /** 提供商代码 */
    private String provider;

    /**
     * 是否批量模式
     */
    public boolean isBatch() {
        return inputs != null && !inputs.isEmpty();
    }
}
