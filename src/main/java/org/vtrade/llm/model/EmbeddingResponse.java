package org.vtrade.llm.model;

import lombok.*;

import java.util.Collections;
import java.util.List;

/**
 * Embedding 响应模型
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmbeddingResponse {

    /** 向量列表（单条时 size=1） */
    @Builder.Default
    private List<float[]> embeddings = Collections.emptyList();

    /** 使用的模型名 */
    private String model;

    /** Token 消耗 */
    private Integer promptTokens;

    /** 总 Token 消耗 */
    private Integer totalTokens;

    /** 错误信息 */
    private ErrorInfo error;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ErrorInfo {
        private String code;
        private String message;
    }
}
