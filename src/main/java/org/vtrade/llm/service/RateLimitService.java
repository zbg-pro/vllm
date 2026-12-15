package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 限流服务 — 基于 Redis 滑动窗口（ZSET）+ Lua 脚本原子操作
 *
 * 原理（Lua 脚本 1 次 Redis 往返完成全部操作）：
 *   1. ZREMRANGEBYSCORE 清除窗口外旧数据
 *   2. ZCARD 统计当前窗口内请求数
 *   3. 未超限 → ZADD + PEXPIRE，返回 1
 *      超限 → 返回 0
 *
 * 滑动窗口 vs 固定窗口：
 *   固定窗口在窗口边界可能突发 2 倍流量（59 秒和 01 秒各打满）
 *   滑动窗口以当前时刻为基准往前推 N 秒，无边界问题
 */
@Slf4j
@Service
public class RateLimitService {

    private static final String KEY_PREFIX = "vllm:ratelimit:";

    /**
     * 滑动窗口限流 Lua 脚本（原子操作）
     *
     * KEYS[1] = 限流 key（vllm:ratelimit:{ip}）
     * ARGV[1] = 最大请求数
     * ARGV[2] = 窗口大小（毫秒）
     * ARGV[3] = 当前时间戳（毫秒）
     * ARGV[4] = 唯一请求标识（ZADD member，防止同毫秒请求被去重）
     *
     * 返回: 1=允许, 0=拒绝
     */
    private static final String SLIDE_WINDOW_SCRIPT =
            "local key = KEYS[1] " +
            "local limit = tonumber(ARGV[1]) " +
            "local windowMs = tonumber(ARGV[2]) " +
            "local now = tonumber(ARGV[3]) " +
            "local memberId = ARGV[4] " +
            // 清除窗口外的旧记录
            "redis.call('ZREMRANGEBYSCORE', key, 0, now - windowMs) " +
            // 统计当前窗口内请求数
            "local count = redis.call('ZCARD', key) " +
            // 判断是否超限
            "if count < limit then " +
            // 未超限：添加当前请求 + 设置过期
            "    redis.call('ZADD', key, now, memberId) " +
            "    redis.call('PEXPIRE', key, windowMs + 10000) " +
            "    return 1 " +
            "else " +
            // 超限：拒绝
            "    return 0 " +
            "end";

    private static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT;

    static {
        RATE_LIMIT_SCRIPT = new DefaultRedisScript<>(SLIDE_WINDOW_SCRIPT, Long.class);
    }

    @Autowired
    private LlmProperties properties;

    @Autowired(required = false)
    private ReactiveStringRedisTemplate redisTemplate;

    private final Set<String> ignorePaths;

    public RateLimitService(LlmProperties properties) {
        String ignore = properties.getRateLimit().getIgnorePaths();
        this.ignorePaths = ignore == null ? new HashSet<>() :
                new HashSet<>(Arrays.asList(ignore.split("\\s*,\\s*")));
        log.info("[RateLimit] 已启用，窗口={}s，阈值={}次/窗口，白名单={}",
                properties.getRateLimit().getWindowSeconds(),
                properties.getRateLimit().getMaxRequests(),
                ignorePaths);
    }

    /**
     * 检查是否允许请求（Lua 脚本原子操作，1 次 Redis 往返）
     *
     * @param clientIp 客户端 IP
     * @return true=允许，false=限流拒绝
     */
    public Mono<Boolean> allowRequest(String clientIp) {
        if (!properties.getRateLimit().isEnabled()) {
            return Mono.just(true);
        }

        if (redisTemplate == null) {
            return Mono.just(true);
        }

        String key = KEY_PREFIX + clientIp;
        long now = System.currentTimeMillis();
        long windowMs = properties.getRateLimit().getWindowSeconds() * 1000L;

        // 1 次 Lua 脚本完成：清除旧记录 → 统计 → 判断 → 添加 → 过期
        return redisTemplate.execute(
                        RATE_LIMIT_SCRIPT,
                        Collections.singletonList(key),
                        Arrays.asList(
                                String.valueOf(properties.getRateLimit().getMaxRequests()),
                                String.valueOf(windowMs),
                                String.valueOf(now),
                                UUID.randomUUID().toString()))
                .next()
                .map(result -> {
                    boolean allowed = result != null && result == 1L;
                    if (!allowed) {
                        log.warn("[RateLimit] 限流触发: ip={}, 阈值={}次/{}s",
                                clientIp,
                                properties.getRateLimit().getMaxRequests(),
                                properties.getRateLimit().getWindowSeconds());
                    }
                    return allowed;
                })
                .onErrorResume(e -> {
                    log.warn("[RateLimit] Redis 异常，降级放行: {}", e.getMessage());
                    return Mono.just(true);
                });
    }

    /**
     * 判断路径是否在白名单中（跳过限流）
     */
    public boolean isIgnored(String path) {
        if (path == null) return false;
        if (ignorePaths.contains(path)) return true;
        for (String ignore : ignorePaths) {
            if (path.startsWith(ignore)) return true;
        }
        return false;
    }

    /**
     * 判断路径是否需要限流（匹配前缀）
     */
    public boolean shouldLimit(String path) {
        if (path == null) return false;
        String prefix = properties.getRateLimit().getPathPrefix();
        return path.startsWith(prefix) && !isIgnored(path);
    }
}
