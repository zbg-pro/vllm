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
 * 行情查询工具
 * <p>
 * 调用 CoinGecko 公开 API（免费，无需 API Key），
 * 查询加密货币当前价格和 24h 涨跌幅。
 */
@Slf4j
@Component
public class MarketPriceTool implements ToolHandler {

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String getName() {
        return "getMarketPrice";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "getMarketPrice",
                "查询加密货币的当前市场价格和24小时涨跌幅。支持的币种：bitcoin(BTC)、ethereum(ETH)、solana(SOL)、ripple(XRP)等。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("coinId", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "CoinGecko 币种ID，如 bitcoin、ethereum、solana");
                        }});
                    }});
                    put("required", Collections.singletonList("coinId"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String coinId = (String) arguments.get("coinId");
        if (coinId == null || coinId.trim().isEmpty()) {
            coinId = "bitcoin";
        }
        coinId = coinId.trim().toLowerCase();

        try {
            String encodedCoinId = URLEncoder.encode(coinId, StandardCharsets.UTF_8.name());
            String url = String.format(
                    "https://api.coingecko.com/api/v3/simple/price?ids=%s&vs_currencies=usd&include_24hr_change=true&include_market_cap=true",
                    encodedCoinId);

            log.info("[MarketPrice] Querying: {}", coinId);
            String response = HttpUtil.createGet(url)
                    .timeout(15000)
                    .execute()
                    .body();

            // 解析返回并构建结构化结果
            @SuppressWarnings("unchecked")
            Map<String, Object> data = mapper.readValue(response, Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> coinData = (Map<String, Object>) data.get(coinId);

            if (coinData == null) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", "未找到币种: " + coinId);
                return mapper.writeValueAsString(err);
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("coin", coinId);
            result.put("price_usd", coinData.get("usd"));
            result.put("change_24h_pct", coinData.get("usd_24h_change"));
            result.put("market_cap_usd", coinData.get("usd_market_cap"));

            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[MarketPrice] Query failed: {}", e.getMessage());
            try {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", "行情查询失败: " + e.getMessage());
                return mapper.writeValueAsString(err);
            } catch (Exception ex) {
                return "{\"error\": \"行情查询失败\"}";
            }
        }
    }
}
