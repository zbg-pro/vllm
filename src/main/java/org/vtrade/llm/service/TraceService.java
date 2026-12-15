package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.ChatResponse;
import org.vtrade.llm.model.RagTrace;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * RAG 追踪服务（可观测性核心）
 * <p>
 * 在内存中保存最近的 RAG 请求记录（默认 200 条），
 * 提供查询、统计、badcase 标记能力。
 * <p>
 * 记录会落盘到 data/trace/traces.json（最多 200 条），重启后自动恢复，
 * 避免每次重启服务"以前的数据全没了"。
 */
@Slf4j
@Service
public class TraceService {

    private static final int MAX_TRACES = 200;
    private static final File STORE_FILE = new File("data/trace/traces.json");

    private final ConcurrentLinkedDeque<RagTrace> traces = new ConcurrentLinkedDeque<>();

    @Autowired
    private ObjectMapper mapper;

    /** 有没有新变化待落盘 */
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private ScheduledExecutorService flusher;

    @PostConstruct
    void loadFromDisk() {
        if (STORE_FILE.exists()) {
            try {
                List<RagTrace> list = mapper.readValue(STORE_FILE,
                        mapper.getTypeFactory().constructCollectionType(List.class, RagTrace.class));
                // 文件里是旧→新的顺序，加回队列要反过来
                Collections.reverse(list);
                list.forEach(traces::addLast);
                log.info("[Trace] 从 {} 恢复 {} 条追踪记录", STORE_FILE.getPath(), traces.size());
            } catch (Exception e) {
                log.warn("[Trace] 历史记录读取失败（忽略继续）: {}", e.getMessage());
            }
        }
        flusher = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "trace-flusher");
            t.setDaemon(true);
            return t;
        });
        // 攒一下再写，避免流式请求期间频繁落盘
        flusher.scheduleWithFixedDelay(this::flushIfDirty, 3, 3, TimeUnit.SECONDS);
    }

    @PreDestroy
    void shutdown() {
        flushIfDirty();
        if (flusher != null) flusher.shutdownNow();
    }

    /** 标记有变化，等后台线程落盘 */
    private void touch() {
        dirty.set(true);
    }

    private void flushIfDirty() {
        if (!dirty.compareAndSet(true, false)) return;
        try {
            STORE_FILE.getParentFile().mkdirs();
            List<RagTrace> snapshot = new ArrayList<>(traces);
            Collections.reverse(snapshot); // 按时间正序存，便于阅读
            mapper.writerWithDefaultPrettyPrinter().writeValue(STORE_FILE, snapshot);
        } catch (Exception e) {
            log.warn("[Trace] 落盘失败: {}", e.getMessage());
        }
    }

    /**
     * 开始一条 trace
     */
    public String startTrace(String mode, String model, String provider,
                             String knowledgeBase, String query, String strategy) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        RagTrace trace = RagTrace.builder()
                .id(id)
                .timestamp(System.currentTimeMillis())
                .mode(mode)
                .model(model)
                .provider(provider)
                .knowledgeBase(knowledgeBase)
                .query(query)
                .retrievalStrategy(strategy)
                .chunks(Collections.emptyList())
                .build();

        traces.addFirst(trace);
        while (traces.size() > MAX_TRACES) {
            traces.removeLast();
        }
        touch();
        return id;
    }

    /**
     * 记录检索结果
     */
    public void recordRetrieval(String traceId, List<VectorStore.SearchResult> results, long retrievalMs) {
        RagTrace trace = findTrace(traceId);
        if (trace == null) return;
        trace.setRetrievalMs(retrievalMs);
        trace.setChunks(RagTrace.ChunkDetail.fromResults(results));
        touch();
    }

    /**
     * 记录 LLM 响应 + 完成 trace
     */
    public void completeTrace(String traceId, ChatResponse response, long totalMs) {
        RagTrace trace = findTrace(traceId);
        if (trace == null) return;
        if (response == null) return;

        trace.setAnswer(response.getContent());
        trace.setPromptTokens(response.getPromptTokens() != null ? response.getPromptTokens() : 0);
        trace.setCompletionTokens(response.getCompletionTokens() != null ? response.getCompletionTokens() : 0);
        trace.setTotalMs(totalMs);
        trace.setLlmMs(totalMs - trace.getRetrievalMs());
        touch();

        log.debug("[Trace] {} completed: retrieval={}ms, llm={}ms, total={}ms, tokens={}/{}",
                traceId, trace.getRetrievalMs(), trace.getLlmMs(), totalMs,
                trace.getPromptTokens(), trace.getCompletionTokens());
    }

    /**
     * 流式完成（手动传 token 和 answer）
     */
    public void completeStreamTrace(String traceId, String answer, int promptTokens,
                                    int completionTokens, long totalMs) {
        RagTrace trace = findTrace(traceId);
        if (trace == null) return;
        trace.setAnswer(answer);
        trace.setPromptTokens(promptTokens);
        trace.setCompletionTokens(completionTokens);
        trace.setTotalMs(totalMs);
        trace.setLlmMs(totalMs - trace.getRetrievalMs());
        touch();
    }

    /**
     * 标记 badcase
     */
    public void markBadCase(String traceId, String category, String note) {
        RagTrace trace = findTrace(traceId);
        if (trace == null) return;
        trace.setBadCase(true);
        trace.setBadCaseCategory(category);
        trace.setBadCaseNote(note);
        touch();
        log.info("[Trace] {} marked as badcase: {} - {}", traceId, category, note);
    }

    /**
     * 清除 badcase 标记
     */
    public void unmarkBadCase(String traceId) {
        RagTrace trace = findTrace(traceId);
        if (trace == null) return;
        trace.setBadCase(false);
        trace.setBadCaseCategory(null);
        trace.setBadCaseNote(null);
        touch();
    }

    public RagTrace getTrace(String id) {
        return findTrace(id);
    }

    /**
     * 获取 trace 列表（可过滤）
     */
    public List<RagTrace> getTraces(int limit, String filterBadCase, String filterMode) {
        return traces.stream()
                .filter(t -> {
                    if ("true".equals(filterBadCase)) return t.isBadCase();
                    if ("false".equals(filterBadCase)) return !t.isBadCase();
                    return true;
                })
                .filter(t -> {
                    if (filterMode != null && !filterMode.isEmpty()) {
                        return filterMode.equals(t.getMode());
                    }
                    return true;
                })
                .limit(limit)
                .collect(Collectors.toList());
    }

    /**
     * 获取聚合统计
     */
    public Map<String, Object> getStats() {
        List<RagTrace> all = new ArrayList<>(traces);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", all.size());

        if (all.isEmpty()) {
            stats.put("avgRetrievalMs", 0);
            stats.put("avgLlmMs", 0);
            stats.put("avgTotalMs", 0);
            stats.put("badCases", 0);
            stats.put("badCaseRate", 0);
            stats.put("avgChunks", 0);
            stats.put("avgTokens", 0);
            return stats;
        }

        double avgRetrieval = all.stream().filter(t -> t.getRetrievalMs() > 0)
                .mapToLong(RagTrace::getRetrievalMs).average().orElse(0);
        double avgLlm = all.stream().filter(t -> t.getLlmMs() > 0)
                .mapToLong(RagTrace::getLlmMs).average().orElse(0);
        double avgTotal = all.stream().filter(t -> t.getTotalMs() > 0)
                .mapToLong(RagTrace::getTotalMs).average().orElse(0);
        long badCount = all.stream().filter(RagTrace::isBadCase).count();
        double avgChunks = all.stream()
                .mapToInt(t -> t.getChunks() != null ? t.getChunks().size() : 0)
                .average().orElse(0);
        double avgTokens = all.stream()
                .mapToInt(t -> t.getPromptTokens() + t.getCompletionTokens())
                .average().orElse(0);

        stats.put("avgRetrievalMs", Math.round(avgRetrieval));
        stats.put("avgLlmMs", Math.round(avgLlm));
        stats.put("avgTotalMs", Math.round(avgTotal));
        stats.put("badCases", badCount);
        stats.put("badCaseRate", Math.round(badCount * 10000.0 / all.size()) / 100.0);
        stats.put("avgChunks", Math.round(avgChunks * 10) / 10.0);
        stats.put("avgTokens", Math.round(avgTokens));

        Map<String, Long> modeCounts = new LinkedHashMap<>();
        for (RagTrace t : all) {
            modeCounts.merge(t.getMode(), 1L, Long::sum);
        }
        stats.put("modeCounts", modeCounts);

        return stats;
    }

    public void clearAll() {
        traces.clear();
        touch();
        log.info("[Trace] All traces cleared");
    }

    private RagTrace findTrace(String id) {
        return traces.stream().filter(t -> id.equals(t.getId())).findFirst().orElse(null);
    }
}
