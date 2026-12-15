package org.vtrade.llm.model;

import lombok.*;
import java.util.List;

/**
 * 子 Agent 定义
 * <p>
 * 描述一个子 Agent 的角色、能力范围和可用工具。
 * 编排者（Orchestrator）根据这些定义决定何时调用哪个子 Agent。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentDefinition {

    /** Agent 名称（唯一标识，如 marketAnalyst） */
    private String name;

    /** Agent 描述（编排者 LLM 根据这个判断要不要调用此 Agent） */
    private String description;

    /** Agent 系统提示词（定义角色、专长、行为约束） */
    private String systemPrompt;

    /** 允许使用的工具名称列表（对应 ToolHandler.getName()） */
    private List<String> allowedTools;
}
