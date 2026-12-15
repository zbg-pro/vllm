package org.vtrade.llm.tool;

import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.util.*;

/**
 * 查询改写工具（Agentic RAG 核心）
 * <p>
 * 将用户的自然语言问题改写为 3-5 个适合向量检索的关键词组合。
 * 解决"明朝第三个皇帝"这类需要推理的问题直接检索匹配不到的痛点。
 * <p>
 * 典型 Agent 调用链：
 * 1. query_rewrite("明朝第三个皇帝是谁") → ["朱棣 永乐帝", "靖难之役", "明朝皇帝继位顺序"]
 * 2. knowledge_search(query="朱棣 永乐帝") → 检索成功
 */
@Slf4j
@Component
public class QueryRewriteTool implements ToolHandler {

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private LlmProperties properties;

    @Override
    public String getName() {
        return "query_rewrite";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "query_rewrite",
                "将用户的自然语言问题改写为多个适合知识库向量检索的关键词组合。"
                        + "当用户的问题包含序数词（如'第三个''最后一位'）、需要推理才能得出检索关键词时，"
                        + "应先调用此工具改写查询，再用改写结果调用 knowledge_search。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("question", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "用户的原始问题");
                        }});
                        put("knowledgeBase", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "知识库名称（可选，用于辅助改写）");
                        }});
                    }});
                    put("required", Collections.singletonList("question"));
                }}
        );
    }

    /**
     * 便捷方法：直接返回改写后的查询列表（供 AgenticRagService 编排使用）
     * <p>
     * 内部调用 execute() 并解析 JSON，返回 rewrittenQueries 数组。
     * 失败时返回原始问题（单元素列表）。
     */
    @SuppressWarnings("unchecked")
    public List<String> rewrite(String question) {
        try {
            String json = execute(Map.of("question", question));
            Map<String, Object> parsed = mapper.readValue(json, Map.class);
            Object queries = parsed.get("rewrittenQueries");
            if (queries instanceof List) {
                return (List<String>) queries;
            }
        } catch (Exception e) {
            log.warn("[QueryRewrite] rewrite() parse failed: {}", e.getMessage());
        }
        return Collections.singletonList(question);
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String question = (String) arguments.get("question");
        if (question == null || question.trim().isEmpty()) {
            return buildError("question 参数不能为空");
        }

        try {
            log.info("[QueryRewrite] Rewriting question: {}", question);

            LlmProperties.ProviderConfig ollamaConfig = properties.getProviders().get("ollama");
            if (ollamaConfig == null || ollamaConfig.getBaseUrl() == null) {
                log.warn("[QueryRewrite] Ollama provider not configured, fallback to original question");
                return buildFallbackResult(question);
            }

            String baseUrl = ollamaConfig.getBaseUrl();
            String apiKey = ollamaConfig.getApiKey() != null ? ollamaConfig.getApiKey() : "";
            String model = ollamaConfig.getDefaultModel() != null ? ollamaConfig.getDefaultModel() : "qwen3:8b";

            String rewritePrompt = buildRewritePrompt(question);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("stream", false);
            body.put("temperature", 0.3);

            List<Map<String, String>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", rewritePrompt));
            messages.add(Map.of("role", "user", "content", question));
            body.put("messages", messages);

            String jsonBody = mapper.writeValueAsString(body);

            long t0 = System.currentTimeMillis();
            String resp = HttpUtil.createPost(baseUrl + "/chat/completions")
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(30000)
                    .execute()
                    .body();
            long elapsed = System.currentTimeMillis() - t0;

            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, Map.class);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> choices = (List<Map<String, Object>>) respMap.get("choices");
            if (choices == null || choices.isEmpty()) {
                log.warn("[QueryRewrite] Empty response from LLM, fallback");
                return buildFallbackResult(question);
            }

            @SuppressWarnings("unchecked")
            Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
            String content = (String) message.get("content");

            List<String> rewrittenQueries = parseRewrittenQueries(content);

            log.info("[QueryRewrite] Rewritten in {}ms: {} → {}", elapsed, question, rewrittenQueries);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("originalQuestion", question);
            result.put("rewrittenQueries", rewrittenQueries);
            result.put("suggestion", "请使用 rewrittenQueries 中的关键词调用 knowledge_search 工具进行检索");
            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[QueryRewrite] Failed: {}", e.getMessage(), e);
            return buildFallbackResult(question);
        }
    }

    private String buildRewritePrompt(String question) {
        return "你是一个查询改写助手。用户会给你一个问题，你需要将其改写为 3-5 个适合知识库向量检索的关键词组合。\n\n"
                + "改写规则：\n"
                + "1. 如果问题包含序数词（如'第三个''最后一位''第N任'），根据你的知识推断具体对象，生成包含该对象名称的检索词\n"
                + "2. 每个改写查询应该是 3-8 个词的简洁组合，适合语义搜索\n"
                + "3. 覆盖不同角度：人物名、事件名、相关概念\n"
                + "4. 只输出改写后的查询，每行一个，不要加编号和解释\n\n"
                + "示例：\n"
                + "问题：明朝第三个皇帝是谁\n"
                + "朱棣 永乐帝 靖难之役\n"
                + "明朝皇帝继位顺序\n"
                + "朱棣 朱元璋 皇位传承\n";
    }

    List<String> parseRewrittenQueries(String content) {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> queries = new ArrayList<>();
        for (String line : content.trim().split("\n")) {
            String cleaned = line.trim()
                    .replaceAll("^[0-9]+[.、)]\\s*", "")
                    .replaceAll("^[\\-•*]\\s*", "");
            if (!cleaned.isEmpty() && cleaned.length() <= 100) {
                queries.add(cleaned);
            }
        }
        return queries.isEmpty() ? Collections.singletonList(content.trim()) : queries;
    }

    private String buildFallbackResult(String question) {
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("originalQuestion", question);
            result.put("rewrittenQueries", Collections.singletonList(question));
            result.put("suggestion", "改写服务暂不可用，请直接使用原始问题调用 knowledge_search");
            return mapper.writeValueAsString(result);
        } catch (Exception e) {
            return "{\"error\": \"查询改写失败且降级也失败\"}";
        }
    }

    private String buildError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"" + message + "\"}";
        }
    }
}
