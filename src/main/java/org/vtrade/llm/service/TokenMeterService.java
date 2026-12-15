package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Token 计量服务
 *
 * 每次 LLM 调用后记录 token 消耗到 Redis，支持：
 * - 按 provider + model 累加总量
 * - 按天聚合（7 天过期）
 * - 查询用量 / 余额
 * - 前端可调整总额度
 *
 * Redis 结构：
 *   HASH vllm:tokens:{provider}:{model}   → prompt/completion/total/calls/quota
 *   HASH vllm:tokens:daily:{date}:{p}:{m} → total/calls  (TTL 7 天)
 */
@Slf4j
@Service
public class TokenMeterService {

    private static final String KEY_PREFIX = "vllm:tokens:";
    private static final String DAILY_KEY_PREFIX = "vllm:tokens:daily:";
    private static final String QUOTA_FIELD = "quota";

    @Autowired
    private LlmProperties properties;

    @Autowired(required = false)
    private ReactiveStringRedisTemplate redisTemplate;

    private final Set<String> trackedProviders;

    public TokenMeterService(LlmProperties properties) {
        this.properties = properties;
        String tracked = properties.getTokenMeter().getTrackedProviders();
        this.trackedProviders = tracked == null ? Collections.emptySet() :
                new HashSet<>(Arrays.asList(tracked.split("\\s*,\\s*")));
        log.info("[TokenMeter] 已启用，追踪 providers: {}，默认额度: {}，到期日: {}",
                trackedProviders, properties.getTokenMeter().getDefaultQuota(),
                properties.getTokenMeter().getResetDate());
    }

    /**
     * 记录一次 LLM 调用的 token 消耗（fire-and-forget，不阻塞主流程）
     */
    public void record(String provider, String model, int promptTokens, int completionTokens) {
        if (!properties.getTokenMeter().isEnabled()) return;
        if (provider == null || model == null) return;
        if (!trackedProviders.contains(provider.toLowerCase())) return;
        if (promptTokens <= 0 && completionTokens <= 0) return;

        int total = promptTokens + completionTokens;
        String hashKey = KEY_PREFIX + provider + ":" + model;

        if (redisTemplate == null) {
            return;
        }

        // 异步写入 Redis，不阻塞调用方（HINCRBY 会自动创建 hash key）
        redisTemplate.opsForHash().increment(hashKey, "prompt", promptTokens)
                .then(redisTemplate.opsForHash().increment(hashKey, "completion", completionTokens))
                .then(redisTemplate.opsForHash().increment(hashKey, "total", total))
                .then(redisTemplate.opsForHash().increment(hashKey, "calls", 1))
                .then(initQuotaIfAbsent(hashKey, provider, model))
                .then(recordDaily(provider, model, total))
                .subscribe(
                        v -> {},
                        e -> {
                            log.warn("[TokenMeter] Redis 记录失败，跳过: {}", e.getMessage());
                        }
                );

        // 检查预警（异步查当前总量）
        checkAlert(provider, model, total);
    }

    /**
     * 首次使用时初始化额度（如果 quota 字段不存在则设为默认值）
     */
    private Mono<Void> initQuotaIfAbsent(String hashKey, String provider, String model) {
        return redisTemplate.opsForHash().hasKey(hashKey, QUOTA_FIELD)
                .flatMap(has -> {
                    if (Boolean.FALSE.equals(has)) {
                        long quota = properties.getTokenMeter().getDefaultQuota();
                        log.info("[TokenMeter] 初始化额度: {}:{} = {}", provider, model, quota);
                        return redisTemplate.opsForHash().put(hashKey, QUOTA_FIELD, String.valueOf(quota));
                    }
                    return Mono.empty();
                })
                .then();
    }

    /**
     * 记录每日聚合数据（7 天自动过期）
     */
    private Mono<Void> recordDaily(String provider, String model, int total) {
        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String dailyKey = DAILY_KEY_PREFIX + today + ":" + provider + ":" + model;
        return redisTemplate.opsForHash().increment(dailyKey, "total", total)
                .then(redisTemplate.opsForHash().increment(dailyKey, "calls", 1))
                .then(redisTemplate.expire(dailyKey, java.time.Duration.ofDays(7)))
                .then();
    }

    /**
     * 预警检查（累计超过阈值时 warn）
     */
    private void checkAlert(String provider, String model, int increment) {
        String hashKey = KEY_PREFIX + provider + ":" + model;
        redisTemplate.opsForHash().get(hashKey, "total")
                .zipWith(redisTemplate.opsForHash().get(hashKey, QUOTA_FIELD))
                .subscribe(tuple -> {
                    long used = parseLong(tuple.getT1());
                    long quota = parseLong(tuple.getT2());
                    if (quota > 0) {
                        double percent = used * 100.0 / quota;
                        if (percent >= properties.getTokenMeter().getAlertThreshold()) {
                            log.warn("[TokenMeter] ⚠️ {}:{} 已用 {} / {} ({}%)",
                                    provider, model, used, quota, String.format("%.1f", percent));
                        }
                    }
                }, e -> {});
    }

    // ========== 预算硬熔断 ==========

    /**
     * 检查指定 provider+model 的预算是否还可用（hardStop 阈值未触发）。
     * <p>
     * 用于在 chat 入口预检：若已用百分比 >= hardStopThreshold，返回 false，调用方应拒请求。
     * <ul>
     *   <li>未启用计量 / 未配置阈值 / 不在 trackedProviders / Redis 不可用 → 放行（true）</li>
     *   <li>未初始化用量 → 放行</li>
     *   <li>到达阈值 → 拦截（false）</li>
     * </ul>
     *
     * @param provider provider code（小写）
     * @param model    model id
     * @return true=放行，false=已超预算应熔断
     */
    public Mono<Boolean> checkBudget(String provider, String model) {
        if (!properties.getTokenMeter().isEnabled()) return Mono.just(true);
        int threshold = properties.getTokenMeter().getHardStopThreshold();
        if (threshold <= 0) return Mono.just(true);
        if (provider == null || model == null) return Mono.just(true);
        if (!trackedProviders.contains(provider.toLowerCase())) return Mono.just(true);
        if (redisTemplate == null) return Mono.just(true);

        String hashKey = KEY_PREFIX + provider + ":" + model;
        return redisTemplate.opsForHash().get(hashKey, "total")
                .zipWith(redisTemplate.opsForHash().get(hashKey, QUOTA_FIELD)
                        .defaultIfEmpty(String.valueOf(properties.getTokenMeter().getDefaultQuota())))
                .map(t -> {
                    long used = parseLong(t.getT1());
                    long quota = parseLong(t.getT2());
                    if (quota <= 0) return true;
                    double percent = used * 100.0 / quota;
                    if (percent >= threshold) {
                        log.warn("[TokenMeter] ⛔ Hard-stop triggered: {}:{} used {} / {} ({}%) >= threshold {}%",
                                provider, model, used, quota, String.format("%.1f", percent), threshold);
                        return false;
                    }
                    return true;
                })
                .onErrorResume(e -> {
                    log.warn("[TokenMeter] checkBudget error, allow: {}", e.getMessage());
                    return Mono.just(true);
                })
                .defaultIfEmpty(true);
    }

    /**
     * 同步版的预算检查（阻塞，用于非响应式入口或快速预检场景）。
     * 不建议在 Netty 事件循环线程上调用。
     */
    public boolean checkBudgetBlocking(String provider, String model) {
        if (!properties.getTokenMeter().isEnabled()) return true;
        int threshold = properties.getTokenMeter().getHardStopThreshold();
        if (threshold <= 0 || provider == null || model == null) return true;
        if (!trackedProviders.contains(provider.toLowerCase())) return true;
        if (redisTemplate == null) return true;

        try {
            String hashKey = KEY_PREFIX + provider + ":" + model;
            Object usedObj = redisTemplate.opsForHash().get(hashKey, "total").block();
            Object quotaObj = redisTemplate.opsForHash().get(hashKey, QUOTA_FIELD).block();
            long used = parseLong(usedObj);
            long quota = quotaObj == null
                    ? properties.getTokenMeter().getDefaultQuota()
                    : parseLong(quotaObj);
            if (quota <= 0) return true;
            double percent = used * 100.0 / quota;
            if (percent >= threshold) {
                log.warn("[TokenMeter] ⛔ Hard-stop (blocking): {}:{} used {} / {} ({}%) >= threshold {}%",
                        provider, model, used, quota, String.format("%.1f", percent), threshold);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("[TokenMeter] checkBudgetBlocking error, allow: {}", e.getMessage());
            return true;
        }
    }

    // ========== 查询接口 ==========

    /**
     * 获取所有追踪 provider 的用量汇总
     */
    public Mono<Map<String, Object>> getUsage() {
        if (!properties.getTokenMeter().isEnabled()) {
            return Mono.just(Map.of("enabled", false));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", true);
        result.put("resetDate", properties.getTokenMeter().getResetDate());

        if (redisTemplate == null) {
            result.put("redisAvailable", false);
            return Mono.just(result);
        }

        List<Mono<Map<String, Object>>> providerMonos = new ArrayList<>();
        for (String provider : trackedProviders) {
            providerMonos.add(getProviderUsage(provider));
        }

        return Mono.zip(providerMonos, results -> {
            Map<String, Object> providers = new LinkedHashMap<>();
            for (int i = 0; i < trackedProviders.size(); i++) {
                String p = trackedProviders.toArray(new String[0])[i];
                providers.put(p, results[i]);
            }
            result.put("providers", providers);
            return result;
        }).defaultIfEmpty(result);
    }

    /**
     * 获取单个 provider 下所有 model 的用量
     */
    private Mono<Map<String, Object>> getProviderUsage(String provider) {
        String pattern = KEY_PREFIX + provider + ":*";
        return redisTemplate.keys(pattern)
                .collectList()
                .flatMap(keys -> {
                    if (keys.isEmpty()) {
                        return Mono.just(Map.of("models", Collections.emptyMap()));
                    }
                    List<Mono<Map<String, Object>>> modelMonos = new ArrayList<>();
                    for (String key : keys) {
                        modelMonos.add(getModelUsage(provider, key));
                    }
                    return Mono.zip(modelMonos, results -> {
                        Map<String, Object> models = new LinkedHashMap<>();
                        for (Object r : results) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> m = (Map<String, Object>) r;
                            models.put((String) m.get("model"), m);
                        }
                        Map<String, Object> providerResult = new LinkedHashMap<>();
                        providerResult.put("models", models);
                        return providerResult;
                    }).defaultIfEmpty(Map.of("models", Collections.emptyMap()));
                });
    }

    /**
     * 获取单个 model 的用量详情
     */
    private Mono<Map<String, Object>> getModelUsage(String provider, String hashKey) {
        String model = hashKey.substring((KEY_PREFIX + provider + ":").length());
        return redisTemplate.opsForHash().entries(hashKey)
                .collectMap(e -> e.getKey().toString(), e -> e.getValue())
                .map(entries -> {
                    long prompt = parseLong(entries.get("prompt"));
                    long completion = parseLong(entries.get("completion"));
                    long total = parseLong(entries.get("total"));
                    long calls = parseLong(entries.get("calls"));
                    long quota = parseLong(entries.get(QUOTA_FIELD));
                    if (quota == 0) quota = properties.getTokenMeter().getDefaultQuota();

                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("model", model);
                    m.put("provider", provider);
                    m.put("prompt", prompt);
                    m.put("completion", completion);
                    m.put("used", total);
                    m.put("quota", quota);
                    m.put("remaining", Math.max(0, quota - total));
                    m.put("percent", quota > 0 ? Math.round(total * 10000.0 / quota) / 100.0 : 0);
                    m.put("calls", calls);
                    return m;
                });
    }

    /**
     * 更新某个 provider + model 的总额度（前端可调）
     */
    public Mono<Map<String, Object>> updateQuota(String provider, String model, long quota) {
        String hashKey = KEY_PREFIX + provider + ":" + model;
        return redisTemplate.opsForHash().put(hashKey, QUOTA_FIELD, String.valueOf(quota))
                .thenReturn(Map.of("provider", provider, "model", model,
                        "quota", quota, "updated", true));
    }

    /**
     * 重置某个 model 的用量（清零已使用，保留额度）
     */
    public Mono<Map<String, Object>> resetUsage(String provider, String model) {
        String hashKey = KEY_PREFIX + provider + ":" + model;
        return redisTemplate.opsForHash().get(hashKey, QUOTA_FIELD)
                .defaultIfEmpty(String.valueOf(properties.getTokenMeter().getDefaultQuota()))
                .flatMap(quotaObj -> {
                    long quota = parseLong(quotaObj);
                    return redisTemplate.delete(hashKey)
                            .then(redisTemplate.opsForHash().put(hashKey, QUOTA_FIELD, String.valueOf(quota)))
                            .thenReturn(Map.of(
                                    "provider", provider,
                                    "model", model,
                                    "quota", quota,
                                    "reset", true
                            ));
                });
    }

    /**
     * 获取最近 N 天的每日 token 消耗趋势
     */
    public Mono<Map<String, Object>> getDailyUsage(int days) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", days);

        if (redisTemplate == null) {
            result.put("daily", Collections.emptyMap());
            return Mono.just(result);
        }

        List<String> dates = new ArrayList<>();
        LocalDate today = LocalDate.now();
        for (int i = days - 1; i >= 0; i--) {
            dates.add(today.minusDays(i).format(DateTimeFormatter.ofPattern("yyyyMMdd")));
        }

        List<Mono<Map<String, Object>>> dateMonos = new ArrayList<>();
        for (String date : dates) {
            dateMonos.add(getDailyForDate(date));
        }

        return Mono.zip(dateMonos, results -> {
            Map<String, Object> daily = new LinkedHashMap<>();
            for (int i = 0; i < dates.size(); i++) {
                String displayDate = dates.get(i).substring(0, 4) + "-" +
                        dates.get(i).substring(4, 6) + "-" +
                        dates.get(i).substring(6, 8);
                @SuppressWarnings("unchecked")
                Map<String, Object> v = (Map<String, Object>) results[i];
                daily.put(displayDate, v);
            }
            result.put("daily", daily);
            return result;
        }).defaultIfEmpty(result);
    }

    private Mono<Map<String, Object>> getDailyForDate(String date) {
        String pattern = DAILY_KEY_PREFIX + date + ":*";
        return redisTemplate.keys(pattern)
                .collectList()
                .flatMap(keys -> {
                    if (keys.isEmpty()) return Mono.just(Map.of("total", 0, "calls", 0));
                    List<Mono<long[]>> monos = new ArrayList<>();
                    for (String key : keys) {
                        monos.add(redisTemplate.opsForHash().entries(key)
                                .collectMap(e -> e.getKey().toString(), e -> e.getValue())
                                .map(entries -> new long[]{
                                        parseLong(entries.get("total")),
                                        parseLong(entries.get("calls"))
                                }));
                    }
                    return Mono.zip(monos, arr -> {
                        long total = 0, calls = 0;
                        for (Object o : arr) {
                            long[] vals = (long[]) o;
                            total += vals[0];
                            calls += vals[1];
                        }
                        return Map.<String, Object>of("total", total, "calls", calls);
                    });
                });
    }

    private long parseLong(Object val) {
        if (val == null) return 0;
        try {
            return Long.parseLong(val.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
