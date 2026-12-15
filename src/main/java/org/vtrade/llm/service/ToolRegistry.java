package org.vtrade.llm.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.ToolDefinition;

import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具注册表
 * <p>
 * 启动时自动扫描所有 {@link ToolHandler} Bean 并注册。
 * 每个工具需同时注册：处理器（执行逻辑）+ 定义（传给 LLM 的说明书）。
 */
@Slf4j
@Service
public class ToolRegistry {

    private final Map<String, ToolHandler> handlers = new ConcurrentHashMap<>();
    private final Map<String, ToolDefinition> definitions = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired(required = false)
    private List<ToolHandler> autoWiredHandlers;

    /**
     * 启动时自动扫描并注册所有 ToolHandler Bean
     */
    @PostConstruct
    public void init() {
        if (autoWiredHandlers != null) {
            for (ToolHandler handler : autoWiredHandlers) {
                ToolDefinition definition = handler.getDefinition();
                register(handler, definition);
            }
        }
        log.info("[ToolRegistry] Registered {} tools: {}", handlers.size(), handlers.keySet());
    }

    /**
     * 注册工具
     */
    public void register(ToolHandler handler, ToolDefinition definition) {
        String name = handler.getName();
        handlers.put(name, handler);
        definitions.put(name, definition);
        log.debug("[ToolRegistry] Registered tool: {}", name);
    }

    /**
     * 执行工具
     *
     * @param toolName 工具名称
     * @param args     参数（从 LLM 的 JSON 字符串解析而来）
     * @return JSON 字符串结果
     */
    public String execute(String toolName, Map<String, Object> args) {
        ToolHandler handler = handlers.get(toolName);
        if (handler == null) {
            log.warn("[ToolRegistry] Unknown tool: {}", toolName);
            return buildJsonError("未知工具: " + toolName);
        }
        try {
            log.info("[ToolRegistry] ▶ 执行工具: {} args={}", toolName, args);
            long start = System.currentTimeMillis();
            String result = handler.execute(args);
            long cost = System.currentTimeMillis() - start;
            String preview = result != null && result.length() > 200
                    ? result.substring(0, 200) + "..." : result;
            log.info("[ToolRegistry] ✓ 工具 {} 完成 ({}ms) result={}", toolName, cost, preview);
            return result;
        } catch (Exception e) {
            log.error("[ToolRegistry] ✗ 工具 {} 执行失败: {}", toolName, e.getMessage(), e);
            return buildJsonError("工具执行失败: " + e.getMessage());
        }
    }

    /**
     * 安全构建 JSON 错误响应
     */
    private String buildJsonError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"unknown error\"}";
        }
    }

    /**
     * 获取所有已注册的工具定义（传给 LLM 的）
     */
    public List<ToolDefinition> getAllDefinitions() {
        List<ToolDefinition> result = new ArrayList<>();
        for (Map.Entry<String, ToolHandler> entry : handlers.entrySet()) {
            result.add(entry.getValue().getDefinition());
        }
        return result;
    }

    /**
     * 获取指定工具的定义
     */
    public ToolDefinition getDefinition(String name) {
        return definitions.get(name);
    }
}
