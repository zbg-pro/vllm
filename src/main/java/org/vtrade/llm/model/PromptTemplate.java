package org.vtrade.llm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Prompt 模板
 * <p>
 * 支持变量替换：模板中使用 ${varName} 语法，调用 render() 时替换为实际值。
 * <p>
 * 示例：
 * <pre>
 * PromptTemplate t = PromptTemplate.builder()
 *     .id("code-reviewer")
 *     .name("代码审查")
 *     .template("你是一个${role}，请审查以下${language}代码")
 *     .build();
 * String result = t.render(Map.of("role", "高级工程师", "language", "Java"));
 * // → "你是一个高级工程师，请审查以下Java代码"
 * </pre>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PromptTemplate {

    /** 模板唯一标识 */
    private String id;

    /** 模板名称（前端展示） */
    private String name;

    /** 模板描述 */
    private String description;

    /** 分类（如：开发、金融、通用） */
    private String category;

    /**
     * 模板内容，使用 ${变量名} 语法标记变量占位符
     * 例如："你是一个${role}，请用${language}回答以下问题"
     */
    private String template;

    /**
     * 模板中的变量列表（从 template 中自动解析或手动指定）
     */
    @Builder.Default
    private List<String> variables = new ArrayList<>();

    /**
     * 使用指定变量值渲染模板
     *
     * @param variableValues 变量名 → 变量值的映射
     * @return 渲染后的提示词文本
     */
    public String render(java.util.Map<String, String> variableValues) {
        String result = template;
        for (java.util.Map.Entry<String, String> entry : variableValues.entrySet()) {
            result = result.replace("${" + entry.getKey() + "}", entry.getValue());
        }
        return result;
    }

    /**
     * 不使用变量，直接返回模板原文（适用于无变量的模板）
     */
    public String render() {
        return template;
    }
}
