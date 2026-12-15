package org.vtrade.llm.model;

import lombok.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/**
 * 工具定义（告诉 LLM 有哪些工具可用）
 * <p>
 * 对应 OpenAI Function Calling 协议中的 tools 数组元素。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ToolDefinition {

    /** 固定 "function" */
    @Builder.Default
    private String type = "function";

    /** 函数定义 */
    private FunctionDef function;

    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FunctionDef {
        /** 函数名（对应 ToolHandler.getName()） */
        private String name;
        /** 函数描述（LLM 根据这个判断要不要用） */
        private String description;
        /** JSON Schema 参数定义 */
        private Map<String, Object> parameters;
    }

    /**
     * 快捷工厂方法
     */
    public static ToolDefinition function(String name, String description,
                                           Map<String, Object> parameters) {
        return ToolDefinition.builder()
                .type("function")
                .function(FunctionDef.builder()
                        .name(name)
                        .description(description)
                        .parameters(parameters)
                        .build())
                .build();
    }
}
