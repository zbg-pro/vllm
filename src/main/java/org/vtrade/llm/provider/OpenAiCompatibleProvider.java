package org.vtrade.llm.provider;

import cn.hutool.core.util.IdUtil;
import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/**
 * OpenAI 兼容协议提供者
 * 支持: OpenAI 官方、DeepSeek、通义千问(兼容模式)、任何 OpenAI API 兼容的服务
 */
@Slf4j
public abstract class OpenAiCompatibleProvider implements AiProvider {

    @Autowired
    protected LlmProperties properties;

    @Autowired
    protected ObjectMapper objectMapper;

    protected HttpClient httpClient;
    protected final ObjectMapper internalMapper = new ObjectMapper();

    @PostConstruct
    public void init() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    // ========== 抽象方法: 子类实现 ==========

    /** 获取该提供商的 API Key */
    protected abstract String getApiKey();

    /** 获取 Base URL */
    protected abstract String getBaseUrl();

    /** 获取默认模型 ID */
    protected abstract String getDefaultModel();

    /**
     * 额外请求头钩子（子类按需覆盖，默认无额外头）
     * 例如 opencode /go 端点要求 chat 请求携带 x-opencode-session（每会话稳定 ID）
     */
    protected Map<String, String> providerHeaders(ChatRequest request) {
        return Collections.emptyMap();
    }

    // ========== 实现 ==========

    @Override
    public Mono<ChatResponse> chat(ChatRequest request) {
        List<ChatMessage> effectiveMessages = request.getEffectiveMessages();
        String model = request.getModel() != null ? request.getModel() : getDefaultModel();

        try {
            Map<String, Object> body = buildRequestBody(model, effectiveMessages, request, false);

            String jsonBody = internalMapper.writeValueAsString(body);
            cn.hutool.http.HttpRequest post = HttpUtil.createPost(getBaseUrl() + "/chat/completions")
                    .header("Authorization", "Bearer " + getApiKey())
                    .header("Content-Type", "application/json");
            providerHeaders(request).forEach(post::header);
            String response = post
                    .body(jsonBody)
                    .timeout(600000)
                    .execute()
                    .body();

            return parseChatResponse(response, getProviderCode(), model);

        } catch (Exception e) {
            log.error("[{}] Chat error: {}", getProviderCode(), e.getMessage(), e);
            return buildErrorResponse(getProviderCode(), model, "CHAT_ERROR", e.getMessage());
        }
    }

    @Override
    public Flux<ChatResponse> chatStream(ChatRequest request) {
        Sinks.Many<ChatResponse> sink = Sinks.many().multicast().onBackpressureBuffer(4096);
        String model = request.getModel() != null ? request.getModel() : getDefaultModel();
        List<ChatMessage> effectiveMessages = request.getEffectiveMessages();

        CompletableFuture.runAsync(() -> {
            try {
                Map<String, Object> body = buildRequestBody(model, effectiveMessages, request, true);
                String jsonBody = internalMapper.writeValueAsString(body);

                cn.hutool.http.HttpRequest post = HttpUtil.createPost(getBaseUrl() + "/chat/completions")
                        .header("Authorization", "Bearer " + getApiKey())
                        .header("Content-Type", "application/json");
                providerHeaders(request).forEach(post::header);
                cn.hutool.http.HttpResponse httpResponse = post
                        .body(jsonBody)
                        .timeout(300000)
                        .execute();

                String line;
                Scanner scanner = new Scanner(httpResponse.bodyStream(), StandardCharsets.UTF_8.name());
                StringBuilder fullContent = new StringBuilder();
                // 上游错误事件发射后，收尾事件不再伪造 stop（前端以 stop 判定成功会覆盖错误展示）
                boolean upstreamErrorEmitted = false;
                int promptTokens = 0;
                int completionTokens = 0;

                while (scanner.hasNextLine()) {
                    line = scanner.nextLine();
                    line = line.trim();

                    if (!line.startsWith("data:")) {
                        if (!line.isEmpty()) {
                            log.debug("[{}] Non-data SSE line: {}", getProviderCode(), line);
                            // 上游错误 JSON 常不带 data: 前缀直接出现在 SSE 体内（实测 opencode 如此），
                            // 翻译为友好中文错误事件发射，避免前端只见静默无响应
                            String friendly = translateUpstreamError(line);
                            if (friendly != null) {
                                safeEmit(sink, ChatResponse.builder()
                                        .model(model)
                                        .provider(getProviderCode())
                                        .error(new ChatResponse.ErrorInfo("UPSTREAM_ERROR", friendly, null))
                                        .created(System.currentTimeMillis())
                                        .build());
                                upstreamErrorEmitted = true;
                                break;
                            }
                        }
                        continue;
                    }
                    String data = line.substring(5).trim();

                    if ("[DONE]".equals(data)) break;
                    if (data.isEmpty()) continue;

                    try {
                        Map<String, Object> chunkMap = internalMapper.readValue(data,
                                new TypeReference<Map<String, Object>>() {});

                        String content = extractContentFromChunk(chunkMap);
                        String reasoning = extractReasoningFromChunk(chunkMap);
                        String finishReason = extractFinishReason(chunkMap);
                        Map<String, Object> usage = (Map<String, Object>) chunkMap.get("usage");

                        if (usage != null) {
                            promptTokens = ((Number) usage.getOrDefault("prompt_tokens", 0)).intValue();
                            completionTokens = ((Number) usage.getOrDefault("completion_tokens", 0)).intValue();
                        }

                        boolean hasReasoning = reasoning != null && !reasoning.isEmpty();
                        boolean hasContent = content != null && !content.isEmpty();

                        if (hasReasoning || hasContent) {
                            if (hasReasoning) fullContent.append(reasoning);
                            if (hasContent) fullContent.append(content);

                            ChatResponse chunkResp = ChatResponse.builder()
                                    .id((String) chunkMap.get("id"))
                                    .model(model)
                                    .provider(getProviderCode())
                                    .content(hasContent ? content : null)
                                    .reasoning(hasReasoning ? reasoning : null)
                                    .finishReason(finishReason)
                                    .created(System.currentTimeMillis())
                                    .chunks(Collections.singletonList(
                                            ChatResponse.SseChunk.builder()
                                                    .content(hasContent ? content : null)
                                                    .reasoning(hasReasoning ? reasoning : null)
                                                    .finishReason(finishReason)
                                                    .promptTokens(promptTokens)
                                                    .completionTokens(completionTokens)
                                                    .build()))
                                    .build();
                            safeEmit(sink, chunkResp);
                        } else {
                            log.debug("[{}] Chunk with no content/reasoning: delta={}, finishReason={}",
                                    getProviderCode(), chunkMap, finishReason);
                        }
                    } catch (Exception e) {
                        log.warn("[{}] Failed to parse SSE chunk: {} | data={}",
                                getProviderCode(), e.getMessage(),
                                data.length() > 200 ? data.substring(0, 200) + "..." : data);
                    }
                }
                scanner.close();

                // 发送结束信号（仅元数据，不再发送完整内容，避免前端重复拼接）；
                // 上游错误后 finishReason 标 error，保持"流必有收尾事件"契约但不伪造成功
                ChatResponse endResp = ChatResponse.builder()
                        .model(model)
                        .provider(getProviderCode())
                        .finishReason(upstreamErrorEmitted ? "error" : "stop")
                        .promptTokens(promptTokens)
                        .completionTokens(completionTokens)
                        .totalTokens(promptTokens + completionTokens)
                        .build();
                safeEmit(sink, endResp);

                sink.tryEmitComplete();
            } catch (Exception e) {
                log.error("[{}] Stream error: {}", getProviderCode(), e.getMessage(), e);
                sink.tryEmitError(e);
            }
        }, Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "openai-stream");
            t.setDaemon(true);
            return t;
        }));

        return sink.asFlux();
    }

    // ========== 内部方法 ==========

    /**
     * 安全发射：缓冲区满时短暂自旋重试，避免 chunk 静默丢弃。
     * 思考模型（qwen3 等）会在极短时间内迸发数百个 reasoning chunk，
     * 默认 buffer(256) 溢出后 tryEmitNext 直接返回 FAIL_OVERFLOW 丢弃数据，
     * 导致前端正文 / thinking 间歇性"截断"。
     */
    private void safeEmit(Sinks.Many<ChatResponse> sink, ChatResponse resp) {
        for (int i = 0; i < 200; i++) {
            Sinks.EmitResult result = sink.tryEmitNext(resp);
            if (result.isSuccess()) {
                return;
            }
            if (result == Sinks.EmitResult.FAIL_TERMINATED
                    || result == Sinks.EmitResult.FAIL_CANCELLED
                    || result == Sinks.EmitResult.FAIL_ZERO_SUBSCRIBER) {
                log.warn("[{}] Sink {} , dropping chunk", getProviderCode(), result);
                return;
            }
            // FAIL_OVERFLOW / FAIL_NON_SERIALIZED → 短暂退避后重试
            Thread.yield();
        }
        log.error("[{}] safeEmit exhausted retries, chunk dropped (this causes stream truncation)",
                getProviderCode());
    }

    protected Map<String, Object> buildRequestBody(String model, List<ChatMessage> messages,
                                                   ChatRequest request, boolean stream) {
        // =============== 统一思考模式控制 =================
        // 优先级：request.thinkingEnabled > 全局配置 thinking.disabled
        //   request=null → 走全局默认（RAG/Agent 不设此字段）
        //   request=true → 强制开启思考（普通聊天用户手动开）
        //   request=false → 强制关闭思考
        injectThinkingControl(model, messages, request);
        // ===============================================================

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", stream);
        body.put("temperature", request.getTemperature());

        if (request.getMaxTokens() != null) body.put("max_tokens", request.getMaxTokens());
        if (request.getTopP() != null && request.getTopP() < 1.0) body.put("top_p", request.getTopP());
        if (request.getStop() != null && !request.getStop().isEmpty()) body.put("stop", request.getStop());

        // Function Calling: 传递工具定义给 LLM
        if (request.getTools() != null && !request.getTools().isEmpty()) {
            body.put("tools", request.getTools());
        }

        // =============== 为 Ollama 注入 num_ctx =================
        if ("ollama".equals(request.getProvider())) {
            LlmProperties.ProviderConfig ollamaCfg = properties.getProviders().get("ollama");
            int numCtx = (ollamaCfg != null && ollamaCfg.getNumCtx() > 0) ? ollamaCfg.getNumCtx() : 32768;
            Map<String, Object> options = new HashMap<>();
            options.put("num_ctx", numCtx);
            body.put("options", options);
        }
// ================================================================

        return body;
    }

    /**
     * 统一思考模式控制
     * <p>
     * 判断逻辑：
     * 1. request.thinkingEnabled = true  → 不注入 /no_think（用户主动要求思考）
     * 2. request.thinkingEnabled = false → 强制注入 /no_think
     * 3. request.thinkingEnabled = null  → 走全局配置（thinking.disabled）
     * <p>
     * 模型匹配：只有 disabled-models 列表里的模型才会被注入 /no_think
     */
    private void injectThinkingControl(String model, List<ChatMessage> messages, ChatRequest request) {
        if (messages == null || messages.isEmpty()) return;

        // 判断最终是否需要禁用思考
        boolean shouldDisable;

        if (request != null && request.getThinkingEnabled() != null) {
            // 请求级别覆盖
            shouldDisable = !request.getThinkingEnabled();
        } else {
            // 走全局配置
            LlmProperties.ThinkingConfig tc = properties.getThinking();
            if (tc == null || !tc.isDisabled()) return;
            shouldDisable = true;
        }

        if (!shouldDisable) return;

        // 检查模型是否匹配禁用列表
        LlmProperties.ThinkingConfig tc = properties.getThinking();
        String disabledModels = (tc != null) ? tc.getDisabledModels() : "qwen3,qwen3.5";
        if (disabledModels == null || disabledModels.isBlank()) return;

        boolean match = false;
        for (String keyword : disabledModels.split(",")) {
            if (model != null && model.contains(keyword.trim())) {
                match = true;
                break;
            }
        }
        if (!match) return;

        // 找最后一条 user 消息，追加 /no_think
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if ("user".equals(msg.getRole())) {
                String content = msg.getTextContent();
                if (content != null && !content.contains("/no_think")) {
                    msg.setContent(content.trim() + " /no_think");
                    log.debug("[{}] Injected /no_think for {}", getProviderCode(), model);
                }
                break;
            }
        }
    }

    @SuppressWarnings("unchecked")
    protected Mono<ChatResponse> parseChatResponse(String responseBody, String provider, String model) throws JsonProcessingException {
        // 检查空响应 - 添加这部分代码
        if (responseBody == null || responseBody.trim().isEmpty()) {
            return buildErrorResponse(provider, model, "EMPTY_RESPONSE", "Remote server returned empty response");
        }

        Map<String, Object> responseMap = internalMapper.readValue(responseBody,
                new TypeReference<Map<String, Object>>() {});

        if (responseMap.containsKey("error")) {
            Map<String, Object> err = (Map<String, Object>) responseMap.get("error");
            return buildErrorResponse(provider, model,
                    (String) err.getOrDefault("code", "API_ERROR"),
                    friendlyUpstreamMessage(String.valueOf(err.getOrDefault("type", "")),
                            (String) err.getOrDefault("message", "Unknown error")));
        }

        List<Map<String, Object>> choices = (List<Map<String, Object>>) responseMap.get("choices");
        Map<String, Object> message = null;
        String finishReason = "stop";
        if (choices != null && !choices.isEmpty()) {
            Map<String, Object> choice = choices.get(0);
            message = (Map<String, Object>) choice.get("message");
            finishReason = (String) choice.getOrDefault("finish_reason", "stop");
        }

        String content = "";
        String reasoning = null;
        if (message != null) {
            if (message.get("content") != null) {
                content = message.get("content").toString();
            }
            // 捕获思考模型的 reasoning 字段（Ollama/OpenAI 兼容 API 中 qwen3 等模型返回）
            Object reasoningObj = message.get("reasoning");
            if (reasoningObj == null) reasoningObj = message.get("reasoning_content");
            if (reasoningObj != null && !reasoningObj.toString().isEmpty()) {
                reasoning = reasoningObj.toString();
            }
        }
        // 兜底：content 为空但 reasoning 有内容时，用 reasoning 作为输出
        if ((content == null || content.trim().isEmpty()) && reasoning != null) {
            content = reasoning;
        }

        // 解析 tool_calls（Function Calling）
        List<ToolCall> toolCalls = null;
        if (message != null && message.get("tool_calls") != null) {
            List<Map<String, Object>> rawToolCalls = (List<Map<String, Object>>) message.get("tool_calls");
            toolCalls = new ArrayList<>();
            for (Map<String, Object> tc : rawToolCalls) {
                Map<String, Object> fn = (Map<String, Object>) tc.get("function");
                toolCalls.add(ToolCall.builder()
                        .id((String) tc.get("id"))
                        .type((String) tc.getOrDefault("type", "function"))
                        .function(ToolCall.FunctionCall.builder()
                                .name((String) fn.get("name"))
                                .arguments((String) fn.get("arguments"))
                                .build())
                        .build());
            }
        }

        Map<String, Object> usage = (Map<String, Object>) responseMap.get("usage");
        int promptToks = 0, completionToks = 0, totalToks = 0;
        if (usage != null) {
            promptToks = ((Number) usage.getOrDefault("prompt_tokens", 0)).intValue();
            completionToks = ((Number) usage.getOrDefault("completion_tokens", 0)).intValue();
            totalToks = ((Number) usage.getOrDefault("total_tokens", 0)).intValue();
        }

        return Mono.just(ChatResponse.builder()
                .id(IdUtil.fastSimpleUUID())
                .model(model)
                .provider(provider)
                .content(content)
                .reasoning(reasoning)
                .message(ChatMessage.assistant(content))
                .toolCalls(toolCalls)
                .promptTokens(promptToks)
                .completionTokens(completionToks)
                .totalTokens(totalToks)
                .finishReason(finishReason)
                .created(System.currentTimeMillis())
                .build());
    }

    @SuppressWarnings("unchecked")
    protected String extractContentFromChunk(Map<String, Object> chunk) {
        List<Map<String, Object>> choices = (List<Map<String, Object>>) chunk.get("choices");
        if (choices == null || choices.isEmpty()) return null;
        Map<String, Object> delta = (Map<String, Object>) choices.get(0).get("delta");
        if (delta == null) return null;
        Object content = delta.get("content");
        return (content != null && !content.toString().isEmpty()) ? content.toString() : null;
    }

    @SuppressWarnings("unchecked")
    protected String extractReasoningFromChunk(Map<String, Object> chunk) {
        List<Map<String, Object>> choices = (List<Map<String, Object>>) chunk.get("choices");
        if (choices == null || choices.isEmpty()) return null;
        Map<String, Object> delta = (Map<String, Object>) choices.get(0).get("delta");
        if (delta == null) return null;
        Object reasoning = delta.get("reasoning");
        return (reasoning != null && !reasoning.toString().isEmpty()) ? reasoning.toString() : null;
    }

    @SuppressWarnings("unchecked")
    protected String extractFinishReason(Map<String, Object> chunk) {
        List<Map<String, Object>> choices = (List<Map<String, Object>>) chunk.get("choices");
        if (choices == null || choices.isEmpty()) return null;
        return (String) choices.get(0).getOrDefault("finish_reason", null);
    }

    protected Mono<ChatResponse> buildErrorResponse(String provider, String model, String code, String message) {
        return Mono.just(ChatResponse.builder()
                .model(model)
                .provider(provider)
                .error(new ChatResponse.ErrorInfo(code, message, null))
                .created(System.currentTimeMillis())
                .build());
    }

    /** 已知上游错误类型 → 友好中文提示（原始 message 摘要截断 120 字，不吞原文）；未知类型保留原文并加前缀 */
    protected String friendlyUpstreamMessage(String type, String rawMessage) {
        String msg = rawMessage == null ? "" : rawMessage;
        if (msg.length() > 120) {
            msg = msg.substring(0, 117) + "...";
        }
        return switch (type == null ? "" : type) {
            case "permission_error" -> "OpenCode Go 订阅不可用：" + msg;
            case "FreeUsageLimitError" -> "免费额度已用完，需订阅或等待重置";
            case "api_key_expired" -> "API key 已过期，请在 Console 重建";
            case "MissingSessionID" -> "内部错误：缺少会话标识（请上报）";
            default -> "上游错误：" + (msg.isBlank() ? "未知错误" : msg);
        };
    }

    /**
     * 尝试把一行 SSE 非 data 文本解析为上游错误 JSON 并翻译成友好消息。
     * 非错误 JSON（注释行/事件行等）返回 null，维持原有处理。
     */
    protected String translateUpstreamError(String line) {
        try {
            JsonNode root = internalMapper.readTree(line);
            JsonNode err = root.get("error");
            // 显式 null（如心跳/统计行 {"error":null}）不算错误
            if (err == null || err.isMissingNode() || err.isNull()) {
                return null;
            }
            if (err.isObject()) {
                return friendlyUpstreamMessage(err.path("type").asText(""), err.path("message").asText(""));
            }
            // error 为纯字符串的简写形态
            return friendlyUpstreamMessage("", err.asText());
        } catch (Exception e) {
            return null;
        }
    }
}
