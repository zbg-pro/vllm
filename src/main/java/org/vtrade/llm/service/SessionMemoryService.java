package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.AiSession;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/**
 * 会话记忆管理服务
 * 负责会话的创建、存储、查询、清理
 *
 * 存储策略:
 * - 有 Redis: 使用 Redis 存储, 支持分布式部署
 * - 无 Redis: 使用本地 ConcurrentHashMap (单机模式)
 */
@Slf4j
@Service
public class SessionMemoryService {

    private static final String SESSION_KEY_PREFIX = "vllm:session:";

    @Autowired
    private LlmProperties properties;

    @Autowired(required = false)
    private ReactiveStringRedisTemplate redisTemplate;

    /** 本地缓存 (无 Redis 时使用) */
    private final java.util.concurrent.ConcurrentHashMap<String, AiSession> localCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 支持 Java 8 时间类型的 ObjectMapper */
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper =
            new com.fasterxml.jackson.databind.ObjectMapper()
                    .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    // ========== 公共方法 ==========

    /**
     * 创建或获取会话
     */
    public Mono<AiSession> getOrCreateSession(String sessionId, String systemPrompt) {
        if (!properties.getSession().isEnabled()) {
            return Mono.just(AiSession.builder()
                    .sessionId(sessionId).systemPrompt(systemPrompt)
                    .maxHistory(properties.getSession().getMaxHistory()).build());
        }

        if (redisTemplate != null) {
            return getSessionFromRedis(sessionId, systemPrompt)
                    .onErrorResume(e -> {
                        log.warn("[session] Redis unavailable, falling back to local cache: {}", e.getMessage());
                        return getOrCreateFromLocalCache(sessionId, systemPrompt);
                    });
        } else {
            return getOrCreateFromLocalCache(sessionId, systemPrompt);
        }
    }

    private Mono<AiSession> getOrCreateFromLocalCache(String sessionId, String systemPrompt) {
        return Mono.justOrEmpty(localCache.get(sessionId))
                .switchIfEmpty(Mono.fromCallable(() -> {
                    AiSession session = AiSession.builder()
                            .sessionId(sessionId != null ? sessionId : generateSessionId())
                            .systemPrompt(systemPrompt)
                            .maxHistory(properties.getSession().getMaxHistory())
                            .build();
                    localCache.put(session.getSessionId(), session);
                    log.debug("[session] Created local session: {}", session.getSessionId());
                    return session;
                }));
    }

    /**
     * 保存/更新会话
     */
    public Mono<Void> saveSession(AiSession session) {
        if (!properties.getSession().isEnabled()) {
            localCache.put(session.getSessionId(), session);
            return Mono.empty();
        }

        // 始终写入本地缓存（保证降级后数据不丢失）
        localCache.put(session.getSessionId(), session);

        if (redisTemplate != null) {
            try {
                com.fasterxml.jackson.databind.ObjectMapper mapper = objectMapper;
                String json = mapper.writeValueAsString(session);
                int ttl = properties.getSession().getTtlMinutes();

                return redisTemplate.opsForValue()
                        .set(SESSION_KEY_PREFIX + session.getSessionId(), json,
                                Duration.ofMinutes(ttl))
                        .doOnSuccess(v -> log.debug("[session] Saved to Redis: {}", session.getSessionId()))
                        .onErrorResume(e -> {
                            log.warn("[session] Redis save failed, data in local cache: {}", e.getMessage());
                            return Mono.empty();
                        })
                        .then();
            } catch (Exception e) {
                log.error("[session] Failed to serialize session: {}", e.getMessage());
                return Mono.empty();
            }
        }
        return Mono.empty();
    }

    /**
     * 获取会话历史消息
     */
    public Mono<AiSession> getSession(String sessionId) {
        if (sessionId == null || !properties.getSession().isEnabled()) {
            return Mono.empty();
        }

        if (redisTemplate != null) {
            return getSessionFromRedis(sessionId, null)
                    .onErrorResume(e -> {
                        log.warn("[session] Redis unavailable for getSession, falling back to local: {}", e.getMessage());
                        return Mono.justOrEmpty(localCache.get(sessionId));
                    });
        }
        return Mono.justOrEmpty(localCache.get(sessionId));
    }

    /**
     * 删除会话
     */
    public Mono<Boolean> deleteSession(String sessionId) {
        localCache.remove(sessionId);

        if (redisTemplate != null) {
            return redisTemplate.delete(SESSION_KEY_PREFIX + sessionId)
                    .map(count -> count > 0)
                    .onErrorResume(e -> {
                        log.warn("[session] Redis delete failed: {}", e.getMessage());
                        return Mono.just(true);
                    });
        }
        return Mono.just(true);
    }

    // ========== 内部方法 ==========

    private Mono<AiSession> getSessionFromRedis(String sessionId, String defaultSystemPrompt) {
        return redisTemplate.opsForValue().get(SESSION_KEY_PREFIX + sessionId)
                .flatMap(json -> {
                    try {
                        AiSession session = objectMapper.readValue(json, AiSession.class);
                        return Mono.just(session);
                    } catch (Exception e) {
                        log.warn("[session] Failed to deserialize session: {}", e.getMessage());
                        return Mono.empty();
                    }
                })
                .switchIfEmpty(Mono.fromCallable(() -> {
                    // 始终创建新 session，即使 systemPrompt 为 null
                    AiSession session = AiSession.builder()
                            .sessionId(sessionId)
                            .systemPrompt(defaultSystemPrompt != null ? defaultSystemPrompt : "")
                            .maxHistory(properties.getSession().getMaxHistory())
                            .build();
                    log.debug("[session] Created new session in Redis path: {}", session.getSessionId());
                    return session;
                }));
    }

    private String generateSessionId() {
        return "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
