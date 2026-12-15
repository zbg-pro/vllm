package org.vtrade.llm.service;

import org.vtrade.llm.model.ToolDefinition;
import java.util.Map;

/**
 * 工具处理器接口（每个工具实现此接口）
 * <p>
 * 工具是开发者事先定义好的，LLM 只能选择调用，不能自己发明工具。
 */
public interface ToolHandler {

    /**
     * 工具名称，必须与 ToolDefinition.function.name 一致
     */
    String getName();

    /**
     * 工具定义（传给 LLM 的"说明书"）
     */
    ToolDefinition getDefinition();

    /**
     * 执行工具
     *
     * @param arguments LLM 传来的参数（已从 JSON 字符串解析为 Map）
     * @return JSON 字符串结果（回传给 LLM）
     */
    String execute(Map<String, Object> arguments);
}
