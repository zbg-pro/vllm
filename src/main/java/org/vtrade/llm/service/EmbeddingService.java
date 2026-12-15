package org.vtrade.llm.service;

import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.EmbeddingRequest;
import org.vtrade.llm.model.EmbeddingResponse;

import java.util.*;

/**
 * Embedding 向量化服务
 * <p>
 * 调用 OpenAI 兼容 /v1/embeddings 端点将文本转为向量。
 * 兼容 OpenAI、Qwen、DeepSeek 等支持 embedding 的提供商。
 * <p>
 * 注意：并非所有提供商都支持 embedding，不支持的需要提前拦截。
 */
@Slf4j
@Service
public class EmbeddingService {

    private static final Set<String> EMBEDDING_UNSUPPORTED = new HashSet<>(Arrays.asList(
            "opencode"
    ));

    @Autowired
    private LlmProperties properties;

    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 单条文本向量化
     */
    public EmbeddingResponse embed(String text, String provider, String model) {
        return embedBatch(Collections.singletonList(text), provider, model);
    }

    /**
     * 批量文本向量化
     * <p>
     * Qwen DashScope 等提供商限制单次批量 ≤10，超过则自动拆分多次请求合并。
     */
    public EmbeddingResponse embedBatch(List<String> texts, String provider, String model) {
        LlmProperties.RagConfig rag = properties.getRag();
        String p = (provider != null && !provider.isEmpty())
                ? provider.toLowerCase()
                : rag.getDefaultEmbeddingProvider();
        String m = (model != null && !model.isEmpty())
                ? model
                : rag.getDefaultEmbeddingModel();

        if (EMBEDDING_UNSUPPORTED.contains(p)) {
            return buildError("UNSUPPORTED_PROVIDER",
                    "提供商 '" + p + "' 不支持 Embedding API，请使用 qwen/openai/deepseek 等支持 embedding 的提供商");
        }

        LlmProperties.ProviderConfig config = properties.getProviders().get(p);
        if (config == null) {
            return buildError("UNKNOWN_PROVIDER", "不支持的 embedding 提供商: " + p);
        }

        // 单次嵌入的最大批量数
        // Qwen DashScope: 10 | Ollama 本地推理慢: 8 | 云端 OpenAI 兼容: 2048
        int maxBatchSize;
        switch (p) {
            case "qwen":   maxBatchSize = 10;   break;
            case "ollama":  maxBatchSize = 8;    break;
            default:        maxBatchSize = 2048;  break;
        }

        // 小批量直接发
        if (texts.size() <= maxBatchSize) {
            return doEmbed(texts, config, p, m);
        }

        // 大批量拆分多次请求
        log.info("[Embedding] Splitting {} texts into batches of {} for provider {}",
                texts.size(), maxBatchSize, p);
        List<float[]> allEmbeddings = new ArrayList<>();
        int totalTokens = 0;

        for (int i = 0; i < texts.size(); i += maxBatchSize) {
            int end = Math.min(i + maxBatchSize, texts.size());
            List<String> batch = texts.subList(i, end);
            int batchNum = i / maxBatchSize + 1;
            int totalBatches = (texts.size() + maxBatchSize - 1) / maxBatchSize;
            log.info("[Embedding] Batch {}/{} ({} texts), provider={}/{}", 
                    batchNum, totalBatches, batch.size(), p, m);
            EmbeddingResponse resp = doEmbed(batch, config, p, m);
            if (resp.getError() != null) {
                return resp; // 子批次失败直接返回错误
            }
            allEmbeddings.addAll(resp.getEmbeddings());
            totalTokens += resp.getTotalTokens();
        }

        return EmbeddingResponse.builder()
                .embeddings(allEmbeddings)
                .model(m)
                .totalTokens(totalTokens)
                .build();
    }

    /**
     * 执行单次 embedding API 调用
     */
    private EmbeddingResponse doEmbed(List<String> texts, LlmProperties.ProviderConfig config,
                                       String provider, String model) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            if (texts.size() == 1) {
                body.put("input", texts.get(0));
            } else {
                body.put("input", texts);
            }

            String jsonBody = mapper.writeValueAsString(body);
            String baseUrl = config.getBaseUrl();
            if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);

            log.debug("[Embedding] Calling {}/embeddings, model={}, inputs={}",
                    baseUrl, model, texts.size());

            String response = HttpUtil.createPost(baseUrl + "/embeddings")
                    .header("Authorization", "Bearer " + config.getApiKey())
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(60000)
                    .execute()
                    .body();

            if (response == null || response.trim().isEmpty()) {
                log.error("[Embedding] Empty response from {} (check API key or model '{}')", provider, model);
                return buildError("EMPTY_RESPONSE",
                        "Embedding API 返回空响应，请检查 " + provider + " 的 API Key 和模型 '" + model + "' 是否可用");
            }

            return parseResponse(response, model);

        } catch (Exception e) {
            log.error("[Embedding] Error calling {}: {}", provider, e.getMessage(), e);
            return buildError("EMBEDDING_ERROR", e.getMessage());
        }
    }

    /**
     * 解析 embedding API 响应
     */
    @SuppressWarnings("unchecked")
    private EmbeddingResponse parseResponse(String responseBody, String model) throws Exception {
        Map<String, Object> responseMap = mapper.readValue(responseBody,
                new TypeReference<Map<String, Object>>() {});

        if (responseMap.containsKey("error")) {
            Map<String, Object> err = (Map<String, Object>) responseMap.get("error");
            return buildError(
                    (String) err.getOrDefault("code", "API_ERROR"),
                    (String) err.getOrDefault("message", "Unknown error"));
        }

        List<float[]> embeddings = new ArrayList<>();
        List<Map<String, Object>> data = (List<Map<String, Object>>) responseMap.get("data");
        if (data != null) {
            for (Map<String, Object> item : data) {
                List<Double> rawEmbedding = (List<Double>) item.get("embedding");
                if (rawEmbedding != null) {
                    float[] vec = new float[rawEmbedding.size()];
                    for (int i = 0; i < rawEmbedding.size(); i++) {
                        vec[i] = rawEmbedding.get(i).floatValue();
                    }
                    embeddings.add(vec);
                }
            }
        }

        Map<String, Object> usage = (Map<String, Object>) responseMap.get("usage");
        int promptTokens = 0, totalTokens = 0;
        if (usage != null) {
            promptTokens = ((Number) usage.getOrDefault("prompt_tokens", 0)).intValue();
            totalTokens = ((Number) usage.getOrDefault("total_tokens", 0)).intValue();
        }

        return EmbeddingResponse.builder()
                .embeddings(embeddings)
                .model(model)
                .promptTokens(promptTokens)
                .totalTokens(totalTokens)
                .build();
    }

    private EmbeddingResponse buildError(String code, String message) {
        return EmbeddingResponse.builder()
                .error(new EmbeddingResponse.ErrorInfo(code, message))
                .build();
    }
}
