package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.*;
import org.vtrade.llm.tool.QueryRewriteTool;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Agentic RAG 服务 — 固定编排模式
 * <p>
 * 不依赖 LLM 自主决策工具调用（ReAct 循环），而是用 Java 代码编排固定的检索-改写流程，
 * 保证执行可靠性。
 * <p>
 * 编排流程：
 * <pre>
 * ① 向量检索（原始问题）
 *     ├─ 命中（maxSimilarity ≥ 0.4）→ 生成回答 → 结束
 *     └─ 未命中
 * ② 第 1 轮改写 → 逐个检索改写词 → 合并去重
 *     ├─ 命中 → 生成回答 → 结束
 *     └─ 未命中
 * ③ 第 2 轮改写（不同 prompt）→ 逐个检索 → 合并去重
 *     ├─ 命中 → 生成回答 → 结束
 *     └─ 未命中
 * ④ 降级：使用 LLM 自身知识回答，明确标注"知识库未找到"
 * </pre>
 * <p>
 * SSE 事件类型：
 * <ul>
 *   <li><b>step</b> — 编排进度（phase: search/rewrite/found/fallback）</li>
 *   <li><b>message</b> — LLM 流式回答块（ChatResponse）</li>
 *   <li><b>done</b> — 编排完成信号</li>
 *   <li><b>error</b> — 错误</li>
 * </ul>
 */
@Slf4j
@Service
public class AgenticRagService {

    private static final double SIMILARITY_THRESHOLD = 0.4;
    private static final int MAX_REWRITE_ROUNDS = 2;
    private static final int SSE_BUFFER_SIZE = 4096;

    @Autowired
    private KnowledgeService knowledgeService;

    @Autowired
    private AiGatewayService gatewayService;

    @Autowired
    private QueryRewriteTool queryRewriteTool;

    @Autowired(required = false)
    private BM25Store bm25Store;

    @Autowired
    private HybridFusion hybridFusion;

    @Autowired(required = false)
    private GraphRagService graphRagService;

    @Autowired
    private TraceService traceService;

    /**
     * Agentic RAG 流式聊天 — 固定编排入口
     * <p>
     * 在后台线程（boundedElastic）执行同步编排逻辑，通过 Sinks 推送 SSE 事件。
     */
    public Flux<ServerSentEvent<Object>> chatAgentStream(RagChatRequest request) {
        Sinks.Many<ServerSentEvent<Object>> sink = Sinks.many().multicast().onBackpressureBuffer(SSE_BUFFER_SIZE);

        Mono.fromRunnable(() -> {
            try {
                doOrchestration(request, sink);
            } catch (Exception e) {
                log.error("[AgenticRAG] Orchestration error", e);
                safeEmit(sink, sseEvent("error", Map.of(
                        "error", e.getMessage() != null ? e.getMessage() : "编排异常")));
            } finally {
                sink.tryEmitComplete();
            }
        }).subscribeOn(Schedulers.boundedElastic()).subscribe();

        return sink.asFlux();
    }

    // ==================== 核心编排 ====================

    private void doOrchestration(RagChatRequest request, Sinks.Many<ServerSentEvent<Object>> sink) {
        long startTime = System.currentTimeMillis();

        String question = extractUserQuestion(request.getChatRequest());
        if (question.isEmpty()) {
            safeEmit(sink, sseEvent("error", Map.of("error", "未找到用户问题")));
            return;
        }

        String kb = request.getKnowledgeBase();
        int topK = request.getTopK() > 0 ? request.getTopK() : 5;
        double minSim = request.getMinSimilarity() > 0 ? request.getMinSimilarity() : 0.3;
        String embProvider = request.getEmbeddingProvider();
        String embModel = request.getEmbeddingModel();
        Boolean graphRagEnabled = request.getGraphRagEnabled();

        // 开始 trace
        String traceId = traceService.startTrace("agent-rag",
                request.getChatRequest().getModel(),
                request.getChatRequest().getProvider(),
                kb, question, "hybrid-agent");

        log.info("[AgenticRAG] Start: kb='{}', question='{}', topK={}, minSim={}, graphRag={}",
                kb, truncate(question, 60), topK, minSim, graphRagEnabled);

        String searchQuestion = question;
        if (Boolean.TRUE.equals(graphRagEnabled) && graphRagService != null) {
            List<String> keywords = graphRagService.getEnhancedKeywords(kb, question);
            if (!keywords.isEmpty()) {
                searchQuestion = question + " " + String.join(" ", keywords);
                log.info("[AgenticRAG] GraphRAG enhanced: +{} keywords → '{}'",
                        keywords.size(), truncate(searchQuestion, 80));
            }
        }

        // ===== Round 0：BM25 + Dense 双路并行检索 =====
        emitStep(sink, "search", 0, searchQuestion, null, null);

        List<VectorStore.SearchResult> denseResults = knowledgeService.search(
                kb, searchQuestion, topK, minSim, embProvider, embModel);
        List<VectorStore.SearchResult> bm25Results = (bm25Store != null)
                ? bm25Store.search(kb, searchQuestion, topK)
                : Collections.emptyList();

        double maxSim = getMaxSimilarity(denseResults);
        log.info("[AgenticRAG] Round 0: dense={} (maxSim={}), bm25={}",
                denseResults.size(), String.format("%.3f", maxSim), bm25Results.size());

        // BM25 有结果（关键词精确命中）或 Dense 相似度达标 → 都算命中
        boolean bm25Hit = !bm25Results.isEmpty();
        boolean denseHit = !denseResults.isEmpty() && maxSim >= SIMILARITY_THRESHOLD;

        if (bm25Hit || denseHit) {
            List<VectorStore.SearchResult> merged = mergeResults(denseResults, bm25Results, topK);
            double bestScore = bm25Hit
                    ? Math.max(maxSim, 0.5)
                    : maxSim;
            emitStep(sink, "found", 0, question, bestScore, merged.size());
            traceService.recordRetrieval(traceId, merged, System.currentTimeMillis() - startTime);
            streamLlmAndDone(request, merged, sink, startTime, 0, bestScore, traceId);
            return;
        }

        // ===== Round 1~2：改写 + 重检 =====
        for (int round = 1; round <= MAX_REWRITE_ROUNDS; round++) {
            emitStep(sink, "rewrite", round, question, null, null);

            List<String> rewritten = queryRewriteTool.rewrite(question);
            log.info("[AgenticRAG] Round {} rewrite: {} → {}", round, truncate(question, 40), rewritten);

            String searchLabel = String.join(" / ", rewritten);
            emitStep(sink, "search", round, searchLabel, null, null);

            List<VectorStore.SearchResult> merged = searchAndMerge(
                    kb, rewritten, topK, minSim, embProvider, embModel);

            maxSim = getMaxSimilarity(merged);
            log.info("[AgenticRAG] Round {}: {} merged results, maxSim={}",
                    round, merged.size(), String.format("%.3f", maxSim));

            if (!merged.isEmpty() && maxSim >= SIMILARITY_THRESHOLD) {
                emitStep(sink, "found", round, null, maxSim, merged.size());
                traceService.recordRetrieval(traceId, merged, System.currentTimeMillis() - startTime);
                streamLlmAndDone(request, merged, sink, startTime, round, maxSim, traceId);
                return;
            }
        }

        // ===== 降级：LLM 自身知识 =====
        log.info("[AgenticRAG] All rounds failed, falling back to LLM's own knowledge");
        emitStep(sink, "fallback", -1,
                "知识库中未找到相关内容，使用模型自身知识回答", null, null);
        traceService.recordRetrieval(traceId, Collections.emptyList(), System.currentTimeMillis() - startTime);
        streamLlmAndDone(request, Collections.emptyList(), sink, startTime, -1, 0.0, traceId);
    }

    // ==================== 子流程 ====================

    /**
     * 调用 LLM 流式生成，每个 chunk 作为 message 事件推送，完成后推送 done 事件。
     * 在后台线程中阻塞执行（blockLast）。
     */
    private void streamLlmAndDone(RagChatRequest request,
                                  List<VectorStore.SearchResult> results,
                                  Sinks.Many<ServerSentEvent<Object>> sink,
                                  long startTime,
                                  int finalRound,
                                  double finalMaxSim,
                                  String traceId) {
        String context = knowledgeService.buildContext(results);
        ChatRequest enhanced = buildEnhancedRequest(request, context);

        StringBuilder answerBuilder = new StringBuilder();
        int[] tokenAccum = {0, 0};

        gatewayService.chatStream(enhanced)
                .doOnNext(resp -> {
                    safeEmit(sink, sseEvent("message", resp));
                    if (resp.getContent() != null) answerBuilder.append(resp.getContent());
                    if (resp.getPromptTokens() != null) tokenAccum[0] = resp.getPromptTokens();
                    if (resp.getCompletionTokens() != null) tokenAccum[1] = resp.getCompletionTokens();
                })
                .doOnError(e -> {
                    log.error("[AgenticRAG] LLM stream error: {}", e.getMessage());
                    safeEmit(sink, sseEvent("error", Map.of("error", e.getMessage())));
                })
                .blockLast();

        long elapsed = System.currentTimeMillis() - startTime;

        // 完成 trace
        traceService.completeStreamTrace(traceId, answerBuilder.toString(),
                tokenAccum[0], tokenAccum[1], elapsed);

        Map<String, Object> doneData = new LinkedHashMap<>();
        doneData.put("finalRound", finalRound);
        doneData.put("maxSimilarity", Math.round(finalMaxSim * 1000) / 1000.0);
        doneData.put("elapsedMs", elapsed);
        safeEmit(sink, sseEvent("done", doneData));

        log.info("[AgenticRAG] Done in {}ms (finalRound={}, maxSim={})",
                elapsed, finalRound, String.format("%.3f", finalMaxSim));
    }

    /**
     * 对多个改写查询逐个检索，合并去重（按 document ID），保留最高相似度。
     */
    private List<VectorStore.SearchResult> searchAndMerge(
            String kb, List<String> queries, int topK, double minSim,
            String embProvider, String embModel) {

        Map<String, VectorStore.SearchResult> dedup = new LinkedHashMap<>();

        for (String q : queries) {
            List<VectorStore.SearchResult> partial = knowledgeService.search(
                    kb, q, topK, minSim, embProvider, embModel);
            for (VectorStore.SearchResult r : partial) {
                String docId = r.getDocument().getId() != null
                        ? r.getDocument().getId()
                        : Integer.toHexString(r.getDocument().getContent().hashCode());
                dedup.merge(docId, r, (old, neu) ->
                        neu.getSimilarity() > old.getSimilarity() ? neu : old);
            }
        }

        return dedup.values().stream()
                .sorted((a, b) -> Double.compare(b.getSimilarity(), a.getSimilarity()))
                .limit(topK)
                .collect(Collectors.toList());
    }

    /**
     * 合并 Dense + BM25 结果，去重（按 document ID）。
     * BM25 结果排前面（关键词精确命中优先），Dense 结果补充。
     */
    private List<VectorStore.SearchResult> mergeResults(
            List<VectorStore.SearchResult> dense,
            List<VectorStore.SearchResult> sparse,
            int topK) {

        Map<String, VectorStore.SearchResult> dedup = new LinkedHashMap<>();

        // BM25 先入（关键词命中优先）
        for (VectorStore.SearchResult r : sparse) {
            String docId = r.getDocument().getId() != null
                    ? r.getDocument().getId()
                    : Integer.toHexString(r.getDocument().getContent().hashCode());
            dedup.putIfAbsent(docId, r);
        }
        // Dense 补充（语义命中）
        for (VectorStore.SearchResult r : dense) {
            String docId = r.getDocument().getId() != null
                    ? r.getDocument().getId()
                    : Integer.toHexString(r.getDocument().getContent().hashCode());
            dedup.putIfAbsent(docId, r);
        }

        return dedup.values().stream()
                .limit(topK)
                .collect(Collectors.toList());
    }

    // ==================== SSE 工具 ====================

    private void emitStep(Sinks.Many<ServerSentEvent<Object>> sink, String phase, int round,
                          String query, Double maxSimilarity, Integer resultCount) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("phase", phase);
        step.put("round", round);
        if (query != null) step.put("query", query);
        if (maxSimilarity != null) step.put("maxSimilarity", maxSimilarity);
        if (resultCount != null) step.put("resultCount", resultCount);
        safeEmit(sink, sseEvent("step", step));
    }

    private ServerSentEvent<Object> sseEvent(String eventName, Object data) {
        return ServerSentEvent.<Object>builder()
                .event(eventName)
                .data(data)
                .build();
    }

    private void safeEmit(Sinks.Many<ServerSentEvent<Object>> sink, ServerSentEvent<Object> value) {
        int retries = 0;
        while (sink.tryEmitNext(value).isFailure()) {
            if (++retries > 200) {
                log.warn("[AgenticRAG] safeEmit exceeded 200 retries, dropping event");
                return;
            }
            Thread.yield();
        }
    }

    // ==================== 通用辅助 ====================

    private double getMaxSimilarity(List<VectorStore.SearchResult> results) {
        return results.stream()
                .mapToDouble(VectorStore.SearchResult::getSimilarity)
                .max()
                .orElse(0.0);
    }

    private String extractUserQuestion(ChatRequest chatRequest) {
        if (chatRequest == null || chatRequest.getMessages() == null) {
            return "";
        }
        List<ChatMessage> messages = chatRequest.getMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if ("user".equals(msg.getRole()) && msg.getContent() != null) {
                return msg.getTextContent().trim();
            }
        }
        return "";
    }

    private ChatRequest buildEnhancedRequest(RagChatRequest ragRequest, String knowledgeContext) {
        ChatRequest original = ragRequest.getChatRequest();

        StringBuilder enhancedSystemPrompt = new StringBuilder();
        enhancedSystemPrompt.append(knowledgeContext);
        enhancedSystemPrompt.append("\n\n");

        if (original.getSystemPrompt() != null && !original.getSystemPrompt().isEmpty()) {
            enhancedSystemPrompt.append(original.getSystemPrompt());
        }

        return ChatRequest.builder()
                .provider(original.getProvider())
                .model(original.getModel())
                .messages(original.getMessages())
                .systemPrompt(enhancedSystemPrompt.toString())
                .stream(ragRequest.getStream())
                .temperature(original.getTemperature())
                .maxTokens(original.getMaxTokens())
                .thinkingEnabled(original.getThinkingEnabled())
                .sessionId(original.getSessionId())
                .build();
    }

    private String truncate(String s, int maxLen) {
        return s != null && s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }
}
