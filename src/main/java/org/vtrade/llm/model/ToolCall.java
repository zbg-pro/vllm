package org.vtrade.llm.model;

import lombok.*;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 工具调用（LLM 返回的工具调用请求）
 * <p>
 * 当 LLM 判断需要调用工具时，返回此对象。
 * 后端执行后将结果作为 role=tool 消息回传。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ToolCall {

    /** 调用 ID（如 "call_abc123"，回传 tool 消息时用 tool_call_id 关联） */
    private String id;

    /** 固定 "function" */
    @Builder.Default
    private String type = "function";

    /** 函数调用详情 */
    @JsonProperty("function")
    private FunctionCall function;

    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FunctionCall {
        /** 函数名 */
        private String name;
        /** JSON 字符串参数（如 "{\"symbol\": \"BTC/USDT\"}"） */
        private String arguments;
    }
}
