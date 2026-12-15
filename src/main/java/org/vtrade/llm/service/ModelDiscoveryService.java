package org.vtrade.llm.service;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;

import java.time.LocalDate;
import java.util.*;

/**
 * 模型发现服务
 * <p>
 * 动态查询各提供商可用模型列表：
 * <ul>
 *   <li>ollama — 代理 GET /api/tags（本地模型实时变化）</li>
 *   <li>openai/deepseek/qwen/opencode — 代理 GET /v1/models（OpenAI 兼容）</li>
 * </ul>
 * 所有动态查询失败时 fallback 到 application.yml 的静态配置。
 */
@Slf4j
@Service
public class ModelDiscoveryService {

    @Autowired
    private LlmProperties properties;

    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 结构化模型列表（含计费元数据，免费在前稳定排序）
     * 计费优先级：动态 API 自带（如 opencode cost 全 0）> yml 人工标注 > 默认 paid
     */
    public List<Map<String, Object>> listModelInfos(String provider) {
        if (provider == null || provider.isEmpty()) {
            return Collections.emptyList();
        }
        LlmProperties.ProviderConfig config = properties.getProviders().get(provider);
        if (config == null) {
            return Collections.emptyList();
        }

        List<Map<String, Object>> entries;
        // 1. 尝试动态查询
        try {
            entries = fetchDynamicModels(provider, config);
            if (entries.isEmpty()) {
                entries = getStaticEntries(config);
            }
        } catch (Exception e) {
            log.warn("[ModelDiscovery] Dynamic fetch failed for '{}': {}", provider, e.getMessage());
            entries = getStaticEntries(config);
        }
        return buildModelInfos(entries, config);
    }

    /**
     * 动态查询模型条目列表（元素含 id，可含动态 API 自带的 billing）
     */
    private List<Map<String, Object>> fetchDynamicModels(String provider, LlmProperties.ProviderConfig config) throws Exception {
        String baseUrl = config.getBaseUrl();
        if (baseUrl == null || baseUrl.isEmpty()) {
            return Collections.emptyList();
        }
        // 去掉末尾斜杠
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }

        // ollama 用原生 /api/tags（注意 base-url 已经带 /v1，需要去掉）
        if ("ollama".equals(provider)) {
            return fetchOllamaModels(baseUrl);
        }

        // OpenAI 兼容提供商：GET /v1/models（baseUrl 可能已含 /v1）
        return fetchOpenAiCompatibleModels(baseUrl, config.getApiKey());
    }

    /**
     * Ollama 原生 API: GET /api/tags
     * baseUrl 配置为 http://127.0.0.1:11434/v1，需去掉 /v1
     */
    private List<Map<String, Object>> fetchOllamaModels(String baseUrl) throws Exception {
        String tagsUrl = baseUrl;
        if (tagsUrl.endsWith("/v1")) {
            tagsUrl = tagsUrl.substring(0, tagsUrl.length() - 3);
        }
        tagsUrl += "/api/tags";

        String resp = HttpUtil.createGet(tagsUrl)
                .timeout(5000)
                .execute()
                .body();

        Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
        List<Map<String, Object>> models = (List<Map<String, Object>>) respMap.get("models");
        List<Map<String, Object>> result = new ArrayList<>();
        if (models != null) {
            for (Map<String, Object> m : models) {
                Object name = m.get("model");
                if (name == null) name = m.get("name");
                // ollama 的 name/model 字段就是模型 tag 本身（即 id），无需额外友好名
                if (name != null) result.add(entry(name.toString(), null, null));
            }
        }
        log.debug("[ModelDiscovery] Ollama returned {} models", result.size());
        return result;
    }

    /**
     * OpenAI 兼容: GET /v1/models
     * 若返回条目带 cost 计费结构（如 opencode），input/output 价格全 0 自动标 free
     */
    private List<Map<String, Object>> fetchOpenAiCompatibleModels(String baseUrl, String apiKey) throws Exception {
        String modelsUrl;
        if (baseUrl.endsWith("/v1")) {
            modelsUrl = baseUrl + "/models";
        } else {
            modelsUrl = baseUrl + "/v1/models";
        }

        HttpRequest request = HttpUtil.createGet(modelsUrl).timeout(5000);
        if (apiKey != null && !apiKey.isEmpty()) {
            request.header("Authorization", "Bearer " + apiKey);
        }
        String resp = request.execute().body();

        Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
        Object data = respMap.get("data");
        if (!(data instanceof List)) return Collections.emptyList();

        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : (List<?>) data) {
            if (item instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) item;
                Object id = m.get("id");
                if (id != null) {
                    Object name = m.get("name");
                    result.add(entry(id.toString(), apiCostBilling(m.get("cost")),
                            name != null ? name.toString() : null));
                }
            }
        }
        log.debug("[ModelDiscovery] {} returned {} models", modelsUrl, result.size());
        return result;
    }

    /**
     * 解析动态 API 的 cost 计费结构（opencode 格式：cost.text.input.price / output.price）
     * 输入与输出单价全为 0 → "free"；无 cost 结构或解析异常 → null（交由 yml 标注决定）
     */
    private String apiCostBilling(Object cost) {
        try {
            if (!(cost instanceof Map)) return null;
            Object text = ((Map<?, ?>) cost).get("text");
            if (!(text instanceof Map)) return null;
            Number input = costPrice(((Map<?, ?>) text).get("input"));
            Number output = costPrice(((Map<?, ?>) text).get("output"));
            if (input != null && output != null
                    && input.doubleValue() == 0 && output.doubleValue() == 0) {
                return "free";
            }
        } catch (Exception ignore) {
            // cost 结构不符合预期时按无计费数据处理
        }
        return null;
    }

    /** 取 cost.text.{input|output}.price 数值 */
    private Number costPrice(Object side) {
        if (!(side instanceof Map)) return null;
        Object price = ((Map<?, ?>) side).get("price");
        return (price instanceof Number) ? (Number) price : null;
    }

    /** 统一条目结构：id + 可空 billing（动态 API 自带）+ 可空 name（对外友好名，API 优先于 yml） */
    private Map<String, Object> entry(String id, String billing, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        if (billing != null) {
            m.put("billing", billing);
        }
        m.put("name", name);
        return m;
    }

    /**
     * 从 yml 静态配置提取模型条目列表（无动态 billing，计费交由 buildModelInfos 对齐 yml 标注；
     * ModelInfo.name 随条目透出，供前端显示友好名）
     */
    private List<Map<String, Object>> getStaticEntries(LlmProperties.ProviderConfig config) {
        // LinkedHashMap 保序去重，替代原 List.contains 线性查，顺带携带 name
        Map<String, String> idNames = new LinkedHashMap<>();
        if (config.getModels() != null) {
            for (LlmProperties.ModelInfo mi : config.getModels()) {
                if (mi.getId() != null && !idNames.containsKey(mi.getId())) {
                    idNames.put(mi.getId(), mi.getName());
                }
            }
        }
        if (config.getDefaultModel() != null && !config.getDefaultModel().isEmpty()
                && !idNames.containsKey(config.getDefaultModel())) {
            // 默认模型不在列表中时插到最前（保持原行为），无 yml name 可配
            Map<String, String> reordered = new LinkedHashMap<>();
            reordered.put(config.getDefaultModel(), null);
            reordered.putAll(idNames);
            idNames = reordered;
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, String> e : idNames.entrySet()) {
            result.add(entry(e.getKey(), null, e.getValue()));
        }
        return result;
    }

    /**
     * 组装结构化模型信息并稳定排序（免费且未过期在前，其余保持原顺序）
     * 计费优先级：条目自带 billing（动态 API cost 解析结果）> yml 标注 > 默认 paid
     */
    List<Map<String, Object>> buildModelInfos(List<Map<String, Object>> entries, LlmProperties.ProviderConfig config) {
        Map<String, LlmProperties.ModelInfo> metaById = new HashMap<>();
        if (config != null && config.getModels() != null) {
            for (LlmProperties.ModelInfo mi : config.getModels()) {
                if (mi.getId() != null) {
                    metaById.put(mi.getId(), mi);
                }
            }
        }
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> e : entries) {
            String id = String.valueOf(e.get("id"));
            LlmProperties.ModelInfo mi = metaById.get(id);
            // API 自带计费优先；API 未提供时用 yml 标注；都没有默认 paid
            String apiBilling = e.get("billing") != null ? e.get("billing").toString() : null;
            String billing = (apiBilling != null) ? apiBilling
                    : (mi != null && mi.getBilling() != null) ? mi.getBilling() : "paid";
            // 对外友好名同理：API name 优先，yml ModelInfo.name 回落，均无则 null（前端回落显示 id）
            String apiName = e.get("name") != null ? e.get("name").toString() : null;
            String name = (apiName != null) ? apiName : (mi != null) ? mi.getName() : null;
            LocalDate freeUntil = (mi != null) ? mi.getFreeUntil() : null;
            boolean freeActive = "free".equalsIgnoreCase(billing)
                    && (freeUntil == null || !freeUntil.isBefore(today));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            m.put("billing", freeActive ? "free" : "paid");
            m.put("freeUntil", freeUntil != null ? freeUntil.toString() : null);
            result.add(m);
        }
        // 稳定排序：免费段在前（List.sort 为稳定归并，段内顺序不变）
        result.sort(Comparator.comparing(m -> !"free".equals(m.get("billing"))));
        return result;
    }
}
