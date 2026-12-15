package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.*;
import org.vtrade.llm.provider.AiProvider;
import org.vtrade.llm.util.TokenEstimator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * AI 网关核心服务
 * 负责: 模型路由、统一调用接口、会话记忆集成
 */
@Slf4j
@Service
public class AiGatewayService {

    @Autowired
    private LlmProperties properties;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private SessionMemoryService sessionService;

    @Autowired(required = false)
    private TokenMeterService tokenMeterService;

    /** 提供者注册表: code -> provider 实例 */
    private final Map<String, AiProvider> providerRegistry = new ConcurrentHashMap<>();

    /** 每个 provider 的并发信号量（按 provider 分桶限流，控制同时在飞 LLM 调用数） */
    private final Map<String, Semaphore> providerSemaphores = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        // 自动收集所有 AiProvider 实现
        Map<String, AiProvider> providers = applicationContext.getBeansOfType(AiProvider.class);
        providers.forEach((beanName, provider) -> {
            String code = provider.getProviderCode();
            providerRegistry.put(code, provider);
            log.info("[gateway] Registered provider: {} -> {}", code, beanName);
        });
        if (providerRegistry.isEmpty()) {
            log.warn("[gateway] No AI providers configured! Check vllm.providers.* settings in application.yml");
        }

        // 初始化并发信号量（按 provider 每个桶 maxConcurrentPerProvider 个许可）
        if (properties.getConcurrency().isEnabled()) {
            int permits = properties.getConcurrency().getMaxConcurrentPerProvider();
            for (String code : providerRegistry.keySet()) {
                providerSemaphores.put(code, new Semaphore(permits, true));
            }
            log.info("[gateway] 并发限流启用: 每 provider 最大 {} 并发，已注册 providers={}",
                    permits, providerSemaphores.keySet());
        } else {
            log.info("[gateway] 并发限流未启用");
        }
    }

    // ========== 并发限流 + 预算熔断 ==========

    /**
     * 在调用 provider 前：预算检查 + 信号量获取，包住整个 LLM 调用过程。
     * <ul>
     *   <li>预算硬熔断：调 tokenMeter.checkBudget，超出 hardStop 阈值直接返回 429 / 503</li>
     *   <li>并发限流：按 provider 信号量 acquire；超时或失败返回 503 OVERLOAD</li>
     *   <li>执行结束后 release</li>
     * </ul>
     */
    private <T> Mono<T> withConcurrencyAndBudget(String providerCode, String model,
                                                  Supplier<Mono<T>> callSupplier,
                                                  java.util.function.Function<String, ChatResponse> errorFactory) {
        // 1. 预算硬熔断预检
        Mono<Boolean> budgetCheck = (tokenMeterService != null)
                ? tokenMeterService.checkBudget(providerCode, model)
                : Mono.just(true);

        return budgetCheck.flatMap(allow -> {
            if (Boolean.FALSE.equals(allow)) {
                ChatResponse err = errorFactory.apply("TOKEN_BUDGET_EXCEEDED: "
                        + providerCode + ":" + model + " 已超出硬熔断阈值，请稍后或调整额度");
                log.warn("[gateway] ⛔ Budget hard-stop: {}:{}, rejected", providerCode, model);
                return Mono.just(err).map(x -> (T) x);
            }

            // 2. 并发信号量
            if (!properties.getConcurrency().isEnabled()) {
                return callSupplier.get();
            }
            Semaphore sem = providerSemaphores.get(providerCode);
            if (sem == null) {
                return callSupplier.get();
            }
            int timeoutSec = properties.getConcurrency().getAcquireTimeoutSeconds();

            Mono<Semaphore> acquire;
            if (timeoutSec <= 0) {
                // 立即尝试，拿不到立刻返回 503
                acquire = Mono.fromCallable(() -> {
                    boolean ok = sem.tryAcquire();
                    if (!ok) {
                        log.warn("[gateway] 🚦 并发限流触发: {} 已满（{}），拒绝", providerCode,
                                properties.getConcurrency().getMaxConcurrentPerProvider());
                    }
                    return ok ? sem : null;
                });
            } else {
                acquire = Mono.fromCallable(() -> {
                    boolean ok = sem.tryAcquire(timeoutSec, java.util.concurrent.TimeUnit.SECONDS);
                    if (!ok) {
                        log.warn("[gateway] 🚦 并发限流超时: {} 等待 {}s 未获取", providerCode, timeoutSec);
                    }
                    return ok ? sem : null;
                }).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
            }

            return acquire
                    .flatMap(permitHolder -> {
                        if (permitHolder == null) {
                            ChatResponse err = errorFactory.apply("CONCURRENCY_LIMIT_EXCEEDED: "
                                    + providerCode + " 并发已满，请稍后重试");
                            return Mono.just(err).map(x -> (T) x);
                        }
                        return callSupplier.get()
                                .doFinally(sig -> permitHolder.release());
                    });
        });
    }

    /**
     * 流式版本：包住整个 Flux，包括所有 chunk 的发送过程都占着一个许可。
     */
    private <T> Flux<T> withConcurrencyAndBudgetFlux(String providerCode, String model,
                                                     Supplier<Flux<T>> callSupplier,
                                                     java.util.function.Function<String, ChatResponse> errorFactory) {
        Mono<Boolean> budgetCheck = (tokenMeterService != null)
                ? tokenMeterService.checkBudget(providerCode, model)
                : Mono.just(true);

        return budgetCheck.flatMapMany(allow -> {
            if (Boolean.FALSE.equals(allow)) {
                log.warn("[gateway] ⛔ Budget hard-stop (stream): {}:{}, rejected", providerCode, model);
                ChatResponse err = errorFactory.apply("TOKEN_BUDGET_EXCEEDED: "
                        + providerCode + ":" + model + " 已超出硬熔断阈值，请稍后或调整额度");
                return Flux.just((T) err);
            }
            if (!properties.getConcurrency().isEnabled()) {
                return callSupplier.get();
            }
            Semaphore sem = providerSemaphores.get(providerCode);
            if (sem == null) {
                return callSupplier.get();
            }
            int timeoutSec = properties.getConcurrency().getAcquireTimeoutSeconds();

            Mono<Semaphore> acquire;
            if (timeoutSec <= 0) {
                acquire = Mono.fromCallable(() -> {
                    boolean ok = sem.tryAcquire();
                    if (!ok) {
                        log.warn("[gateway] 🚦 并发限流触发 (stream): {} 已满（{}），拒绝", providerCode,
                                properties.getConcurrency().getMaxConcurrentPerProvider());
                    }
                    return ok ? sem : null;
                });
            } else {
                acquire = Mono.fromCallable(() -> {
                    boolean ok = sem.tryAcquire(timeoutSec, java.util.concurrent.TimeUnit.SECONDS);
                    if (!ok) {
                        log.warn("[gateway] 🚦 并发限流超时 (stream): {} 等待 {}s 未获取", providerCode, timeoutSec);
                    }
                    return ok ? sem : null;
                }).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
            }

            return acquire.flatMapMany(permitHolder -> {
                if (permitHolder == null) {
                    ChatResponse err = errorFactory.apply("CONCURRENCY_LIMIT_EXCEEDED: "
                            + providerCode + " 并发已满，请稍后重试");
                    return Flux.just((T) err);
                }
                return callSupplier.get().doFinally(sig -> permitHolder.release());
            });
        });
    }

    // ========== 统一调用入口 ==========

    /**
     * 经并发信号量 + 预算硬熔断 gate 包装的单次 provider.chat 调用。
     * 注意：会话压缩等内部子请求应直接调 provider.chat，避免嵌套死锁。
     */
    private Mono<ChatResponse> doChatWithGate(String providerCode, String model, ChatRequest request,
                                              AiProvider provider) {
        return withConcurrencyAndBudget(providerCode, model,
                () -> provider.chat(request),
                msg -> buildErrorResponse(model, providerCode,
                        msg.startsWith("CONCURRENCY") ? "OVERLOAD" : "QUOTA_EXCEEDED", msg));
    }

    /**
     * 经并发信号量 + 预算硬熔断 gate 包装的单次 provider.chatStream 调用。
     */
    private Flux<ChatResponse> doChatStreamWithGate(String providerCode, String model, ChatRequest request,
                                                    AiProvider provider) {
        return withConcurrencyAndBudgetFlux(providerCode, model,
                () -> provider.chatStream(request),
                msg -> buildErrorResponse(model, providerCode,
                        msg.startsWith("CONCURRENCY") ? "OVERLOAD" : "QUOTA_EXCEEDED", msg));
    }

    /**
     * 统一聊天调用 (非流式)
     * 自动处理: 模型路由 + 会话记忆加载/保存
     */
    public Mono<ChatResponse> chat(ChatRequest request) {
        long startTime = System.currentTimeMillis();
        String providerCode = resolveProvider(request);

        // 1. 处理会话记忆
        if (properties.getSession().isEnabled() && request.getSessionId() != null) {
            return handleWithSession(request, providerCode, false)
                    .doOnSuccess(response -> logUsage(response, System.currentTimeMillis() - startTime, false))
                    .switchIfEmpty(Mono.defer(() -> {
                        log.warn("[gateway] Chat returned empty response for session={}", request.getSessionId());
                        return Mono.just(buildErrorResponse(request.getModel(), providerCode, "EMPTY_RESPONSE", "Provider returned empty response"));
                    }))
                    .onErrorResume(e -> {
                        log.error("[gateway] Chat error: {}", e.getMessage(), e);
                        return Mono.just(buildErrorResponse(request.getModel(), providerCode, "GATEWAY_ERROR", e.getMessage()));
                    });
        }

        // 2. 直接调用（经 gate）
        AiProvider provider = getProvider(providerCode);
        String model = resolveModelForProvider(request, providerCode);
        return doChatWithGate(providerCode, model, request, provider)
                .doOnSuccess(response -> logUsage(response, System.currentTimeMillis() - startTime, false))
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("[gateway] Chat returned empty response, provider={}", providerCode);
                    return Mono.just(buildErrorResponse(request.getModel(), providerCode, "EMPTY_RESPONSE", "Provider returned empty response"));
                }))
                .onErrorResume(e -> {
                    log.error("[gateway] Chat error: {}", e.getMessage(), e);
                    return Mono.just(buildErrorResponse(request.getModel(), providerCode, "GATEWAY_ERROR", e.getMessage()));
                });
    }

    /**
     * 统一流式聊天调用 (SSE)
     */
    public Flux<ChatResponse> chatStream(ChatRequest request) {
        long startTime = System.currentTimeMillis();
        String providerCode = resolveProvider(request);

        // 流式模式: 先保存用户消息到会话, 然后流式获取回复, 最后保存 assistant 回复
        if (properties.getSession().isEnabled() && request.getSessionId() != null) {
            return handleStreamWithSession(request, providerCode, startTime);
        }

        // 直接流式调用（经 gate）
        AiProvider provider = getProvider(providerCode);
        String model = resolveModelForProvider(request, providerCode);
        return doChatStreamWithGate(providerCode, model, request, provider)
                .doOnComplete(() -> log.info("[gateway] Stream completed in {}ms",
                        System.currentTimeMillis() - startTime))
                .onErrorResume(e -> {
                    log.error("[gateway] Stream error: {}", e.getMessage(), e);
                    return Flux.just(buildErrorResponse(
                            request.getModel(), providerCode, "GATEWAY_ERROR", e.getMessage()));
                });
    }

    // ========== 会话集成 ==========

    private Mono<ChatResponse> handleWithSession(ChatRequest request, String providerCode, boolean isStream) {
        String sessionId = request.getSessionId();
        return sessionService.getOrCreateSession(sessionId, request.getSystemPrompt())
                .flatMap(session -> {
                    // 将用户最新消息加入会话历史
                    if (!request.getMessages().isEmpty()) {
                        for (ChatMessage msg : request.getMessages()) {
                            if ("user".equals(msg.getRole())) {
                                session.addMessage(msg);
                            }
                        }
                    }

                    // 自动压缩 + token 截断
                    String model = resolveModelForProvider(request, providerCode);
                    return maybeCompressSession(session, providerCode, model)
                            .flatMap(compressed -> {
                                List<ChatMessage> context = truncateByTokens(compressed.getContext());

                                ChatRequest contextRequest = ChatRequest.builder()
                                        .provider(providerCode)
                                        .model(model)
                                        .messages(context)
                                        .temperature(request.getTemperature())
                                        .maxTokens(request.getMaxTokens())
                                        .thinkingEnabled(request.getThinkingEnabled())
                                        .stream(isStream)
                                        .build();

                                AiProvider provider = getProvider(providerCode);
                                return doChatWithGate(providerCode, model, contextRequest, provider)
                                        .flatMap(response -> {
                                            // 将助手回复加入会话历史
                                            if (response.getContent() != null) {
                                                session.addMessage(ChatMessage.assistant(response.getContent()));
                                                session.setRequestCount(session.getRequestCount() + 1);
                                                return sessionService.saveSession(session)
                                                        .thenReturn(response);
                                            }
                                            return Mono.just(response);
                                        })
                                        .map(response -> {
                                            response.setSessionId(sessionId);
                                            return response;
                                        });
                            });
                });
    }

    private Flux<ChatResponse> handleStreamWithSession(ChatRequest request,
                                                       String providerCode, long startTime) {
        String sessionId = request.getSessionId();

        return sessionService.getOrCreateSession(sessionId, request.getSystemPrompt())
                .flatMapMany(session -> {
                    // 用户消息加入历史
                    if (!request.getMessages().isEmpty()) {
                        for (ChatMessage msg : request.getMessages()) {
                            if ("user".equals(msg.getRole())) {
                                session.addMessage(msg);
                            }
                        }
                    }

                    // 自动压缩 + token 截断
                    String model = resolveModelForProvider(request, providerCode);
                    return maybeCompressSession(session, providerCode, model)
                            .flatMapMany(compressed -> {
                                List<ChatMessage> context = truncateByTokens(compressed.getContext());

                                ChatRequest contextRequest = ChatRequest.builder()
                                        .provider(providerCode)
                                        .model(model)
                                        .messages(context)
                                        .temperature(request.getTemperature())
                                        .maxTokens(request.getMaxTokens())
                                        .thinkingEnabled(request.getThinkingEnabled())
                                        .stream(true)
                                        .build();

                                AiProvider provider = getProvider(providerCode);

                                StringBuilder fullContent = new StringBuilder();

                                return doChatStreamWithGate(providerCode, model, contextRequest, provider)
                                        .doOnNext(resp -> {
                                            if (resp.getContent() != null) {
                                                fullContent.append(resp.getContent());
                                            }
                                        })
                                        .doOnComplete(() -> {
                                            if (fullContent.length() > 0) {
                                                session.addMessage(ChatMessage.assistant(fullContent.toString()));
                                                session.setRequestCount(session.getRequestCount() + 1);
                                                sessionService.saveSession(session).subscribe();
                                            }
                                            log.info("[gateway] Stream+Session completed in {}ms",
                                                    System.currentTimeMillis() - startTime);
                                        })
                                        .doOnError(e -> log.error("[gateway] Stream+Session error: {}", e.getMessage()))
                                        .map(resp -> { resp.setSessionId(sessionId); return resp; });
                            });
                });
    }

    // ========== 上下文管理 ==========

    /**
     * 自动压缩：当会话历史估算 token 超过阈值时，调 LLM 将早期对话摘要化。
     * <p>
     * 压缩策略：
     * 1. 保留最近 compressKeepRecent 条消息原文（近期上下文完整）
     * 2. 早期消息交给 LLM 压缩成一段摘要（~500 字）
     * 3. 用 [摘要 + 最近消息] 替换历史
     * <p>
     * 压缩失败时静默降级（继续使用完整历史 + token 截断兜底）。
     */
    private Mono<AiSession> maybeCompressSession(AiSession session, String providerCode, String model) {
        LlmProperties.SessionConfig cfg = properties.getSession();
        int threshold = cfg.getCompressThreshold();
        if (threshold <= 0) return Mono.just(session);

        List<ChatMessage> history = session.getHistory();
        int estimatedTokens = TokenEstimator.estimateMessages(history);

        // 未超阈值 或 消息太少不值得压缩
        if (estimatedTokens <= threshold || history.size() < cfg.getCompressKeepRecent() * 2 + 2) {
            return Mono.just(session);
        }

        int keepRecent = cfg.getCompressKeepRecent();
        int splitPoint = history.size() - keepRecent;
        List<ChatMessage> oldMessages = new ArrayList<>(history.subList(0, splitPoint));
        List<ChatMessage> recentMessages = new ArrayList<>(history.subList(splitPoint, history.size()));

        log.info("[gateway] Auto-compressing session: ~{} tokens > {} threshold, old={}, keep={}",
                estimatedTokens, threshold, oldMessages.size(), recentMessages.size());

        // 构建压缩请求
        StringBuilder dialogue = new StringBuilder();
        for (ChatMessage msg : oldMessages) {
            String role = msg.getRole();
            String content = msg.getTextContent();
            if (content != null && !content.trim().isEmpty()) {
                dialogue.append(role).append(": ").append(content, 0, Math.min(content.length(), 500)).append("\n\n");
            }
        }

        ChatRequest compressReq = ChatRequest.builder()
                .provider(providerCode)
                .model(model)
                .messages(Arrays.asList(
                        ChatMessage.system("你是对话摘要助手。请将以下对话历史压缩为一段简洁的摘要（500字以内），"
                                + "保留关键信息、用户意图和重要结论。用第三人称描述。"),
                        ChatMessage.user("请压缩以下对话历史：\n\n" + dialogue)
                ))
                .build();

        AiProvider provider = getProvider(providerCode);
        return provider.chat(compressReq)
                .map(summaryResp -> {
                    String summary = summaryResp.getContent();
                    if (summary == null || summary.trim().isEmpty()) {
                        log.warn("[gateway] Compress returned empty, skipping");
                        return session;
                    }

                    List<ChatMessage> newHistory = new ArrayList<>();
                    newHistory.add(ChatMessage.assistant("[对话摘要] " + summary.trim()));
                    newHistory.addAll(recentMessages);
                    session.setHistory(newHistory);

                    int newTokens = TokenEstimator.estimateMessages(newHistory);
                    log.info("[gateway] Session compressed: {} → {} messages, ~{} → ~{} tokens",
                            history.size(), newHistory.size(), estimatedTokens, newTokens);
                    return session;
                })
                .onErrorResume(e -> {
                    log.warn("[gateway] Auto-compress failed, continuing with full history: {}", e.getMessage());
                    return Mono.just(session);
                });
    }

    /**
     * 按 token 数截断上下文（硬上限兜底）
     * <p>
     * 保留第一条（system prompt），从最旧的历史消息开始删除，直到 token 数达标。
     */
    private List<ChatMessage> truncateByTokens(List<ChatMessage> messages) {
        int maxTokens = properties.getSession().getMaxContextTokens();
        if (maxTokens <= 0 || messages.isEmpty()) return messages;

        int estimated = TokenEstimator.estimateMessages(messages);
        if (estimated <= maxTokens) return messages;

        // 保留第一条（通常是 system prompt），从第二条开始截断
        List<ChatMessage> result = new ArrayList<>();
        int keepStart = 0;
        if (!messages.isEmpty() && "system".equals(messages.get(0).getRole())) {
            result.add(messages.get(0));
            keepStart = 1;
        }

        // 从最新的消息往前保留，直到达到 token 上限
        int budget = maxTokens - TokenEstimator.estimateMessages(result);
        List<ChatMessage> kept = new ArrayList<>();
        for (int i = messages.size() - 1; i >= keepStart; i--) {
            int msgTokens = TokenEstimator.estimate(messages.get(i).getTextContent()) + 4;
            if (budget - msgTokens < 0) break;
            budget -= msgTokens;
            kept.add(0, messages.get(i));
        }

        result.addAll(kept);
        log.info("[gateway] Context truncated by tokens: {} → {} messages (~{} → ~{} tokens)",
                messages.size(), result.size(), estimated,
                TokenEstimator.estimateMessages(result));
        return result;
    }

    // ========== 辅助方法 ==========

    private String resolveProvider(ChatRequest request) {
        if (request.getProvider() != null && !request.getProvider().isEmpty()) {
            return request.getProvider().toLowerCase();
        }
        return properties.getDefaultProvider();
    }

    private String resolveModelForProvider(ChatRequest request, String providerCode) {
        if (request.getModel() != null && !request.getModel().isEmpty()) {
            return request.getModel();
        }
        // 从 provider 配置中读取 default-model
        LlmProperties.ProviderConfig config = properties.getProviders().get(providerCode);
        if (config != null && config.getDefaultModel() != null && !config.getDefaultModel().isEmpty()) {
            return config.getDefaultModel();
        }
        // 兜底: 使用全局默认模型
        return properties.getDefaultModel();
    }

    private AiProvider getProvider(String providerCode) {
        AiProvider provider = providerRegistry.get(providerCode);
        if (provider == null) {
            throw new IllegalArgumentException("Unsupported AI provider: " + providerCode +
                    ". Available: " + String.join(", ", providerRegistry.keySet()));
        }
        return provider;
    }

    private void logUsage(ChatResponse response, long costMs, boolean isStream) {
        if (response == null) {
            log.warn("[gateway] {} call completed with null response | cost={}ms",
                    isStream ? "Stream" : "Chat", costMs);
            return;
        }
        log.info("[gateway] {} call | model={} | provider={} | tokens={}/{} | cost={}ms",
                isStream ? "Stream" : "Chat",
                response.getModel(), response.getProvider(),
                response.getPromptTokens(), response.getTotalTokens(),
                costMs);

        // Token 计量：记录到 Redis
        if (tokenMeterService != null && response.getProvider() != null && response.getModel() != null) {
            int prompt = response.getPromptTokens() != null ? response.getPromptTokens() : 0;
            int completion = response.getCompletionTokens() != null ? response.getCompletionTokens() : 0;
            tokenMeterService.record(response.getProvider(), response.getModel(), prompt, completion);
        }
    }

    private static ChatResponse buildErrorResponse(String model, String provider,
                                                    String code, String message) {
        return ChatResponse.builder()
                .model(model).provider(provider)
                .error(new ChatResponse.ErrorInfo(code, message, null))
                .created(System.currentTimeMillis())
                .build();
    }

    /**
     * 获取网关信息 (已注册的提供商和可用模型)
     */
    public Map<String, Object> getProviderInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("gateway", "VTrade LLM Gateway");
        info.put("version", "1.0.0");
        info.put("defaultProvider", properties.getDefaultProvider());
        info.put("defaultModel", properties.getDefaultModel());
        info.put("sessionEnabled", properties.getSession().isEnabled());

        Map<String, Object> providersInfo = new LinkedHashMap<>();
        for (Map.Entry<String, AiProvider> entry : providerRegistry.entrySet()) {
            String code = entry.getKey();
            AiProvider provider = entry.getValue();
            providersInfo.put(code, Collections.singletonMap("code", provider.getProviderCode()));
        }
        // 补充配置中定义的模型信息
        Map<String, LlmProperties.ProviderConfig> configuredProviders =
                properties.getProviders();
        Map<String, Object> modelsInfo = new LinkedHashMap<>();
        for (Map.Entry<String, LlmProperties.ProviderConfig> entry :
                configuredProviders.entrySet()) {
            String code = entry.getKey();
            LlmProperties.ProviderConfig config = entry.getValue();
            List<Map<String, Object>> models = new ArrayList<>();
            if (config.getModels() != null) {
                for (LlmProperties.ModelInfo mi : config.getModels()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", mi.getId());
                    m.put("name", mi.getName());
                    m.put("maxTokens", mi.getMaxTokens());
                    models.add(m);
                }
            }
            modelsInfo.put(code, models);
        }
        info.put("providers", providersInfo);
        info.put("models", modelsInfo);
        return info;
    }
}
