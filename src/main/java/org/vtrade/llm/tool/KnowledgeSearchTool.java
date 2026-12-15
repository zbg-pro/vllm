package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.KnowledgeService;
import org.vtrade.llm.service.ToolHandler;
import org.vtrade.llm.service.VectorStore;

import java.util.*;

/**
 * 知识库检索工具
 * <p>
 * 复用现有 RAG 的 KnowledgeService.search()，
 * 让 Agent 能检索已上传的知识库文档。
 */
@Slf4j
@Component
public class KnowledgeSearchTool implements ToolHandler {

    @Autowired
    private KnowledgeService knowledgeService;

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String getName() {
        return "searchKnowledge";
    }

    @Override
    public ToolDefinition getDefinition() {
        // 动态获取可用知识库名，写入 description 让模型知道该用哪个库
        String kbList;
        try {
            List<String> names = knowledgeService.listKnowledgeBases();
            kbList = names.isEmpty() ? "（暂无知识库）" : String.join(", ", names);
        } catch (Exception e) {
            kbList = "（获取失败）";
        }
        final String finalKbList = kbList;

        return ToolDefinition.function(
                "searchKnowledge",
                "从本地知识库中检索与问题相关的文档。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("knowledgeBase", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "知识库名称。可用的知识库: [" + finalKbList + "]。必须从这个列表中选择一个，不要用 default。");
                        }});
                        put("query", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "检索的问题或关键词");
                        }});
                        put("topK", new LinkedHashMap<String, Object>() {{
                            put("type", "integer");
                            put("description", "返回结果数量，默认3");
                        }});
                    }});
                    put("required", Arrays.asList("knowledgeBase", "query"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String knowledgeBase = (String) arguments.get("knowledgeBase");
        String query = (String) arguments.get("query");
        int topK = arguments.get("topK") != null
                ? ((Number) arguments.get("topK")).intValue()
                : 3;

        if (knowledgeBase == null || knowledgeBase.trim().isEmpty()) {
            try {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", "knowledgeBase 参数不能为空");
                return mapper.writeValueAsString(err);
            } catch (Exception ex) {
                return "{\"error\": \"knowledgeBase 参数不能为空\"}";
            }
        }
        if (query == null || query.trim().isEmpty()) {
            try {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", "query 参数不能为空");
                return mapper.writeValueAsString(err);
            } catch (Exception ex) {
                return "{\"error\": \"query 参数不能为空\"}";
            }
        }

        try {
            log.info("[KnowledgeSearch] Searching kb='{}' query='{}'", knowledgeBase, query);

            List<VectorStore.SearchResult> results = knowledgeService.search(
                    knowledgeBase, query, topK, 0.3, null, null);

            // 库不存在或结果为空时，返回可用库名让模型自我纠正
            if (results.isEmpty()) {
                List<String> available = knowledgeService.listKnowledgeBases();
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("knowledgeBase", knowledgeBase);
                result.put("query", query);
                result.put("totalResults", 0);
                result.put("hint", "知识库 '" + knowledgeBase + "' 不存在或无结果。可用知识库: " + available);
                return mapper.writeValueAsString(result);
            }

            List<Map<String, Object>> items = new ArrayList<>();
            for (VectorStore.SearchResult r : results) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("title", r.getDocument().getTitle());
                item.put("content", r.getDocument().getContent());
                item.put("similarity", Math.round(r.getSimilarity() * 10000.0) / 10000.0);
                items.add(item);
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("knowledgeBase", knowledgeBase);
            result.put("query", query);
            result.put("totalResults", items.size());
            result.put("results", items);

            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[KnowledgeSearch] Search failed: {}", e.getMessage());
            try {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", "知识库检索失败: " + e.getMessage());
                return mapper.writeValueAsString(err);
            } catch (Exception ex) {
                return "{\"error\": \"知识库检索失败\"}";
            }
        }
    }
}
