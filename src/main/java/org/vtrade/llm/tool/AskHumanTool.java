package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.util.*;

/**
 * 人类询问工具
 * <p>
 * Agent 在推理过程中遇到关键决策时调用此工具，
 * 向人类提问并等待回答。
 * <p>
 * 执行后返回特殊标记 {@link #WAITING_HUMAN_PREFIX}，
 * AgentService.agentLoop 检测到后暂停循环，返回前端等待用户输入。
 */
@Slf4j
@Component
public class AskHumanTool implements ToolHandler {

    public static final String WAITING_HUMAN_PREFIX = "__WAITING_HUMAN__:";

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String getName() {
        return "askHuman";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "askHuman",
                "当你需要做关键决策时，调用此工具向用户提问。"
                        + "你应当给出 2-3 个建议选项，并说明推荐理由。"
                        + "用户回答后你会继续工作。"
                        + "适用场景：技术选型确认、方案审批、风险决策等。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("question", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "要向用户提出的问题");
                        }});
                        put("options", new LinkedHashMap<String, Object>() {{
                            put("type", "array");
                            put("items", new LinkedHashMap<String, Object>() {{
                                put("type", "string");
                            }});
                            put("description", "建议选项列表（2-3 个）");
                        }});
                        put("recommendation", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "你推荐的选项");
                        }});
                        put("recommendationReason", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "推荐理由");
                        }});
                    }});
                    put("required", Collections.singletonList("question"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String question = (String) arguments.get("question");
        if (question == null || question.trim().isEmpty()) {
            return toJsonError("question 参数不能为空");
        }

        @SuppressWarnings("unchecked")
        List<String> options = (List<String>) arguments.get("options");
        String recommendation = (String) arguments.get("recommendation");
        String recommendationReason = (String) arguments.get("recommendationReason");

        if (options == null || options.isEmpty()) {
            options = Arrays.asList("同意", "不同意", "需要更多信息");
        }

        log.info("[AskHuman] Agent asking human: {} (options: {})",
                truncate(question, 50), options);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("question", question);
        data.put("options", options);
        data.put("recommendation", recommendation);
        data.put("recommendationReason", recommendationReason);

        try {
            return WAITING_HUMAN_PREFIX + mapper.writeValueAsString(data);
        } catch (Exception e) {
            log.error("[AskHuman] Failed to serialize: {}", e.getMessage());
            return toJsonError("序列化失败: " + e.getMessage());
        }
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    private String toJsonError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"unknown error\"}";
        }
    }
}
