package org.vtrade.llm.tool;

import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 新闻检索工具
 * <p>
 * 调用 CryptoCompare 新闻 API（免费层级），查询加密货币相关新闻。
 */
@Slf4j
@Component
public class MarketNewsTool implements ToolHandler {

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String getName() {
        return "getMarketNews";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "getMarketNews",
                "查询加密货币市场的最新新闻和资讯。可用于了解市场动态、政策变化、技术进展等。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("category", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "新闻分类，如 BTC、ETH、Trading、Mining、Regulation，留空返回综合新闻");
                        }});
                    }});
                    put("required", Collections.emptyList());
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String category = (String) arguments.get("category");
        if (category == null || category.trim().isEmpty()) {
            category = "";
        }

        try {
            // CryptoCompare 免费新闻 API
            String url = "https://min-api.cryptocompare.com/data/v2/news/?lang=EN&sortOrder=latest";
            if (!category.isEmpty()) {
                url += "&categories=" + URLEncoder.encode(category.trim(), StandardCharsets.UTF_8.name());
            }

            log.info("[MarketNews] Querying category: {}", category.isEmpty() ? "all" : category);
            String response = HttpUtil.createGet(url)
                    .timeout(15000)
                    .execute()
                    .body();

            @SuppressWarnings("unchecked")
            Map<String, Object> data = mapper.readValue(response, Map.class);

            // Data 可能是 List（正常）或 Map（异常/错误响应），需防御性处理
            Object rawData = data.get("Data");
            List<Map<String, Object>> newsList;
            if (rawData instanceof List) {
                newsList = (List<Map<String, Object>>) rawData;
            } else {
                log.warn("[MarketNews] Unexpected 'Data' type: {}, response preview: {}",
                        rawData != null ? rawData.getClass().getSimpleName() : "null",
                        response.length() > 200 ? response.substring(0, 200) : response);
                newsList = Collections.emptyList();
            }

            if (newsList == null || newsList.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("news", Collections.emptyList());
                empty.put("message", "未找到相关新闻");
                return mapper.writeValueAsString(empty);
            }

            // 只取前 5 条
            List<Map<String, Object>> results = new ArrayList<>();
            int limit = Math.min(5, newsList.size());
            for (int i = 0; i < limit; i++) {
                Map<String, Object> news = newsList.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("title", news.get("title"));
                item.put("source", news.get("source_info") != null
                        ? ((Map<?, ?>) news.get("source_info")).get("name")
                        : news.get("source"));
                item.put("published", news.get("published_on"));
                item.put("url", news.get("url"));
                item.put("body", truncate(news.get("body") != null ? news.get("body").toString() : "", 300));
                results.add(item);
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", newsList.size());
            result.put("news", results);
            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[MarketNews] Query failed: {}", e.getMessage());
            try {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", "新闻查询失败: " + e.getMessage());
                return mapper.writeValueAsString(err);
            } catch (Exception ex) {
                return "{\"error\": \"新闻查询失败\"}";
            }
        }
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }
}
