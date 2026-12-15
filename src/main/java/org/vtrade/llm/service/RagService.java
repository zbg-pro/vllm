package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * RAG（检索增强生成）服务
 * <p>
 * 核心流程：
 * <pre>
 * 用户提问 → Embedding 向量化 → VectorDB 检索相似文档
 *   → 拼接增强 Prompt → LLM 生成回答
 * </pre>
 */
@Slf4j
@Service
public class RagService {

    @Autowired
    private KnowledgeService knowledgeService;

    @Autowired
    private AiGatewayService gatewayService;

    @Autowired
    private RerankService rerankService;

    @Autowired(required = false)
    private BM25Store bm25Store;

    @Autowired
    private HybridFusion hybridFusion;

    @Autowired
    private org.vtrade.llm.config.LlmProperties properties;

    @Autowired(required = false)
    private GraphRagService graphRagService;

    @Autowired
    private TraceService traceService;

    /**
     * 执行检索：根据 retrievalStrategy 选择 dense / sparse / hybrid 三种策略。
     * <p>
     * dense: 向量检索（+ 可选 rerank）
     * sparse: BM25 关键词检索
     * hybrid: dense + sparse 并行 → RRF 融合（+ 可选 rerank）
     */
    private List<VectorStore.SearchResult> retrieve(
            String knowledgeBase, String question,
            int topK, double minSimilarity,
            String embeddingProvider, String embeddingModel,
            String retrievalStrategy,
            Boolean graphRagEnabled) {

        org.vtrade.llm.config.LlmProperties.RagConfig rag = properties.getRag();

        String enhancedQuestion = question;
        if (Boolean.TRUE.equals(graphRagEnabled) && graphRagService != null) {
            List<String> keywords = graphRagService.getEnhancedKeywords(knowledgeBase, question);
            if (!keywords.isEmpty()) {
                enhancedQuestion = question + " " + String.join(" ", keywords);
                log.info("[RAG] GraphRAG enhanced: +{} keywords → '{}'",
                        keywords.size(), truncate(enhancedQuestion, 80));
            }
        }

        if (retrievalStrategy == null) {
            retrievalStrategy = "hybrid";
        }

        switch (retrievalStrategy.toLowerCase()) {

            case "sparse": {
                if (bm25Store == null) {
                    log.warn("[RAG] BM25 store not available, fallback to dense");
                    return retrieveDense(knowledgeBase, enhancedQuestion, topK, minSimilarity,
                            embeddingProvider, embeddingModel, rag);
                }
                return bm25Store.search(knowledgeBase, enhancedQuestion, topK);
            }

            case "dense": {
                return retrieveDense(knowledgeBase, enhancedQuestion, topK, minSimilarity,
                        embeddingProvider, embeddingModel, rag);
            }

            case "hybrid":
            default: {
                if (bm25Store == null) {
                    log.warn("[RAG] BM25 store not available, fallback to dense");
                    return retrieveDense(knowledgeBase, enhancedQuestion, topK, minSimilarity,
                            embeddingProvider, embeddingModel, rag);
                }

                int candidateK = rag.isRerankEnabled()
                        ? Math.max(topK, rag.getRerankCandidateK()) : topK;

                List<VectorStore.SearchResult> denseResults = knowledgeService.search(
                        knowledgeBase, enhancedQuestion, candidateK, minSimilarity,
                        embeddingProvider, embeddingModel);
                List<VectorStore.SearchResult> sparseResults = bm25Store.search(
                        knowledgeBase, enhancedQuestion, candidateK);

                List<VectorStore.SearchResult> fused = hybridFusion.fuse(
                        denseResults, sparseResults, candidateK, rag.getHybridRrfK());

                if (rag.isRerankEnabled() && !fused.isEmpty()) {
                    int finalK = Math.min(rag.getRerankFinalK(), topK);
                    return rerankService.rerank(enhancedQuestion, fused, finalK);
                }
                return fused.stream().limit(topK).collect(Collectors.toList());
            }
        }
    }

    /**
     * 纯向量检索路径（dense 策略，含可选 rerank）
     */
    private List<VectorStore.SearchResult> retrieveDense(
            String knowledgeBase, String question,
            int topK, double minSimilarity,
            String embeddingProvider, String embeddingModel,
            org.vtrade.llm.config.LlmProperties.RagConfig rag) {

        if (!rag.isRerankEnabled()) {
            return knowledgeService.search(knowledgeBase, question, topK, minSimilarity,
                    embeddingProvider, embeddingModel);
        }

        int candidateK = Math.max(topK, rag.getRerankCandidateK());
        List<VectorStore.SearchResult> candidates = knowledgeService.search(
                knowledgeBase, question, candidateK, minSimilarity,
                embeddingProvider, embeddingModel);

        if (candidates.isEmpty()) {
            return candidates;
        }

        int finalK = Math.min(rag.getRerankFinalK(), topK);
        return rerankService.rerank(question, candidates, finalK);
    }

    /**
     * RAG 模式聊天（非流式）
     *
     * @param request RAG 请求
     * @return 增强后的 ChatResponse
     */
    public Mono<ChatResponse> chat(RagChatRequest request) {
        long startTime = System.currentTimeMillis();

        // 1. 从消息中提取用户问题
        String question = extractUserQuestion(request.getChatRequest());
        if (question.isEmpty()) {
            return Mono.just(buildError("EMPTY_QUESTION", "未找到用户问题", request));
        }

        // 开始 trace
        String traceId = traceService.startTrace("rag",
                request.getChatRequest().getModel(),
                request.getChatRequest().getProvider(),
                request.getKnowledgeBase(), question,
                request.getRetrievalStrategy());

        // 2. 检索知识库
        long retrievalStart = System.currentTimeMillis();
        List<VectorStore.SearchResult> searchResults = retrieve(
                request.getKnowledgeBase(), question,
                request.getTopK(), request.getMinSimilarity(),
                request.getEmbeddingProvider(), request.getEmbeddingModel(),
                request.getRetrievalStrategy(),
                request.getGraphRagEnabled());
        long retrievalMs = System.currentTimeMillis() - retrievalStart;
        traceService.recordRetrieval(traceId, searchResults, retrievalMs);

        log.info("[RAG] Search kb='{}': strategy='{}', query='{}', found {} results in {}ms",
                request.getKnowledgeBase(),
                request.getRetrievalStrategy(),
                truncate(question, 60),
                searchResults.size(),
                retrievalMs);

        // 3. 构建增强上下文
        String knowledgeContext = knowledgeService.buildContext(searchResults);

        // 4. 构建增强 Prompt
        ChatRequest enhancedRequest = buildEnhancedRequest(request, knowledgeContext);

        // 5. 调用 LLM
        return gatewayService.chat(enhancedRequest)
                .map(response -> {
                    response.setPromptTokens(
                            (response.getPromptTokens() != null ? response.getPromptTokens() : 0));
                    // 来源清单：编号与回答里的 [参考资料 n] 对应
                    response.setReferences(buildReferences(searchResults));
                    return response;
                })
                .doOnSuccess(response -> {
                    long totalMs = System.currentTimeMillis() - startTime;
                    traceService.completeTrace(traceId, response, totalMs);
                    log.info("[RAG] Chat completed in {}ms", totalMs);
                });
    }

    /**
     * RAG 模式流式聊天
     */
    public Flux<ChatResponse> chatStream(RagChatRequest request) {
        long startTime = System.currentTimeMillis();

        // 1. 提取问题
        String question = extractUserQuestion(request.getChatRequest());
        if (question.isEmpty()) {
            return Flux.just(buildError("EMPTY_QUESTION", "未找到用户问题", request));
        }

        // 开始 trace
        String traceId = traceService.startTrace("rag-stream",
                request.getChatRequest().getModel(),
                request.getChatRequest().getProvider(),
                request.getKnowledgeBase(), question,
                request.getRetrievalStrategy());

        // 2. 检索知识库（同步，流式开始前完成）
        long retrievalStart = System.currentTimeMillis();
        List<VectorStore.SearchResult> searchResults = retrieve(
                request.getKnowledgeBase(), question,
                request.getTopK(), request.getMinSimilarity(),
                request.getEmbeddingProvider(), request.getEmbeddingModel(),
                request.getRetrievalStrategy(),
                request.getGraphRagEnabled());
        long retrievalMs = System.currentTimeMillis() - retrievalStart;
        traceService.recordRetrieval(traceId, searchResults, retrievalMs);

        log.info("[RAG-Stream] Search kb='{}': strategy='{}', query='{}', found {} results in {}ms",
                request.getKnowledgeBase(),
                request.getRetrievalStrategy(),
                truncate(question, 60),
                searchResults.size(),
                retrievalMs);

        // 3. 构建增强上下文
        String knowledgeContext = knowledgeService.buildContext(searchResults);

        // 4. 构建增强 Prompt + 流式输出
        ChatRequest enhancedRequest = buildEnhancedRequest(request, knowledgeContext);

        StringBuilder answerBuilder = new StringBuilder();
        int[] tokenAccum = {0, 0};

        // 5. 先发一条来源清单事件（编号与回答里的 [参考资料 n] 一一对应），再流式输出正文。
        //    前端据此在回答下方展示「参考来源」，不再需要去 /trace 页面对照。
        ChatResponse refsEvent = ChatResponse.builder()
                .references(buildReferences(searchResults))
                .build();

        return Flux.concat(
                Flux.just(refsEvent),
                gatewayService.chatStream(enhancedRequest)
                .doOnNext(resp -> {
                    if (resp.getContent() != null) answerBuilder.append(resp.getContent());
                    if (resp.getPromptTokens() != null) tokenAccum[0] = resp.getPromptTokens();
                    if (resp.getCompletionTokens() != null) tokenAccum[1] = resp.getCompletionTokens();
                })
                .doOnComplete(() -> {
                    long totalMs = System.currentTimeMillis() - startTime;
                    traceService.completeStreamTrace(traceId, answerBuilder.toString(),
                            tokenAccum[0], tokenAccum[1], totalMs);
                    log.info("[RAG-Stream] Completed in {}ms", totalMs);
                })
                .doOnError(e -> log.error("[RAG-Stream] Error: {}", e.getMessage())));
    }

    /**
     * 把检索结果转成前端展示用的来源清单。
     * 顺序与 buildContext 中「参考资料 n」的编号一致（第 i 条 → 编号 i+1）。
     */
    private List<ChatResponse.Reference> buildReferences(List<VectorStore.SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChatResponse.Reference> refs = new ArrayList<>(results.size());
        for (int i = 0; i < results.size(); i++) {
            VectorStore.SearchResult r = results.get(i);
            String content = r.getDocument().getContent();
            String snippet = content != null && content.length() > 200
                    ? content.substring(0, 200) + "..." : content;
            refs.add(ChatResponse.Reference.builder()
                    .index(i + 1)
                    .title(r.getDocument().getTitle())
                    .similarity(r.getSimilarity())
                    .snippet(snippet)
                    .docId(r.getDocument().getId())
                    .build());
        }
        return refs;
    }

    /**
     * 仅检索知识库（不调用 LLM）
     */
    public List<VectorStore.SearchResult> search(String knowledgeBase, String query,
                                                  int topK, double minSimilarity) {
        return knowledgeService.search(knowledgeBase, query, topK, minSimilarity);
    }

    // ==================== 内部方法 ====================

    /**
     * 从 ChatRequest.messages 中提取最后一条用户消息
     */
    private String extractUserQuestion(ChatRequest chatRequest) {
        if (chatRequest == null || chatRequest.getMessages() == null) {
            return "";
        }
        // 从后往前找最后一条用户消息
        List<ChatMessage> messages = chatRequest.getMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if ("user".equals(msg.getRole()) && msg.getContent() != null) {
                return msg.getTextContent().trim();
            }
        }
        return "";
    }

    /**
     * 构建增强后的 ChatRequest：将知识上下文附加到系统提示中
     */
    private ChatRequest buildEnhancedRequest(RagChatRequest ragRequest, String knowledgeContext) {
        ChatRequest original = ragRequest.getChatRequest();

        // 构建增强后的系统提示
        StringBuilder enhancedSystemPrompt = new StringBuilder();
        enhancedSystemPrompt.append(knowledgeContext);
        enhancedSystemPrompt.append("\n\n");

        if (original.getSystemPrompt() != null && !original.getSystemPrompt().isEmpty()) {
            enhancedSystemPrompt.append(original.getSystemPrompt());
        }

        ChatRequest.ChatRequestBuilder builder = ChatRequest.builder()
                .provider(original.getProvider())
                .model(original.getModel())
                .messages(original.getMessages())
                .systemPrompt(enhancedSystemPrompt.toString())
                .stream(ragRequest.getStream())
                .temperature(original.getTemperature())
                .maxTokens(original.getMaxTokens())
                .thinkingEnabled(original.getThinkingEnabled())
                .sessionId(original.getSessionId());

        return builder.build();
    }

    private ChatResponse buildError(String code, String message, RagChatRequest request) {
        return ChatResponse.builder()
                .model(request.getModel())
                .provider(request.getProvider())
                .error(new ChatResponse.ErrorInfo(code, message, null))
                .created(System.currentTimeMillis())
                .build();
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "null";
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }
}
