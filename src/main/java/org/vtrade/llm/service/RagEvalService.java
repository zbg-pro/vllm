package org.vtrade.llm.service;

import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.KnowledgeDocument;
import org.vtrade.llm.model.RagEvalResult;
import org.vtrade.llm.model.RagE2EResult;
import org.vtrade.llm.model.RagTestQuestion;
import org.vtrade.llm.service.VectorStore.SearchResult;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * RAG 检索评估服务
 * <p>
 * 核心职责：
 * <ol>
 *   <li>生成测试集 — 遍历知识库 chunk，让 LLM 为每个 chunk 生成问题</li>
 *   <li>跑评估 — 对每个测试问题跑检索，检查 ground truth chunk 是否在 top-K 中</li>
 *   <li>算指标 — Recall@K / MRR / Precision@K</li>
 * </ol>
 * <p>
 * 测试集以 JSON 文件持久化到 data/rag-eval/ 目录，按知识库名隔离。
 */
@Slf4j
@Service
public class RagEvalService {

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private KnowledgeService knowledgeService;

    @Autowired
    private BM25Store bm25Store;

    @Autowired
    private RerankService rerankService;

    @Autowired
    private HybridFusion hybridFusion;

    /** 可选注入：GraphRAG 实体扩词（与聊天链路同款），未启用时安全跳过 */
    @Autowired(required = false)
    private GraphRagService graphRagService;

    @Autowired
    private LlmProperties properties;

    /** 测试集存储目录 */
    private static final String EVAL_DIR = "data/rag-eval";

    /** 内存缓存：kb → 测试问题列表 */
    private final Map<String, List<RagTestQuestion>> testSetCache = new ConcurrentHashMap<>();

    /** 内存缓存：kb → 最近一次评估结果 */
    private final Map<String, RagEvalResult> lastResultCache = new ConcurrentHashMap<>();

    /** 内存缓存：kb → 最近一次端到端评估结果 */
    private final Map<String, RagE2EResult> lastE2EResultCache = new ConcurrentHashMap<>();

    // ========================================================================
    //  测试集管理
    // ========================================================================

    /**
     * 获取知识库的测试集（从缓存或磁盘加载）
     */
    public List<RagTestQuestion> getTestSet(String knowledgeBase) {
        return testSetCache.computeIfAbsent(knowledgeBase, this::loadFromDisk);
    }

    /**
     * 生成测试集（已改为异步模式）：
     * startGeneration 提交任务并立即返回，runGeneration 后台执行，
     * getGenerationProgress 供前端轮询进度与平均速度。
     */
    /** 采样上限：chunk 数超过此值时随机采样，避免大规模知识库生成时间过长 */
    private static final int MAX_SAMPLE_CHUNKS = 100;

    // ===== 异步出题：任务提交 + 进度查询（与 GraphRAG 抽取同一模式）=====

    /** 出题进度快照，Controller 以 JSON 返回给前端轮询展示 */
    public static class GenerationProgress {
        /** GENERATING 逐块出题 / SAVING 保存测试集 / DONE / FAILED */
        public volatile String phase = "GENERATING";
        public volatile String message = "";
        public String kb;
        public String model;
        /** 知识库 chunk 总数（采样前的规模） */
        public int totalDocs;
        /** 本次实际出题的块数（采样后） */
        public int totalChunks;
        public final AtomicInteger completedChunks = new AtomicInteger();
        public final AtomicInteger failedChunks = new AtomicInteger();
        /** 当前累计生成的问题数（实时） */
        public volatile int questionCount;
        public long startTs;
        public volatile long endTs;
        public volatile boolean success;
        public volatile String resultMessage;
    }

    private final Map<String, GenerationProgress> genProgressMap = new ConcurrentHashMap<>();

    /** 单线程执行器：同一时间只跑一个出题任务 */
    private final java.util.concurrent.ExecutorService generationExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rageval-generate");
                t.setDaemon(true);
                return t;
            });

    /** 出题并发数：全核并发会把本地 Ollama 打爆（Read timed out），默认 2，可配置 */
    @org.springframework.beans.factory.annotation.Value("${rag.eval.generation-concurrency:2}")
    private int generationConcurrency;

    /**
     * 提交出题任务：快速校验后立即返回，出题在后台线程执行，
     * 前端用 GET /testset/progress?kb= 每 2 秒轮询进度。
     */
    public Map<String, Object> startGeneration(String knowledgeBase, int questionsPerChunkRaw,
                                               String providerRaw, String modelRaw) {
        final int questionsPerChunk = questionsPerChunkRaw > 0 ? questionsPerChunkRaw : 3;
        final String provider = (providerRaw != null && !providerRaw.isEmpty()) ? providerRaw : "ollama";
        // 默认 gemma3:4b：实测本机 Ollama 0.40 下 qwen3:4b 不守 JSON 格式（复述任务、0 实体）
        final String model = (modelRaw != null && !modelRaw.isEmpty()) ? modelRaw : "gemma3:4b";

        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("knowledgeBase", knowledgeBase);

        GenerationProgress existing = genProgressMap.get(knowledgeBase);
        if (existing != null && !"DONE".equals(existing.phase) && !"FAILED".equals(existing.phase)) {
            ack.put("success", false);
            ack.put("message", "该知识库已有出题任务在进行中，请等待完成后再试");
            return ack;
        }

        List<KnowledgeDocument> allDocs = vectorStore.getAllDocuments(knowledgeBase);
        if (allDocs.isEmpty()) {
            log.warn("[RagEval] No documents in kb='{}', cannot generate test set", knowledgeBase);
            ack.put("success", false);
            ack.put("message", "知识库为空或不存在，请先上传文档");
            return ack;
        }

        // provider=ollama 时先 ping 本地服务，避免 100 块空转 5 分钟全失败
        if ("ollama".equals(provider)) {
            String ollamaProblem = checkOllamaAlive();
            if (ollamaProblem != null) {
                ack.put("success", false);
                ack.put("message", "生成中止：" + ollamaProblem);
                return ack;
            }
        }

        List<KnowledgeDocument> docs = allDocs;
        boolean sampled = false;
        if (allDocs.size() > MAX_SAMPLE_CHUNKS) {
            Collections.shuffle(allDocs);
            docs = allDocs.subList(0, MAX_SAMPLE_CHUNKS);
            sampled = true;
            log.info("[RagEval] Sampled {}/{} chunks (>{})", MAX_SAMPLE_CHUNKS, allDocs.size(), MAX_SAMPLE_CHUNKS);
        }

        final GenerationProgress progress = new GenerationProgress();
        progress.kb = knowledgeBase;
        progress.model = model;
        progress.totalDocs = allDocs.size();
        progress.totalChunks = docs.size();
        progress.startTs = System.currentTimeMillis();
        progress.message = String.format("已就绪：AI 将逐块阅读 %d 个块，每块出 %d 道题%s",
                docs.size(), questionsPerChunk, sampled ? "（从 " + allDocs.size() + " 块中采样）" : "");
        genProgressMap.put(knowledgeBase, progress);

        final List<KnowledgeDocument> taskDocs = new ArrayList<>(docs);
        final String collectionName = vectorStore.getCollectionName(knowledgeBase);
        final long generatedAt = System.currentTimeMillis();
        final int totalChunksAtGen = allDocs.size();
        final boolean sampledFinal = sampled;
        generationExecutor.submit(() -> runGeneration(knowledgeBase, questionsPerChunk, provider, model,
                taskDocs, collectionName, generatedAt, totalChunksAtGen, sampledFinal, progress));

        log.info("[RagEval] Generate submitted: kb='{}', {} chunks{}, {} q/chunk, provider={}/{}, concurrency={}",
                knowledgeBase, docs.size(), sampled ? " [sampled]" : "", questionsPerChunk, provider, model, generationConcurrency);

        ack.put("success", true);
        ack.put("started", true);
        ack.put("totalDocs", allDocs.size());
        ack.put("totalChunks", docs.size());
        ack.put("questionsPerChunk", questionsPerChunk);
        ack.put("model", model);
        ack.put("message", progress.message);
        return ack;
    }

    /** 查询出题进度（前端轮询用），无任务时 phase=IDLE */
    public Map<String, Object> getGenerationProgress(String knowledgeBase) {
        Map<String, Object> out = new LinkedHashMap<>();
        GenerationProgress p = genProgressMap.get(knowledgeBase);
        if (p == null) {
            out.put("phase", "IDLE");
            out.put("message", "没有进行中的出题任务");
            return out;
        }
        long elapsed = (p.endTs > 0 ? p.endTs : System.currentTimeMillis()) - p.startTs;
        int completed = p.completedChunks.get();
        out.put("phase", p.phase);
        out.put("message", p.message);
        out.put("kb", p.kb);
        out.put("model", p.model);
        out.put("totalDocs", p.totalDocs);
        out.put("totalChunks", p.totalChunks);
        out.put("completedChunks", completed);
        out.put("failedChunks", p.failedChunks.get());
        out.put("questionCount", p.questionCount);
        out.put("elapsedMs", elapsed);
        // 平均速度：每块 / 每题耗时（毫秒），completed 或 questionCount 为 0 时不给（除零）
        out.put("avgMsPerChunk", completed > 0 ? elapsed / completed : null);
        out.put("avgMsPerQuestion", p.questionCount > 0 ? elapsed / p.questionCount : null);
        out.put("success", p.success);
        out.put("resultMessage", p.resultMessage);
        return out;
    }

    /** 后台执行出题：逐块生成 → 保存；全程更新 progress 供前端展示 */
    private void runGeneration(String knowledgeBase, int questionsPerChunk, String provider, String model,
                               List<KnowledgeDocument> docs, String collectionName,
                               long generatedAt, int totalChunksAtGen, boolean sampled,
                               GenerationProgress progress) {
        List<RagTestQuestion> allQuestions = Collections.synchronizedList(new ArrayList<>());

        // 固定小并发池：全核并发（parallelStream）会同时十几个请求打本地模型导致排队超时
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(Math.max(1, generationConcurrency));
        try {
            List<java.util.concurrent.CompletableFuture<Void>> futures = docs.stream()
                    .map(doc -> java.util.concurrent.CompletableFuture.runAsync(() -> {
                        try {
                            List<String> questions = generateQuestionsForChunk(doc, questionsPerChunk, provider, model);
                            for (String q : questions) {
                                String snippet = doc.getContent() != null && doc.getContent().length() > 200
                                        ? doc.getContent().substring(0, 200) + "..."
                                        : doc.getContent();

                                allQuestions.add(RagTestQuestion.builder()
                                        .question(q)
                                        .expectedDocId(doc.getId())
                                        .expectedTitle(doc.getTitle())
                                        .expectedSnippet(snippet)
                                        .knowledgeBase(knowledgeBase)
                                        .collectionName(collectionName)
                                        .generatedAt(generatedAt)
                                        .build());
                            }
                        } catch (Exception e) {
                            progress.failedChunks.incrementAndGet();
                            log.warn("[RagEval] Failed to generate questions for chunk '{}': {}",
                                    doc.getId(), e.getMessage());
                        } finally {
                            // 进度更新：前端 2 秒轮询，展示第 x/y 块、题目数、平均速度
                            progress.completedChunks.incrementAndGet();
                            progress.questionCount = allQuestions.size();
                        }
                    }, pool))
                    .collect(Collectors.toList());
            java.util.concurrent.CompletableFuture.allOf(
                    futures.toArray(new java.util.concurrent.CompletableFuture[0])).join();
        } finally {
            pool.shutdown();
        }

        progress.phase = "SAVING";
        progress.message = "出题完成，正在保存测试集";

        List<RagTestQuestion> sorted = new ArrayList<>(allQuestions);
        testSetCache.put(knowledgeBase, sorted);
        saveToDisk(knowledgeBase, sorted);

        // 换卷后旧评估成绩失效：它考的是旧测试集，题目已换、分数不可比，清掉避免误导
        if (!sorted.isEmpty()) {
            lastResultCache.remove(knowledgeBase);
            File oldResult = getResultFile(knowledgeBase);
            if (oldResult.exists() && oldResult.delete()) {
                log.info("[RagEval] Old eval result invalidated for kb='{}' (test set regenerated)", knowledgeBase);
            }
        }

        String doneMsg = String.format("出题完成：%d 个块生成 %d 道题（失败块 %d），平均每块 %.1f 秒、每题 %.1f 秒",
                docs.size(), sorted.size(), progress.failedChunks.get(),
                docs.size() > 0 ? (System.currentTimeMillis() - progress.startTs) / 1000.0 / docs.size() : 0,
                sorted.size() > 0 ? (System.currentTimeMillis() - progress.startTs) / 1000.0 / sorted.size() : 0);
        if (!sorted.isEmpty()) {
            doneMsg += "。旧测试集已备份，旧评估结果已失效，请基于新测试集重新评估";
        }

        log.info("[RagEval] Test set generated: kb='{}', collection='{}', {} questions from {} chunks (库内共 {} 块), generatedAt={}",
                knowledgeBase, collectionName, sorted.size(), docs.size(), totalChunksAtGen, generatedAt);

        progress.phase = sorted.isEmpty() ? "FAILED" : "DONE";
        progress.success = !sorted.isEmpty();
        progress.resultMessage = sorted.isEmpty()
                ? "出题完成但得到 0 道题：所有块都未生成出问题，请检查模型是否可用"
                : doneMsg;
        progress.message = progress.resultMessage;
        progress.endTs = System.currentTimeMillis();
    }

    /** provider=ollama 时检查本地服务可达（baseUrl 可能带 /v1 后缀，/api/tags 在根路径） */
    private String checkOllamaAlive() {
        try {
            LlmProperties.ProviderConfig cfg = properties.getProviders().get("ollama");
            if (cfg == null || cfg.getBaseUrl() == null) {
                return "未配置 ollama provider";
            }
            String root = cfg.getBaseUrl().replaceAll("/v1/?$", "");
            String resp = HttpUtil.createGet(root + "/api/tags").timeout(5000).execute().body();
            if (resp == null || !resp.contains("models")) {
                return "Ollama 无正常响应（" + root + "/api/tags）";
            }
            return null;
        } catch (Exception e) {
            return "本地 Ollama 不可达，请先启动 ollama serve 再出题";
        }
    }

    /**
     * 清空知识库的测试集
     */
    public void clearTestSet(String knowledgeBase) {
        testSetCache.remove(knowledgeBase);
        lastResultCache.remove(knowledgeBase);
        File file = getTestSetFile(knowledgeBase);
        if (file.exists()) {
            file.delete();
        }
        log.info("[RagEval] Test set cleared for kb='{}'", knowledgeBase);
    }

    /**
     * 删除单条测试问题
     */
    public boolean deleteQuestion(String knowledgeBase, String questionId) {
        List<RagTestQuestion> testSet = getTestSet(knowledgeBase);
        boolean removed = testSet.removeIf(q -> q.getId().equals(questionId));
        if (removed) {
            saveToDisk(knowledgeBase, testSet);
            log.info("[RagEval] Deleted question '{}' from kb='{}'", questionId, knowledgeBase);
        }
        return removed;
    }

    // ========================================================================
    //  评估
    // ========================================================================

    /**
     * 跑评估
     *
     * @param knowledgeBase 知识库
     * @param topK          top-K（最终保留数量）
     * @param minSim        最低相似度
     * @param useBM25       是否使用 BM25 混合检索
     * @param useRerank     是否使用 Rerank 精排
     * @return 评估结果
     */
    // ===== 评估异步化：任务提交 + 进度查询（长评估不再被浏览器连接中断）=====

    /** 评估进度快照；基础评估与端到端评估共用（E2E 只用到 completed/total） */
    public static class EvaluationProgress {
        /** RUNNING / DONE / FAILED */
        public volatile String phase = "RUNNING";
        public volatile String message = "";
        public String kb;
        public int totalQuestions;
        public final AtomicInteger completedQuestions = new AtomicInteger();
        public volatile int hitCount;
        public long startTs;
        public volatile long endTs;
        public volatile boolean success;
        public volatile String resultMessage;
        public int topK;
        public double minSim;
        public boolean useBM25;
        public boolean useRerank;
        public boolean graphRagEnabled;
    }

    private final Map<String, EvaluationProgress> evalProgressMap = new ConcurrentHashMap<>();
    private final Map<String, EvaluationProgress> e2eProgressMap = new ConcurrentHashMap<>();

    private final java.util.concurrent.ExecutorService evaluationExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rageval-evaluate");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.ExecutorService e2eEvaluationExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rageval-e2e");
                t.setDaemon(true);
                return t;
            });

    /**
     * 提交基础评估任务：快速校验后立即返回，评估在后台线程执行，
     * 前端用 GET /run/progress?kb= 轮询。开精排时 166 题约 25 分钟，同步接口会被浏览器中断。
     */
    public Map<String, Object> startEvaluation(String knowledgeBase, int topK, double minSim,
                                               boolean useBM25, boolean useRerank, boolean graphRagEnabled) {
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("knowledgeBase", knowledgeBase);

        EvaluationProgress running = evalProgressMap.get(knowledgeBase);
        if (running != null && !"DONE".equals(running.phase) && !"FAILED".equals(running.phase)) {
            ack.put("success", false);
            ack.put("message", "该知识库已有评估任务在进行中，请等待完成后再试");
            return ack;
        }

        List<RagTestQuestion> testSet = getTestSet(knowledgeBase);
        if (testSet.isEmpty()) {
            ack.put("success", false);
            ack.put("message", "测试集为空，请先生成测试集");
            return ack;
        }

        // 评估前自检：知识库重新上传后 chunk id 会全部更换，旧测试集将全部判为未命中
        Set<String> expectedIds = testSet.stream()
                .map(RagTestQuestion::getExpectedDocId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (!expectedIds.isEmpty()) {
            int existing = vectorStore.countExistingIds(knowledgeBase, expectedIds);
            if (existing == 0) {
                log.warn("[RagEval] Test set is stale: kb='{}', {} expected chunk ids, 0 exist",
                        knowledgeBase, expectedIds.size());
                ack.put("success", false);
                ack.put("message", "测试集已失效：其中 " + expectedIds.size() + " 个答案块 id 在当前知识库中一个都找不到，" +
                        "通常是知识库重新上传后 chunk id 变了。请重新生成测试集后再评估。");
                return ack;
            }
        }

        EvaluationProgress progress = new EvaluationProgress();
        progress.kb = knowledgeBase;
        progress.totalQuestions = testSet.size();
        progress.topK = topK;
        progress.minSim = minSim;
        progress.useBM25 = useBM25;
        progress.useRerank = useRerank;
        progress.graphRagEnabled = graphRagEnabled;
        progress.startTs = System.currentTimeMillis();
        progress.message = String.format("开始评估 %d 道题（精排=%s，GraphRAG=%s）",
                testSet.size(), useRerank ? "开" : "关", graphRagEnabled ? "开" : "关");
        evalProgressMap.put(knowledgeBase, progress);

        final List<RagTestQuestion> taskQuestions = new ArrayList<>(testSet);
        evaluationExecutor.submit(() -> runEvaluationTask(knowledgeBase, taskQuestions, topK, minSim,
                useBM25, useRerank, graphRagEnabled, progress));

        log.info("[RagEval] Evaluation submitted: kb='{}', {} questions, topK={}, useBM25={}, useRerank={}, graphRag={}",
                knowledgeBase, testSet.size(), topK, useBM25, useRerank, graphRagEnabled);

        ack.put("success", true);
        ack.put("started", true);
        ack.put("totalQuestions", testSet.size());
        ack.put("message", progress.message);
        return ack;
    }

    /** 查询基础评估进度（前端轮询用），无任务时 phase=IDLE */
    public Map<String, Object> getEvaluationProgress(String knowledgeBase) {
        Map<String, Object> out = new LinkedHashMap<>();
        EvaluationProgress p = evalProgressMap.get(knowledgeBase);
        if (p == null) {
            out.put("phase", "IDLE");
            out.put("message", "没有进行中的评估任务");
            return out;
        }
        long elapsed = (p.endTs > 0 ? p.endTs : System.currentTimeMillis()) - p.startTs;
        int completed = p.completedQuestions.get();
        out.put("phase", p.phase);
        out.put("message", p.message);
        out.put("kb", p.kb);
        out.put("totalQuestions", p.totalQuestions);
        out.put("completedQuestions", completed);
        out.put("hitCount", p.hitCount);
        // 实时 Recall（基于已完成题），前端进度条展示
        out.put("recallSoFar", completed > 0
                ? Math.round((double) p.hitCount / completed * 10000.0) / 100.0 : null);
        out.put("elapsedMs", elapsed);
        out.put("avgMsPerQuestion", completed > 0 ? elapsed / completed : null);
        out.put("success", p.success);
        out.put("resultMessage", p.resultMessage);
        out.put("topK", p.topK);
        out.put("useBM25", p.useBM25);
        out.put("useRerank", p.useRerank);
        out.put("graphRagEnabled", p.graphRagEnabled);
        return out;
    }

    /** 后台执行基础评估：逐题检索并累计命中，全程更新进度 */
    private void runEvaluationTask(String knowledgeBase, List<RagTestQuestion> testSet, int topK, double minSim,
                                   boolean useBM25, boolean useRerank, boolean graphRagEnabled,
                                   EvaluationProgress progress) {
        try {
            RagEvalResult result = executeEvaluation(knowledgeBase, testSet, topK, minSim,
                    useBM25, useRerank, graphRagEnabled, progress);
            boolean ok = result != null && result.getTotalQuestions() > 0 && result.getWarning() == null;
            progress.phase = ok ? "DONE" : "FAILED";
            progress.success = ok;
            if (result != null) progress.hitCount = result.getHitCount();
            progress.resultMessage = ok
                    ? String.format("评估完成：Recall@%d=%.1f%%，MRR=%.3f，命中 %d/%d",
                        topK, result.getRecallAtK() * 100, result.getMrr(),
                        result.getHitCount(), result.getTotalQuestions())
                    : "评估失败：测试集失效或无可评估题目";
            progress.message = progress.resultMessage;
        } catch (Exception e) {
            log.error("[RagEval] Evaluation failed: kb='{}', {}", knowledgeBase, e.getMessage(), e);
            progress.phase = "FAILED";
            progress.success = false;
            progress.resultMessage = "评估失败：" + e.getMessage();
            progress.message = progress.resultMessage;
        } finally {
            progress.endTs = System.currentTimeMillis();
        }
    }

    private RagEvalResult executeEvaluation(String knowledgeBase, List<RagTestQuestion> testSet,
                                            int topK, double minSim,
                                            boolean useBM25, boolean useRerank, boolean graphRagEnabled,
                                            EvaluationProgress progress) {
        log.info("[RagEval] Running evaluation: kb='{}', {} questions, topK={}, minSim={}, useBM25={}, useRerank={}, graphRag={}",
                knowledgeBase, testSet.size(), topK, minSim, useBM25, useRerank, graphRagEnabled);

        List<RagEvalResult.EvalDetail> details = new ArrayList<>();
        int hitCount = 0;
        double reciprocalRankSum = 0.0;
        double precisionSum = 0.0;

        for (int i = 0; i < testSet.size(); i++) {
            RagTestQuestion tq = testSet.get(i);

            List<SearchResult> results = doSearch(knowledgeBase, tq.getQuestion(), topK, minSim, useBM25, useRerank, graphRagEnabled);

            int foundRank = -1;
            List<String> retrievedTitles = new ArrayList<>();
            List<String> retrievedSnippets = new ArrayList<>();
            List<Double> retrievedScores = new ArrayList<>();

            for (int rank = 0; rank < results.size(); rank++) {
                SearchResult r = results.get(rank);
                String docId = r.getDocument().getId();
                retrievedTitles.add(r.getDocument().getTitle() != null
                        ? r.getDocument().getTitle() : "(无标题)");
                String content = r.getDocument().getContent();
                retrievedSnippets.add(content != null && content.length() > 80
                        ? content.substring(0, 80).replace("\n", " ") + "..."
                        : (content != null ? content.replace("\n", " ") : ""));
                retrievedScores.add(Math.round(r.getSimilarity() * 10000.0) / 10000.0);

                if (docId != null && docId.equals(tq.getExpectedDocId())) {
                    foundRank = rank + 1;
                }
            }

            boolean hit = foundRank > 0 && foundRank <= topK;
            if (hit) {
                hitCount++;
                reciprocalRankSum += 1.0 / foundRank;
            }
            if (!results.isEmpty()) {
                int correctInTopK = hit ? 1 : 0;
                precisionSum += (double) correctInTopK / Math.min(results.size(), topK);
            }

            details.add(RagEvalResult.EvalDetail.builder()
                    .question(tq.getQuestion())
                    .expectedDocId(tq.getExpectedDocId())
                    .expectedTitle(tq.getExpectedTitle())
                    .expectedSnippet(tq.getExpectedSnippet())
                    .foundRank(foundRank)
                    .hit(hit)
                    .retrievedTitles(retrievedTitles)
                    .retrievedSnippets(retrievedSnippets)
                    .retrievedScores(retrievedScores)
                    .build());

            // 更新实时进度（前端轮询展示第 x/y 题、实时 Recall）
            progress.completedQuestions.incrementAndGet();
            progress.hitCount = hitCount;
            if ((i + 1) % 20 == 0) {
                log.info("[RagEval] Progress: {}/{}", i + 1, testSet.size());
            }
        }

        int total = testSet.size();
        double recall = (double) hitCount / total;
        double mrr = reciprocalRankSum / total;
        double precision = precisionSum / total;

        RagEvalResult result = RagEvalResult.builder()
                .recallAtK(Math.round(recall * 10000.0) / 10000.0)
                .mrr(Math.round(mrr * 10000.0) / 10000.0)
                .precisionAtK(Math.round(precision * 10000.0) / 10000.0)
                .totalQuestions(total)
                .hitCount(hitCount)
                .missCount(total - hitCount)
                .topK(topK)
                .minSim(minSim)
                .useBM25(useBM25)
                .useRerank(useRerank)
                .graphRagEnabled(graphRagEnabled)
                .evaluatedAt(System.currentTimeMillis())
                .comboKey(comboKey(useBM25, useRerank, graphRagEnabled))
                .details(details)
                .build();

        lastResultCache.put(knowledgeBase, result);
        saveResultToDisk(knowledgeBase, result);

        log.info("[RagEval] Done: Recall@{}={}%, MRR={}, Precision@{}={}%, hits={}/{}, bm25={}, rerank={}",
                topK, String.format("%.1f", recall * 100), String.format("%.3f", mrr),
                topK, String.format("%.1f", precision * 100), hitCount, total, useBM25, useRerank);

        return result;
    }

    /**
     * 获取最近一次评估结果
     */
    public RagEvalResult getLastResult(String knowledgeBase) {
        return lastResultCache.get(knowledgeBase);
    }

    // ========================================================================
    //  端到端评估（LLM-as-a-Judge）
    // ========================================================================

    /** 端到端评估采样上限 */
    private static final int MAX_E2E_QUESTIONS = 20;

    /**
     * 提交端到端评估任务：快速校验后立即返回，评估在后台执行（20 题也可能要 10 分钟以上，同步接口必断）。
     */
    public Map<String, Object> startE2EEvaluation(String knowledgeBase, int topK, double minSim,
                                                  boolean useBM25, boolean useRerank,
                                                  String answerProvider, String modelRaw,
                                                  String judgeProvider, String judgeModelRaw,
                                                  boolean graphRagEnabled) {
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("knowledgeBase", knowledgeBase);

        EvaluationProgress running = e2eProgressMap.get(knowledgeBase);
        if (running != null && !"DONE".equals(running.phase) && !"FAILED".equals(running.phase)) {
            ack.put("success", false);
            ack.put("message", "该知识库已有端到端评估在进行中，请等待完成后再试");
            return ack;
        }

        List<RagTestQuestion> testSet = getTestSet(knowledgeBase);
        if (testSet.isEmpty()) {
            ack.put("success", false);
            ack.put("message", "测试集为空，请先生成测试集");
            return ack;
        }

        int total = Math.min(testSet.size(), MAX_E2E_QUESTIONS);
        EvaluationProgress progress = new EvaluationProgress();
        progress.kb = knowledgeBase;
        progress.totalQuestions = total;
        progress.topK = topK;
        progress.minSim = minSim;
        progress.useBM25 = useBM25;
        progress.useRerank = useRerank;
        progress.graphRagEnabled = graphRagEnabled;
        progress.startTs = System.currentTimeMillis();
        progress.message = String.format("开始端到端评估 %d 道题（答案模型=%s，精排=%s）",
                total, modelRaw != null ? modelRaw : "默认", useRerank ? "开" : "关");
        e2eProgressMap.put(knowledgeBase, progress);

        e2eEvaluationExecutor.submit(() -> {
            try {
                RagE2EResult result = runE2EEvaluation(knowledgeBase, topK, minSim, useBM25, useRerank,
                        answerProvider, modelRaw, judgeProvider, judgeModelRaw, graphRagEnabled, progress);
                boolean ok = result != null && result.getTotalQuestions() > 0;
                progress.phase = ok ? "DONE" : "FAILED";
                progress.success = ok;
                progress.resultMessage = ok
                        ? String.format("端到端评估完成：忠实度 %.2f，相关性 %.2f（%d 题）",
                            result.getAvgFaithfulness(), result.getAnswerRelevance(), result.getTotalQuestions())
                        : "端到端评估失败：无可评估题目";
                progress.message = progress.resultMessage;
            } catch (Exception e) {
                log.error("[RagEval-E2E] Failed: kb='{}', {}", knowledgeBase, e.getMessage(), e);
                progress.phase = "FAILED";
                progress.success = false;
                progress.resultMessage = "端到端评估失败：" + e.getMessage();
                progress.message = progress.resultMessage;
            } finally {
                progress.endTs = System.currentTimeMillis();
            }
        });

        log.info("[RagEval-E2E] Submitted: kb='{}', {} questions, answer={}, judge={}, rerank={}",
                knowledgeBase, total, modelRaw, judgeModelRaw, useRerank);

        ack.put("success", true);
        ack.put("started", true);
        ack.put("totalQuestions", total);
        ack.put("message", progress.message);
        return ack;
    }

    /** 查询端到端评估进度（前端轮询用） */
    public Map<String, Object> getE2EEvaluationProgress(String knowledgeBase) {
        Map<String, Object> out = new LinkedHashMap<>();
        EvaluationProgress p = e2eProgressMap.get(knowledgeBase);
        if (p == null) {
            out.put("phase", "IDLE");
            out.put("message", "没有进行中的端到端评估任务");
            return out;
        }
        long elapsed = (p.endTs > 0 ? p.endTs : System.currentTimeMillis()) - p.startTs;
        int completed = p.completedQuestions.get();
        out.put("phase", p.phase);
        out.put("message", p.message);
        out.put("kb", p.kb);
        out.put("totalQuestions", p.totalQuestions);
        out.put("completedQuestions", completed);
        out.put("elapsedMs", elapsed);
        out.put("avgMsPerQuestion", completed > 0 ? elapsed / completed : null);
        out.put("success", p.success);
        out.put("resultMessage", p.resultMessage);
        return out;
    }

    /**
     * 跑端到端评估（后台线程调用）
     * <p>
     * 流程：问题 → 检索 chunk → LLM 生成答案 → LLM 当裁判打分
     * 每题 2 次 LLM 调用，采样最多 20 题以控制耗时。
     */
    public RagE2EResult runE2EEvaluation(String knowledgeBase, int topK, double minSim,
                                         boolean useBM25, boolean useRerank,
                                         String answerProvider, String modelRaw,
                                         String judgeProvider, String judgeModelRaw,
                                         boolean graphRagEnabled, EvaluationProgress progress) {
        final String model = (modelRaw != null && !modelRaw.isEmpty()) ? modelRaw : "qwen3:8b";
        final String aProvider = (answerProvider != null && !answerProvider.isEmpty()) ? answerProvider : "ollama";
        final String jProvider = (judgeProvider != null && !judgeProvider.isEmpty()) ? judgeProvider : aProvider;
        final String jModel = (judgeModelRaw != null && !judgeModelRaw.isEmpty()) ? judgeModelRaw : model;

        List<RagTestQuestion> testSet = getTestSet(knowledgeBase);
        if (testSet.isEmpty()) {
            log.warn("[RagEval-E2E] No test set for kb='{}', run generate first", knowledgeBase);
            return RagE2EResult.builder()
                    .totalQuestions(0).topK(topK).minSim(minSim)
                    .useBM25(useBM25).useRerank(useRerank).model(model)
                    .judgeProvider(jProvider).judgeModel(jModel)
                    .build();
        }

        final List<RagTestQuestion> questions;
        if (testSet.size() > MAX_E2E_QUESTIONS) {
            List<RagTestQuestion> shuffled = new ArrayList<>(testSet);
            Collections.shuffle(shuffled);
            questions = shuffled.subList(0, MAX_E2E_QUESTIONS);
            log.info("[RagEval-E2E] Sampled {}/{} questions", MAX_E2E_QUESTIONS, testSet.size());
        } else {
            questions = testSet;
        }

        log.info("[RagEval-E2E] Running: kb='{}', {} questions, answer={}/{}, judge={}/{}",
                knowledgeBase, questions.size(), aProvider, model, jProvider, jModel);

        List<RagE2EResult.E2EDetail> details = Collections.synchronizedList(new ArrayList<>());

        questions.parallelStream().forEach(tq -> {
            try {
                List<SearchResult> results = doSearch(knowledgeBase, tq.getQuestion(), topK, minSim, useBM25, useRerank, graphRagEnabled);

                String context = buildContextFromResults(results);
                String answer = generateAnswer(tq.getQuestion(), context, aProvider, model);
                double[] scores = judgeAnswer(tq.getQuestion(), answer, context, jProvider, jModel);

                details.add(RagE2EResult.E2EDetail.builder()
                        .question(tq.getQuestion())
                        .generatedAnswer(answer)
                        .faithfulness(scores[0])
                        .answerRelevance(scores[1])
                        .judgeReason(scores.length > 2 ? "" : "")
                        .retrievedCount(results.size())
                        .build());

            } catch (Exception e) {
                log.warn("[RagEval-E2E] Failed for '{}': {}", tq.getQuestion(), e.getMessage());
                details.add(RagE2EResult.E2EDetail.builder()
                        .question(tq.getQuestion())
                        .generatedAnswer("(评估失败)")
                        .faithfulness(0)
                        .answerRelevance(0)
                        .judgeReason(e.getMessage())
                        .retrievedCount(0)
                        .build());
            } finally {
                // 进度计数（前端轮询展示第 x/y 题）
                if (progress != null) progress.completedQuestions.incrementAndGet();
            }
        });

        int total = details.size();
        double avgF = details.stream().mapToDouble(RagE2EResult.E2EDetail::getFaithfulness).average().orElse(0);
        double avgR = details.stream().mapToDouble(RagE2EResult.E2EDetail::getAnswerRelevance).average().orElse(0);

        List<RagE2EResult.E2EDetail> sorted = new ArrayList<>(details);

        RagE2EResult result = RagE2EResult.builder()
                .avgFaithfulness(Math.round(avgF * 100.0) / 100.0)
                .answerRelevance(Math.round(avgR * 100.0) / 100.0)
                .totalQuestions(total)
                .topK(topK)
                .minSim(minSim)
                .useBM25(useBM25)
                .useRerank(useRerank)
                .model(model)
                .judgeProvider(jProvider)
                .judgeModel(jModel)
                .details(sorted)
                .build();

        lastE2EResultCache.put(knowledgeBase, result);
        saveE2EResultToDisk(knowledgeBase, result);

        log.info("[RagEval-E2E] Done: Faithfulness={}%, Relevance={}%, questions={}",
                String.format("%.1f", avgF * 100), String.format("%.1f", avgR * 100), total);

        return result;
    }

    /**
     * 获取最近一次端到端评估结果
     */
    public RagE2EResult getLastE2EResult(String knowledgeBase) {
        return lastE2EResultCache.get(knowledgeBase);
    }

    // ========================================================================
    //  内部方法
    // ========================================================================

    /**
     * 执行检索（Dense only 或 Hybrid Dense+BM25，可选 Rerank 精排）
     * <p>
     * Rerank 模式下：先召回 candidateK 条粗召候选 → reranker 精排 → 取 topK 条
     */
    private List<SearchResult> doSearch(String kb, String query, int topK, double minSim,
                                        boolean useBM25, boolean useRerank, boolean graphRagEnabled) {
        try {
            LlmProperties.RagConfig rag = properties.getRag();

            // GraphRAG 扩词：与聊天链路 RagService.retrieve 同款，用实体卡关联词扩充检索问题
            String searchQuery = query;
            if (graphRagEnabled && graphRagService != null) {
                List<String> keywords = graphRagService.getEnhancedKeywords(kb, query);
                if (!keywords.isEmpty()) {
                    searchQuery = query + " " + String.join(" ", keywords);
                    log.info("[RagEval] GraphRAG enhanced: +{} keywords → '{}'", keywords.size(), searchQuery);
                }
            }

            int searchK = useRerank ? rag.getRerankCandidateK() : topK;
            double searchMinSim = useRerank ? 0.0 : minSim;

            List<SearchResult> dense = knowledgeService.search(kb, searchQuery, searchK, searchMinSim);

            List<SearchResult> candidates;
            if (!useBM25 || bm25Store == null) {
                candidates = dense;
            } else {
                List<SearchResult> bm25 = bm25Store.search(kb, searchQuery, searchK);
                // 与聊天链路统一：使用 RRF 融合（历史实现是「BM25 优先 + 去重」，与线上不一致，已废弃）
                candidates = hybridFusion.fuse(dense, bm25, searchK, rag.getHybridRrfK());
            }

            if (useRerank) {
                return rerankService.rerank(searchQuery, candidates, topK);
            }

            return candidates.size() > topK ? candidates.subList(0, topK) : candidates;
        } catch (Exception e) {
            log.warn("[RagEval] Search failed for '{}': {}", query, e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 旧版合并（BM25 优先 + 按 docId 去重），已由 RRF（HybridFusion）取代。
     * 保留注释说明：历史评估成绩基于此算法，与线上聊天 RRF 不可直接比较。
     */
    /** 生成测试集时的最大重试次数 */
    private static final int MAX_RETRIES = 3;
    /** 重试间隔（毫秒） */
    private static final long RETRY_DELAY_MS = 3000;

    /**
     * 让 LLM 为一个 chunk 生成问题（带重试）
     */
    @SuppressWarnings("unchecked")
    private List<String> generateQuestionsForChunk(KnowledgeDocument doc, int n,
                                                    String provider, String model) {
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                List<String> result = callLlmForQuestions(doc, n, provider, model);
                if (!result.isEmpty()) {
                    return result;
                }
            } catch (Exception e) {
                log.warn("[RagEval] chunk '{}' attempt {}/{} failed: {}",
                        doc.getId(), attempt + 1, MAX_RETRIES + 1, e.getMessage());
            }
            if (attempt < MAX_RETRIES) {
                try {
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        log.warn("[RagEval] chunk '{}' exhausted {} retries, skipping", doc.getId(), MAX_RETRIES + 1);
        return Collections.emptyList();
    }

    /**
     * 单次 LLM 调用生成问题
     */
    @SuppressWarnings("unchecked")
    private List<String> callLlmForQuestions(KnowledgeDocument doc, int n,
                                              String provider, String model) throws Exception {
        String content = doc.getContent();
        if (content == null || content.trim().length() < 20) {
            return Collections.emptyList();
        }

        String snippet = content.length() > 1500 ? content.substring(0, 1500) : content;

        String systemPrompt = "你是一个出题助手。我会给你一段知识库文本，请你基于这段文本生成 "
                + n + " 个不同的提问。\n\n"
                + "要求：\n"
                + "1. 每个问题必须能用这段文本的内容直接回答\n"
                + "2. 不要在问题中提及「文本」「片段」「资料」等词，要像用户真实提问\n"
                + "3. 问题应覆盖这段文本的不同信息点\n"
                + "4. 只输出 JSON 数组格式，不要加 markdown 代码块标记\n\n"
                + "示例输出：\n"
                + "[\"明朝哪个皇帝迁都北京？\", \"永乐帝为什么要迁都？\"]";

        String resp = callLlm(provider, systemPrompt, snippet, model, 0.5, 0);

        return parseQuestions(resp, n);
    }

    /**
     * 解析 LLM 返回的问题列表（容忍 markdown 代码块包裹）
     */
    @SuppressWarnings("unchecked")
    private List<String> parseQuestions(String content, int expectedCount) {
        if (content == null || content.trim().isEmpty()) return Collections.emptyList();

        String cleaned = content.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceAll("^```[a-z]*\\n?", "").replaceAll("\\n?```$", "").trim();
        }

        // 尝试解析为 JSON 数组 ["问题1", "问题2"]
        try {
            List<String> parsed = mapper.readValue(cleaned, new TypeReference<List<String>>() {});
            List<String> filtered = parsed.stream()
                    .filter(q -> q != null && !q.trim().isEmpty() && q.trim().length() <= 200)
                    .limit(expectedCount)
                    .collect(Collectors.toList());
            if (!filtered.isEmpty()) return filtered;
        } catch (Exception ignored) {
        }

        // 尝试解析 JSON 对象数组 [{"question": "...", "question2": "..."}]
        try {
            List<Map<String, Object>> objList = mapper.readValue(cleaned, new TypeReference<List<Map<String, Object>>>() {});
            List<String> extracted = new ArrayList<>();
            for (Map<String, Object> obj : objList) {
                for (Object val : obj.values()) {
                    if (val instanceof String && !((String) val).trim().isEmpty()) {
                        extracted.add(((String) val).trim());
                    }
                }
            }
            if (!extracted.isEmpty()) {
                return extracted.stream().filter(q -> q.length() <= 200).limit(expectedCount).collect(Collectors.toList());
            }
        } catch (Exception ignored) {
        }

        // 尝试解析单个 JSON 对象 {"question": "...", "question2": "..."}
        try {
            Map<String, Object> obj = mapper.readValue(cleaned, new TypeReference<Map<String, Object>>() {});
            List<String> extracted = new ArrayList<>();
            for (Object val : obj.values()) {
                if (val instanceof String && !((String) val).trim().isEmpty()) {
                    extracted.add(((String) val).trim());
                }
            }
            if (!extracted.isEmpty()) {
                return extracted.stream().filter(q -> q.length() <= 200).limit(expectedCount).collect(Collectors.toList());
            }
        } catch (Exception ignored) {
        }

        // 兜底1：正则提取引号中的文本（处理各种畸形格式）
        List<String> regexExtracted = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"([^\"\\\\]{5,200})\"").matcher(cleaned);
        while (m.find() && regexExtracted.size() < expectedCount) {
            String q = m.group(1).trim();
            if (!q.isEmpty()) regexExtracted.add(q);
        }
        if (!regexExtracted.isEmpty()) return regexExtracted;

        // 兜底2：逐行解析
        List<String> lines = new ArrayList<>();
        for (String line : cleaned.split("\n")) {
            String q = line.trim()
                    .replaceAll("^[0-9]+[.、)]\\s*", "")
                    .replaceAll("^[\\-•*]\\s*", "")
                    .replaceAll("^\"|\"$", "");
            if (!q.isEmpty() && q.length() <= 200) {
                lines.add(q);
            }
        }
        return lines.stream().limit(expectedCount).collect(Collectors.toList());
    }

    // ========================================================================
    //  端到端评估辅助方法
    // ========================================================================

    /**
     * 从检索结果构建 context 文本
     */
    private String buildContextFromResults(List<SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return "(未检索到相关内容)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < results.size(); i++) {
            SearchResult r = results.get(i);
            String content = r.getDocument().getContent();
            if (content != null && !content.isBlank()) {
                sb.append("[参考资料 ").append(i + 1).append("]\n")
                        .append(content).append("\n\n");
            }
        }
        return sb.toString();
    }

    /**
     * 让 LLM 基于检索到的 context 生成答案
     */
    @SuppressWarnings("unchecked")
    private String generateAnswer(String question, String context,
                                   String provider, String model) throws Exception {
        String systemPrompt = "你是一个知识库问答助手。请基于以下参考资料回答用户问题。\n"
                + "要求：\n"
                + "1. 只使用参考资料中的信息回答\n"
                + "2. 如果参考资料中没有相关内容，直接回答「知识库中未找到相关内容」\n"
                + "3. 回答简洁明了\n\n"
                + "参考资料：\n" + context;

        return callLlm(provider, systemPrompt, question, model, 0.3, 1000);
    }

    /**
     * 让 LLM 当裁判，对答案打分
     * 返回 [faithfulness, answerRelevance, reason]
     */
    @SuppressWarnings("unchecked")
    private double[] judgeAnswer(String question, String answer, String context,
                                  String provider, String model) throws Exception {
        String systemPrompt = "你是一个严格的评估裁判。请对以下 RAG 回答质量打分。\n\n"
                + "评估两个维度：\n"
                + "1. faithful（忠实度，0-1）：答案能否从参考资料中推导出来？"
                + "答案中有没有参考资料中没有的信息（即编造内容）？完全忠于资料=1.0，有编造=0.0\n"
                + "2. relevant（切题度，0-1）：答案是否回答了用户的问题？"
                + "完全回答了=1.0，跑题=0.0，部分回答=0.5\n\n"
                + "只输出 JSON，不要加 markdown 标记：\n"
                + "{\"faithful\": 0.8, \"relevant\": 0.9}";

        String userContent = "问题：" + question + "\n\n"
                + "参考资料：\n" + context + "\n\n"
                + "答案：" + answer;

        String resp = callLlm(provider, systemPrompt, userContent, model, 0.0, 200);

        double faithful = 0.5;
        double relevant = 0.5;
        try {
            String cleaned = resp.trim();
            if (cleaned.startsWith("```")) {
                cleaned = cleaned.replaceAll("^```[a-z]*\\n?", "").replaceAll("\\n?```$", "").trim();
            }
            Map<String, Object> parsed = mapper.readValue(cleaned, new TypeReference<Map<String, Object>>() {});
            Object f = parsed.get("faithful");
            Object r = parsed.get("relevant");
            if (f instanceof Number) faithful = ((Number) f).doubleValue();
            if (r instanceof Number) relevant = ((Number) r).doubleValue();
        } catch (Exception ignored) {
        }

        return new double[]{faithful, relevant};
    }

    /**
     * 通用 LLM 调用（同步），支持任意 provider，返回 content 文本
     */
    @SuppressWarnings("unchecked")
    private String callLlm(String provider, String systemPrompt, String userContent,
                            String model, double temperature, int maxTokens) throws Exception {
        LlmProperties.ProviderConfig config = properties.getProviders().get(provider);
        if (config == null || config.getBaseUrl() == null) {
            throw new IllegalStateException("Provider '" + provider + "' not configured");
        }

        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey() != null ? config.getApiKey() : "";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", false);
        body.put("temperature", temperature);
        if (maxTokens > 0) body.put("max_tokens", maxTokens);

        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        messages.add(Map.of("role", "user", "content", userContent));
        body.put("messages", messages);

        // Ollama 需要额外注入 num_ctx
        if ("ollama".equals(provider)) {
            LlmProperties.ProviderConfig ollamaCfg = properties.getProviders().get("ollama");
            int numCtx = (ollamaCfg != null && ollamaCfg.getNumCtx() > 0) ? ollamaCfg.getNumCtx() : 32768;
            Map<String, Object> options = new LinkedHashMap<>();
            options.put("num_ctx", numCtx);
            body.put("options", options);
        }

        String jsonBody = mapper.writeValueAsString(body);
        String resp = HttpUtil.createPost(baseUrl + "/chat/completions")
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .body(jsonBody)
                .timeout(120000)
                .execute()
                .body();

        Map<String, Object> respMap = mapper.readValue(resp, Map.class);
        List<Map<String, Object>> choices = (List<Map<String, Object>>) respMap.get("choices");
        if (choices == null || choices.isEmpty()) return "";

        Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
        return (String) message.get("content");
    }

    // ========================================================================
    //  JSON 持久化
    // ========================================================================

    private File getTestSetFile(String knowledgeBase) {
        File dir = new File(EVAL_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sanitizeFileName(knowledgeBase) + "__testset.json");
    }

    private File getResultFile(String knowledgeBase) {
        File dir = new File(EVAL_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sanitizeFileName(knowledgeBase) + "__result.json");
    }

    private File getE2EResultFile(String knowledgeBase) {
        File dir = new File(EVAL_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sanitizeFileName(knowledgeBase) + "__e2e_result.json");
    }

    private List<RagTestQuestion> loadFromDisk(String knowledgeBase) {
        File file = getTestSetFile(knowledgeBase);
        if (!file.exists()) return new ArrayList<>();
        try {
            return mapper.readValue(file, new TypeReference<List<RagTestQuestion>>() {});
        } catch (IOException e) {
            log.warn("[RagEval] Failed to load test set for kb='{}': {}", knowledgeBase, e.getMessage());
            return new ArrayList<>();
        }
    }

    private void saveToDisk(String knowledgeBase, List<RagTestQuestion> testSet) {
        try {
            File file = getTestSetFile(knowledgeBase);
            // 覆盖前备份上一版测试集：误点重新出题时旧卷子还能找回（滚动保留最近 3 份）
            backupWithRotation(file, 3);
            mapper.writerWithDefaultPrettyPrinter().writeValue(file, testSet);
        } catch (IOException e) {
            log.error("[RagEval] Failed to save test set for kb='{}': {}", knowledgeBase, e.getMessage());
        }
    }

    /**
     * 把原文件复制为「原名.bak-时间戳」备份，滚动保留最近 keep 份。
     * 原文件不存在（首次保存）时什么都不做。
     */
    private void backupWithRotation(File file, int keep) {
        if (!file.exists()) return;
        try {
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
            File backup = new File(file.getParentFile(), file.getName() + ".bak-" + ts);
            java.nio.file.Files.copy(file.toPath(), backup.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.info("[RagEval] Backed up {} -> {}", file.getName(), backup.getName());

            File[] olds = file.getParentFile().listFiles(
                    f -> f.getName().startsWith(file.getName() + ".bak-"));
            if (olds != null && olds.length > keep) {
                java.util.Arrays.sort(olds, java.util.Comparator.comparing(File::getName));
                for (int i = 0; i < olds.length - keep; i++) {
                    if (olds[i].delete()) {
                        log.info("[RagEval] Removed old backup {}", olds[i].getName());
                    }
                }
            }
        } catch (IOException e) {
            log.warn("[RagEval] Backup before save failed (save continues): {}", e.getMessage());
        }
    }

    private void saveResultToDisk(String knowledgeBase, RagEvalResult result) {
        try {
            // 兼容旧入口：最后一次结果（/result 不带 combo 时返回）
            mapper.writerWithDefaultPrettyPrinter().writeValue(getResultFile(knowledgeBase), result);
            // 按组合存档：同组合重跑成功后直接覆盖，不同组合互不影响
            if (result.getComboKey() != null) {
                mapper.writerWithDefaultPrettyPrinter()
                        .writeValue(getResultFileByCombo(knowledgeBase, result.getComboKey()), result);
                log.info("[RagEval] Result saved: kb='{}', combo='{}', Recall@{}={}%",
                        knowledgeBase, result.getComboKey(), result.getTopK(),
                        String.format("%.1f", result.getRecallAtK() * 100));
            }
        } catch (IOException e) {
            log.error("[RagEval] Failed to save result for kb='{}': {}", knowledgeBase, e.getMessage());
        }
    }

    /** 组合标识：hybrid/dense + rerank/norerank + graphrag/nograph */
    public static String comboKey(boolean useBM25, boolean useRerank, boolean graphRagEnabled) {
        return (useBM25 ? "hybrid" : "dense")
                + (useRerank ? "-rerank" : "-norerank")
                + (graphRagEnabled ? "-graphrag" : "-nograph");
    }

    /** 列出该知识库所有组合的最新评估摘要（按评估时间倒序） */
    public List<Map<String, Object>> listResults(String knowledgeBase) {
        List<Map<String, Object>> out = new ArrayList<>();
        File dir = new File(EVAL_DIR);
        String prefix = sanitizeFileName(knowledgeBase) + "__result_";
        File[] files = dir.listFiles((d, name) -> name.startsWith(prefix) && name.endsWith(".json"));
        if (files == null) return out;

        for (File f : files) {
            try {
                RagEvalResult r = mapper.readValue(f, RagEvalResult.class);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("comboKey", r.getComboKey());
                m.put("useBM25", r.isUseBM25());
                m.put("useRerank", r.isUseRerank());
                m.put("graphRagEnabled", r.isGraphRagEnabled());
                m.put("recallAtK", r.getRecallAtK());
                m.put("mrr", r.getMrr());
                m.put("precisionAtK", r.getPrecisionAtK());
                m.put("totalQuestions", r.getTotalQuestions());
                m.put("hitCount", r.getHitCount());
                m.put("missCount", r.getMissCount());
                m.put("topK", r.getTopK());
                m.put("evaluatedAt", r.getEvaluatedAt());
                out.add(m);
            } catch (IOException e) {
                log.warn("[RagEval] Failed to read result file '{}': {}", f.getName(), e.getMessage());
            }
        }
        out.sort((a, b) -> Long.compare(
                ((Number) b.getOrDefault("evaluatedAt", 0L)).longValue(),
                ((Number) a.getOrDefault("evaluatedAt", 0L)).longValue()));
        return out;
    }

    /** 按组合读取详细结果（含每题明细，用于查看未命中题） */
    public RagEvalResult getResultByCombo(String knowledgeBase, String comboKey) {
        File f = getResultFileByCombo(knowledgeBase, comboKey);
        if (!f.exists()) return null;
        try {
            return mapper.readValue(f, RagEvalResult.class);
        } catch (IOException e) {
            log.warn("[RagEval] Failed to read combo result '{}': {}", comboKey, e.getMessage());
            return null;
        }
    }

    private File getResultFileByCombo(String knowledgeBase, String comboKey) {
        File dir = new File(EVAL_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sanitizeFileName(knowledgeBase) + "__result_" + comboKey + ".json");
    }

    private void saveE2EResultToDisk(String knowledgeBase, RagE2EResult result) {
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(getE2EResultFile(knowledgeBase), result);
        } catch (IOException e) {
            log.error("[RagEval] Failed to save E2E result for kb='{}': {}", knowledgeBase, e.getMessage());
        }
    }

    private String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]", "_");
    }
}
