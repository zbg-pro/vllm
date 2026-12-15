package org.vtrade.llm.service;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.EmbeddingResponse;
import org.vtrade.llm.model.GraphEntity;
import org.vtrade.llm.model.KnowledgeDocument;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * GraphRAG 简化版服务
 * <p>
 * 三阶段流程：
 * <ol>
 *   <li>实体抽取 — 遍历 chunk，LLM 提取人物/事件/地点 + 生成描述</li>
 *   <li>实体合并 — 按名称去重，合并来源 chunk</li>
 *   <li>查询增强 — 匹配问题中的实体，用描述扩展检索关键词</li>
 * </ol>
 * <p>
 * 实体表以 JSON 文件持久化到 data/graph-data/ 目录。
 */
@Slf4j
@Service
public class GraphRagService {

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired(required = false)
    private QdrantVectorStore qdrantVectorStore;

    @Autowired
    private LlmProperties properties;

    private static final String GRAPH_DIR = "data/graph-data";
    private static final int MAX_SAMPLE_CHUNKS = 100;
    private static final int MAX_RETRIES = 2;
    private static final long RETRY_DELAY_MS = 3000;

    /** 抽取并发数：单块仅约 10 秒、超时 300 秒，即使 Ollama 串行排队成本也可忽略；
     * Ollama 侧设 OLLAMA_NUM_PARALLEL>=2 时可真并行，本机 16GB 跑 4B 模型可调至 3-4 */
    @org.springframework.beans.factory.annotation.Value("${rag.graphrag.extraction-concurrency:2}")
    private int extractionConcurrency;

    /** 扩词优化：只取相似度最高的前 N 个实体（searchEntities 按分数降序返回） */
    @org.springframework.beans.factory.annotation.Value("${rag.graphrag.enhance-max-entities:2}")
    private int enhanceMaxEntities;

    /** 扩词优化：每个实体最多贡献几个关联词 */
    @org.springframework.beans.factory.annotation.Value("${rag.graphrag.enhance-max-keywords-per-entity:2}")
    private int enhanceMaxKeywordsPerEntity;

    /** 扩词优化：问题超过该长度就不扩词（本身信息足够，扩词反而引入噪声） */
    @org.springframework.beans.factory.annotation.Value("${rag.graphrag.enhance-max-question-length:30}")
    private int enhanceMaxQuestionLength;

    /** 单次 LLM 抽取超时（毫秒）：慢机器/换页状态下单块可能要 2-3 分钟，默认给足 5 分钟 */
    @org.springframework.beans.factory.annotation.Value("${rag.graphrag.llm-timeout-ms:300000}")
    private long llmTimeoutMs;

    /** 内存缓存：kb → 实体列表 */
    private final Map<String, List<GraphEntity>> entityCache = new ConcurrentHashMap<>();

    /**
     * 提示词里出现过的示例词，4B/8B 小模型会直接照抄当实体输出。
     * 命中的一律丢弃：抽取时丢、读接口时也过滤，保证老数据不用重抽也干净。
     */
    private static final Set<String> PROMPT_ARTIFACTS = Set.of(
            "打包流程", "TLS 校验", "实体名", "一句话描述", "关键词1", "关键词2");

    /** 是否是提示词示例污染出来的假实体 */
    public static boolean isPromptArtifact(String name) {
        return name != null && PROMPT_ARTIFACTS.contains(name.trim());
    }

    // ========================================================================
    //  实体抽取（阶段 1 + 阶段 2）
    // ========================================================================

    /**
     * 提取知识库实体（阶段 1 + 2 合并：抽取时同时生成描述）
     * <p>
     * 返回结构化报告：success / message / totalEntities / 三类计数 / failedChunks / totalChunks。
     * 前置校验 Ollama 可用性；抽取结果为空时视为失败，不覆盖已有实体卡。
     */
    // ===== 异步抽取：任务提交 + 进度查询（HTTP 不再阻塞十几分钟）=====

    /** 抽取进度快照，Controller 以 JSON 返回给前端轮询展示 */
    public static class ExtractionProgress {
        /** RUNNING 逐块抽取 / MERGING 合并同名实体 / INDEXING 写入向量库 / DONE / FAILED */
        public volatile String phase = "RUNNING";
        public volatile String message = "";
        public String kb;
        public String model;
        /** 知识库 chunk 总数（采样前的规模） */
        public int totalDocs;
        /** 本次实际抽取的块数（采样后） */
        public int totalChunks;
        public final AtomicInteger completedChunks = new AtomicInteger();
        public final AtomicInteger failedChunks = new AtomicInteger();
        /** 当前累计抽取到的实体数（实时） */
        public volatile int entityCount;
        public long startTs;
        public volatile long endTs;
        public volatile boolean success;
        public volatile String resultMessage;
    }

    /** 每个知识库一份进度；终态保留供前端最后一次拉取 */
    private final Map<String, ExtractionProgress> progressMap = new ConcurrentHashMap<>();

    /** 单线程执行器：同一时间只跑一个抽取任务 */
    private final java.util.concurrent.ExecutorService extractionExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "graphrag-extract");
                t.setDaemon(true);
                return t;
            });

    /**
     * 提交抽取任务：快速校验后立即返回，抽取在后台线程执行，
     * 前端用 GET /progress?kb= 每 2 秒轮询进度。
     */
    public Map<String, Object> startExtraction(String knowledgeBase, String modelRaw) {
        // 默认 gemma3:4b：实测本机 Ollama 0.40 下 qwen3:4b 不守 JSON 格式（复述任务、0 实体），gemma3:4b 15 秒出 10 实体
        final String model = (modelRaw != null && !modelRaw.isEmpty()) ? modelRaw : "gemma3:4b";
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("knowledgeBase", knowledgeBase);

        ExtractionProgress existing = progressMap.get(knowledgeBase);
        if (existing != null && !"DONE".equals(existing.phase) && !"FAILED".equals(existing.phase)) {
            ack.put("success", false);
            ack.put("message", "该知识库已有抽取任务在进行中，请等待完成后再试");
            return ack;
        }

        // 同步快速校验：失败立即返回，前端不进入轮询
        String ollamaProblem = checkOllama();
        if (ollamaProblem != null) {
            log.warn("[GraphRAG] Extract aborted: kb='{}', {}", knowledgeBase, ollamaProblem);
            ack.put("success", false);
            ack.put("message", "抽取中止：" + ollamaProblem);
            return ack;
        }

        // 冒烟测试：真实调一次模型，提前拦住模型文件损坏等逐块重试无法恢复的问题
        String smokeProblem = smokeTestModel(model);
        if (smokeProblem != null) {
            log.warn("[GraphRAG] Extract aborted (smoke test): kb='{}', model='{}', {}",
                    knowledgeBase, model, smokeProblem);
            ack.put("success", false);
            ack.put("message", smokeProblem);
            return ack;
        }

        List<KnowledgeDocument> allDocs = vectorStore.getAllDocuments(knowledgeBase);
        if (allDocs.isEmpty()) {
            log.warn("[GraphRAG] No documents in kb='{}'", knowledgeBase);
            ack.put("success", false);
            ack.put("message", "知识库为空或不存在，请先上传文档");
            return ack;
        }

        List<KnowledgeDocument> docs = allDocs;
        boolean sampled = false;
        if (allDocs.size() > MAX_SAMPLE_CHUNKS) {
            Collections.shuffle(allDocs);
            docs = allDocs.subList(0, MAX_SAMPLE_CHUNKS);
            sampled = true;
            log.info("[GraphRAG] Sampled {}/{} chunks", MAX_SAMPLE_CHUNKS, allDocs.size());
        }

        final ExtractionProgress progress = new ExtractionProgress();
        progress.kb = knowledgeBase;
        progress.model = model;
        progress.totalDocs = allDocs.size();
        progress.totalChunks = docs.size();
        progress.startTs = System.currentTimeMillis();
        progress.message = sampled
                ? String.format("已从 %d 个块中采样 %d 块，AI 开始逐块抽取实体", allDocs.size(), docs.size())
                : String.format("AI 开始逐块抽取 %d 个块的实体", docs.size());
        progressMap.put(knowledgeBase, progress);

        final List<KnowledgeDocument> taskDocs = new ArrayList<>(docs);
        final boolean sampledFinal = sampled;
        extractionExecutor.submit(() -> runExtraction(knowledgeBase, model, taskDocs, progress, sampledFinal));

        log.info("[GraphRAG] Extract submitted: kb='{}', {} chunks{}, model={}, concurrency={}, llmTimeout={}ms",
                knowledgeBase, docs.size(), sampled ? " [sampled]" : "", model, extractionConcurrency, llmTimeoutMs);

        ack.put("success", true);
        ack.put("started", true);
        ack.put("totalDocs", allDocs.size());
        ack.put("totalChunks", docs.size());
        ack.put("model", model);
        ack.put("message", progress.message);
        return ack;
    }

    /** 查询抽取进度（前端轮询用），无任务时 phase=IDLE */
    public Map<String, Object> getProgress(String knowledgeBase) {
        Map<String, Object> out = new LinkedHashMap<>();
        ExtractionProgress p = progressMap.get(knowledgeBase);
        if (p == null) {
            out.put("phase", "IDLE");
            out.put("message", "没有进行中的抽取任务");
            return out;
        }
        out.put("phase", p.phase);
        out.put("message", p.message);
        out.put("kb", p.kb);
        out.put("model", p.model);
        out.put("totalDocs", p.totalDocs);
        out.put("totalChunks", p.totalChunks);
        out.put("completedChunks", p.completedChunks.get());
        out.put("failedChunks", p.failedChunks.get());
        out.put("entityCount", p.entityCount);
        out.put("elapsedMs", (p.endTs > 0 ? p.endTs : System.currentTimeMillis()) - p.startTs);
        out.put("success", p.success);
        out.put("resultMessage", p.resultMessage);
        return out;
    }

    /** 后台执行：逐块抽取 → 合并同名实体 → 写入向量库；全程更新 progress 供前端展示 */
    private void runExtraction(String knowledgeBase, String model, List<KnowledgeDocument> docs,
                               ExtractionProgress progress, boolean sampled) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("knowledgeBase", knowledgeBase);

        Map<String, GraphEntity> entityMap = Collections.synchronizedMap(new LinkedHashMap<>());

        // 固定小并发线程池：parallelStream 的并发数随 CPU 核数走，
        // 同时十几个请求打本地 Ollama 会排队超时（Read timed out），这里限制为配置值
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(Math.max(1, extractionConcurrency));
        try {
            java.util.List<java.util.concurrent.CompletableFuture<Void>> futures = docs.stream()
                    .map(doc -> java.util.concurrent.CompletableFuture.runAsync(() -> {
                        try {
                            List<GraphEntity> entities = extractFromChunk(doc, model);
                            for (GraphEntity e : entities) {
                                String key = e.getName().toLowerCase();
                                entityMap.compute(key, (k, existing) -> {
                                    if (existing == null) {
                                        e.getSourceDocIds().add(doc.getId());
                                        return e;
                                    }
                                    existing.getSourceDocIds().add(doc.getId());
                                    if (existing.getDescription() == null || existing.getDescription().isBlank()) {
                                        existing.setDescription(e.getDescription());
                                    }
                                    return existing;
                                });
                            }
                        } catch (Exception e) {
                            progress.failedChunks.incrementAndGet();
                            log.warn("[GraphRAG] chunk '{}' failed: {}", doc.getId(), e.getMessage());
                        } finally {
                            // 进度更新：前端 2 秒轮询一次，展示第 x/y 块、剩余、实时实体数
                            progress.completedChunks.incrementAndGet();
                            progress.entityCount = entityMap.size();
                        }
                    }, pool))
                    .collect(Collectors.toList());
            java.util.concurrent.CompletableFuture.allOf(
                    futures.toArray(new java.util.concurrent.CompletableFuture[0])).join();
        } finally {
            pool.shutdown();
        }

        List<GraphEntity> entities = new ArrayList<>(entityMap.values());
        for (int i = 0; i < entities.size(); i++) {
            entities.get(i).setKnowledgeBase(knowledgeBase);
        }

        for (GraphEntity e : entities) {
            // 优先用 LLM 生成的关联词；没给时退回按描述机械切词
            if (e.getRelatedKeywords() == null || e.getRelatedKeywords().isEmpty()) {
                if (e.getDescription() != null && !e.getDescription().isBlank()) {
                    e.setRelatedKeywords(extractKeywords(e.getDescription()));
                }
            }
        }

        report.put("totalChunks", docs.size());
        report.put("failedChunks", progress.failedChunks.get());

        // 合并阶段提示
        progress.phase = "MERGING";
        progress.message = "逐块抽取完成，正在合并同名实体";

        // 结果为空一律视为失败：不向 Qdrant 建集合、不覆盖磁盘上的旧卡
        if (entities.isEmpty()) {
            List<GraphEntity> existing = getEntities(knowledgeBase);
            String msg;
            if (progress.failedChunks.get() > 0) {
                msg = String.format("抽取失败：%d 个块中 %d 块调用大模型失败（多为 Ollama 中途不可用），得到 0 个实体。",
                        docs.size(), progress.failedChunks.get());
            } else {
                msg = String.format(
                        "抽取完成但得到 0 个实体：%d 个块里没有抽出可用实体（六类：人物/组织/事件/时间/地点/概念，技术文档需含明确术语、功能名才有的抽）。",
                        docs.size());
            }
            if (!existing.isEmpty()) {
                msg += " 已保留原有实体卡 " + existing.size() + " 个。";
            }
            log.warn("[GraphRAG] Extract produced 0 entities for kb='{}' (failedChunks={}/{}), old cards kept",
                    knowledgeBase, progress.failedChunks.get(), docs.size());
            progress.phase = "FAILED";
            progress.success = false;
            progress.resultMessage = msg;
            progress.endTs = System.currentTimeMillis();
            return;
        }

        progress.phase = "INDEXING";
        progress.message = String.format("正在把 %d 个实体写入向量库（写入后聊天检索增强才生效）", entities.size());
        indexEntitiesToQdrant(knowledgeBase, entities);

        entityCache.put(knowledgeBase, entities);
        saveToDisk(knowledgeBase, entities);

        // 六类统计一次算完，向后兼容保留 person/event/place 三个 key
        Map<GraphEntity.Type, Long> typeCounts = entities.stream()
                .collect(Collectors.groupingBy(GraphEntity::getType, Collectors.counting()));
        long personCount = typeCounts.getOrDefault(GraphEntity.Type.PERSON, 0L);
        long orgCount = typeCounts.getOrDefault(GraphEntity.Type.ORGANIZATION, 0L);
        long eventCount = typeCounts.getOrDefault(GraphEntity.Type.EVENT, 0L);
        long timeCount = typeCounts.getOrDefault(GraphEntity.Type.TIME, 0L);
        long placeCount = typeCounts.getOrDefault(GraphEntity.Type.PLACE, 0L);
        long conceptCount = typeCounts.getOrDefault(GraphEntity.Type.CONCEPT, 0L);

        log.info("[GraphRAG] Done: kb='{}', {} entities (人物={}, 组织={}, 事件={}, 时间={}, 地点={}, 概念={}), failedChunks={}/{}",
                knowledgeBase, entities.size(), personCount, orgCount, eventCount,
                timeCount, placeCount, conceptCount, progress.failedChunks.get(), docs.size());

        String doneMsg = String.format(
                "抽取完成：%d 个实体（人物 %d、组织 %d、事件 %d、时间 %d、地点 %d、概念 %d），失败块 %d/%d",
                entities.size(), personCount, orgCount, eventCount, timeCount, placeCount,
                conceptCount, progress.failedChunks.get(), docs.size());

        report.put("success", true);
        report.put("message", doneMsg);
        report.put("totalEntities", entities.size());
        report.put("personCount", personCount);
        report.put("organizationCount", orgCount);
        report.put("eventCount", eventCount);
        report.put("timeCount", timeCount);
        report.put("placeCount", placeCount);
        report.put("conceptCount", conceptCount);

        progress.phase = "DONE";
        progress.success = true;
        progress.resultMessage = doneMsg;
        progress.message = doneMsg;
        progress.endTs = System.currentTimeMillis();
    }

    /** 检查本地 Ollama 是否可用，返回 null 表示可用，否则返回给用户看的原因 */
    private String checkOllama() {
        LlmProperties.ProviderConfig cfg = properties.getProviders().get("ollama");
        if (cfg == null || cfg.getBaseUrl() == null) {
            return "未配置 ollama provider，无法调用本地大模型";
        }
        try {
            // baseUrl 可能带 /v1 后缀（OpenAI 兼容层），/api/tags 在根路径下
            String root = cfg.getBaseUrl().replaceAll("/v1/?$", "");
            String resp = HttpUtil.createGet(root + "/api/tags")
                    .timeout(5000)
                    .execute()
                    .body();
            if (resp == null || !resp.contains("models")) {
                return "Ollama 无正常响应（" + root + "/api/tags）";
            }
            return null;
        } catch (Exception e) {
            return "本地 Ollama 不可达（" + cfg.getBaseUrl() + "），请先启动 ollama serve 再抽取";
        }
    }

    /**
     * 抽取前冒烟测试：真实调用一次目标模型（限 5 个 token，约 1 秒）。
     * 提前暴露模型文件损坏（如 gemma3:4b blob 不完整时 Ollama 返回 500）这类
     * 逐块重试无法恢复的问题，避免 100 块空转。
     */
    private String smokeTestModel(String model) {
        LlmProperties.ProviderConfig cfg = properties.getProviders().get("ollama");
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("stream", false);
            body.put("max_tokens", 5);
            body.put("messages", List.of(Map.of("role", "user", "content", "hi /no_think")));
            String resp = cn.hutool.http.HttpRequest.post(cfg.getBaseUrl() + "/chat/completions")
                    .header("Authorization", "Bearer " + (cfg.getApiKey() != null ? cfg.getApiKey() : ""))
                    .header("Content-Type", "application/json")
                    .body(mapper.writeValueAsString(body))
                    .timeout(60000)
                    .execute()
                    .body();
            Map<String, Object> respMap = mapper.readValue(resp, Map.class);
            if (respMap.containsKey("error")) {
                return String.format(
                        "模型 '%s' 加载失败（文件可能损坏或不完整）。请在终端执行 `ollama pull %s` 重新拉取，或改用其他已安装模型。错误详情：%s",
                        model, model, truncate(String.valueOf(respMap.get("error")), 180));
            }
            if (respMap.get("choices") == null) {
                return "模型 '" + model + "' 响应异常，缺少 choices：" + truncate(resp, 180);
            }
            return null;
        } catch (Exception e) {
            return "模型 '" + model + "' 试连失败：" + e.getMessage();
        }
    }

    /**
     * 获取实体列表（从缓存或磁盘加载）
     */
    public List<GraphEntity> getEntities(String knowledgeBase) {
        List<GraphEntity> all = entityCache.computeIfAbsent(knowledgeBase, this::loadFromDisk);
        // 过滤提示词污染出来的假实体（历史数据里已经存进去了，读取时挡掉）
        return all.stream()
                .filter(e -> !isPromptArtifact(e.getName()))
                .collect(java.util.stream.Collectors.toList());
    }

    /**
     * 清空实体表
     */
    public void clearEntities(String knowledgeBase) {
        entityCache.remove(knowledgeBase);
        File file = getEntityFile(knowledgeBase);
        if (file.exists()) file.delete();
        clearEntityIndex(knowledgeBase);
        log.info("[GraphRAG] Cleared entities for kb='{}'", knowledgeBase);
    }

    /**
     * 删除知识库时联动清理：内存缓存、磁盘实体卡、Qdrant 实体集合。
     * 由 KnowledgeService.deleteKnowledgeBase 调用，避免残留指向已删除块的实体卡。
     */
    public void cleanupForKnowledgeBase(String knowledgeBase) {
        entityCache.remove(knowledgeBase);
        File file = getEntityFile(knowledgeBase);
        if (file.exists() && file.delete()) {
            log.info("[GraphRAG] Removed entity cards file for deleted kb='{}'", knowledgeBase);
        }
        clearEntityIndex(knowledgeBase);
    }

    /**
     * 删除单个实体
     */
    public boolean deleteEntity(String knowledgeBase, String entityId) {
        List<GraphEntity> entities = getEntities(knowledgeBase);
        boolean removed = entities.removeIf(e -> e.getId().equals(entityId));
        if (removed) {
            saveToDisk(knowledgeBase, entities);
            deleteEntityFromIndex(knowledgeBase, entityId);
        }
        return removed;
    }

    // ========================================================================
    //  查询增强（阶段 3）
    // ========================================================================

    /**
     * 查询增强：语义匹配问题中的实体，返回增强关键词
     *
     * @return {matchedEntities, enhancedKeywords}
     */
    public Map<String, Object> enhanceQuery(String knowledgeBase, String question) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("question", question);

        // 优化 1：长问题本身信息已足够，扩词反而稀释原查询、引入噪声
        //（实测：166 题评估中 GraphRAG 开 = 84.3%，关 = 87.3%，扩词过度是主因）
        if (question != null && question.length() > enhanceMaxQuestionLength) {
            log.info("[GraphRAG] Enhance skipped: question length {} > {}",
                    question.length(), enhanceMaxQuestionLength);
            result.put("matchedEntities", Collections.emptyList());
            result.put("enhancedKeywords", Collections.emptyList());
            return result;
        }

        List<GraphEntity> allMatched = searchEntities(knowledgeBase, question);
        // 优化 2：只取相似度最高的前 N 个实体，避免边缘实体把不相关词带进查询
        List<GraphEntity> matched = allMatched.stream()
                .limit(Math.max(1, enhanceMaxEntities))
                .collect(Collectors.toList());

        Set<String> keywords = new LinkedHashSet<>();
        for (GraphEntity entity : matched) {
            keywords.add(entity.getName());
            if (entity.getRelatedKeywords() != null) {
                // 优化 3：每个实体只取前 K 个关联词，控制扩词总量
                entity.getRelatedKeywords().stream()
                        .filter(k -> k != null && !k.isBlank())
                        .limit(Math.max(1, enhanceMaxKeywordsPerEntity))
                        .forEach(keywords::add);
            }
        }

        result.put("matchedEntities", matched.stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", e.getName());
            m.put("type", e.getType().toString());
            m.put("description", e.getDescription());
            return m;
        }).collect(Collectors.toList()));
        result.put("enhancedKeywords", new ArrayList<>(keywords));
        return result;
    }

    /**
     * 获取增强关键词（供检索流程调用）
     */
    public List<String> getEnhancedKeywords(String knowledgeBase, String question) {
        Map<String, Object> result = enhanceQuery(knowledgeBase, question);
        @SuppressWarnings("unchecked")
        List<String> keywords = (List<String>) result.get("enhancedKeywords");
        return keywords != null ? keywords : Collections.emptyList();
    }

    // ========================================================================
    //  实体向量化与 Qdrant 存储
    // ========================================================================

    /**
     * 将实体索引到 Qdrant 独立 collection（kb_{kb}_entities）
     */
    private void indexEntitiesToQdrant(String knowledgeBase, List<GraphEntity> entities) {
        if (qdrantVectorStore == null || entities.isEmpty()) {
            return;
        }

        try {
            List<String> texts = new ArrayList<>(entities.size());
            for (GraphEntity e : entities) {
                String text = (e.getDescription() != null && !e.getDescription().isBlank())
                        ? e.getName() + " " + e.getDescription()
                        : e.getName();
                texts.add(text);
            }

            EmbeddingResponse embResp = embeddingService.embedBatch(texts,
                    properties.getRag().getDefaultEmbeddingProvider(),
                    properties.getRag().getDefaultEmbeddingModel());
            if (embResp.getError() != null || embResp.getEmbeddings() == null) {
                log.warn("[GraphRAG] Entity embedding failed for kb='{}': {}",
                        knowledgeBase, embResp.getError() != null ? embResp.getError().getMessage() : "null");
                return;
            }

            List<float[]> vectors = embResp.getEmbeddings();
            for (int i = 0; i < entities.size() && i < vectors.size(); i++) {
                entities.get(i).setEmbedding(vectors.get(i));
            }

            String entityCollection = qdrantVectorStore.toEntityCollectionName(knowledgeBase);

            List<Map<String, Object>> points = new ArrayList<>(entities.size());
            for (GraphEntity e : entities) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("name", e.getName());
                payload.put("type", e.getType().toString());
                payload.put("description", e.getDescription());
                payload.put("relatedKeywords", e.getRelatedKeywords());
                payload.put("knowledgeBase", e.getKnowledgeBase());

                Map<String, Object> point = new LinkedHashMap<>();
                point.put("id", e.getId());
                point.put("vector", toDoubleArray(e.getEmbedding()));
                point.put("payload", payload);
                points.add(point);
            }

            // 写入前先删旧实体集合再重建：实体 id 每轮随机新生成，直接 upsert 覆盖不到旧点，
            // 会在向量库里残留「幽灵实体」（页面看不见、检索却能命中），新旧两代混杂污染回答。
            // 放在 embedding 成功之后执行，避免嵌入失败时白删旧卡。
            clearEntityIndex(knowledgeBase);
            qdrantVectorStore.ensureCollection(entityCollection);

            String resp = upsertPoints(entityCollection, points);
            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            // Qdrant 顶层 status 是字符串 "ok"；失败时是对象 {"status":{"error":"..."}}，强转会抛 ClassCastException 把真实错误吞掉
            Object statusObj = respMap.get("status");
            boolean ok = statusObj instanceof String && "ok".equalsIgnoreCase((String) statusObj);
            if (!ok) {
                log.error("[GraphRAG] Entity upsert failed for kb='{}': {}", knowledgeBase, resp);
            } else {
                Object resultObj = respMap.get("result");
                Object opStatus = resultObj instanceof Map ? ((Map<?, ?>) resultObj).get("status") : null;
                log.info("[GraphRAG] Indexed {} entities to collection '{}' (operation={})",
                        entities.size(), entityCollection, opStatus);
            }

        } catch (Exception e) {
            log.error("[GraphRAG] Entity indexing failed for kb='{}': {}", knowledgeBase, e.getMessage(), e);
        }
    }

    /**
     * 在实体 collection 中语义检索
     */
    private List<GraphEntity> searchEntities(String knowledgeBase, String question) {
        if (qdrantVectorStore == null) {
            return Collections.emptyList();
        }

        String entityCollection = qdrantVectorStore.toEntityCollectionName(knowledgeBase);
        // 集合不存在说明还没建卡（或卡被清空），直接跳过增强，不再让 Qdrant 的 404 走异常路径
        if (!entityCollectionExists(entityCollection)) {
            log.info("[GraphRAG] Entity collection '{}' not found for kb='{}', enhancement skipped (build entity cards first)",
                    entityCollection, knowledgeBase);
            return Collections.emptyList();
        }

        try {
            EmbeddingResponse embResp = embeddingService.embed(
                    question,
                    properties.getRag().getDefaultEmbeddingProvider(),
                    properties.getRag().getDefaultEmbeddingModel());
            if (embResp.getError() != null || embResp.getEmbeddings() == null
                    || embResp.getEmbeddings().isEmpty()) {
                return Collections.emptyList();
            }

            float[] queryVector = embResp.getEmbeddings().get(0);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("vector", toDoubleArray(queryVector));
            body.put("limit", 10);
            body.put("score_threshold", 0.6);
            body.put("with_payload", true);
            body.put("with_vector", false);

            String jsonBody = mapper.writeValueAsString(body);
            String resp = HttpUtil.createPost(qdrantVectorStore.getBaseUrl()
                    + "/collections/" + entityCollection + "/points/search")
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(30000)
                    .execute()
                    .body();

            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            // status 可能是字符串 "ok"，404 时是对象 {"error":...}，不能强转 String
            Object statusObj = respMap.get("status");
            boolean ok = statusObj instanceof String && "ok".equalsIgnoreCase((String) statusObj);
            if (!ok) {
                log.warn("[GraphRAG] Entity search returned non-ok status for '{}': {}", entityCollection, resp);
                return Collections.emptyList();
            }

            List<Map<String, Object>> results = (List<Map<String, Object>>) respMap.get("result");
            if (results == null || results.isEmpty()) {
                return Collections.emptyList();
            }

            List<GraphEntity> matched = new ArrayList<>();
            for (Map<String, Object> r : results) {
                Map<String, Object> payload = (Map<String, Object>) r.get("payload");
                if (payload == null) continue;

                GraphEntity entity = GraphEntity.builder()
                        .id(r.get("id") != null ? r.get("id").toString() : null)
                        .name(payload.get("name") != null ? payload.get("name").toString() : null)
                        .type(parseType(payload.get("type") != null ? payload.get("type").toString() : null))
                        .description(payload.get("description") != null ? payload.get("description").toString() : null)
                        .knowledgeBase(payload.get("knowledgeBase") != null ? payload.get("knowledgeBase").toString() : null)
                        .build();

                Object keywordsObj = payload.get("relatedKeywords");
                if (keywordsObj instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<String> kws = (List<String>) keywordsObj;
                    entity.setRelatedKeywords(new ArrayList<>(kws));
                }

                matched.add(entity);
            }

            log.info("[GraphRAG] Entity match: kb='{}', question='{}', matched {}/10 entities (keywords will be appended)",
                    knowledgeBase, truncate(question, 40), matched.size());
            return matched;

        } catch (Exception e) {
            log.warn("[GraphRAG] Entity search failed for kb='{}': {}", knowledgeBase, e.getMessage());
            return Collections.emptyList();
        }
    }

    /** 实体集合是否存在（不存在说明还没建卡或卡已被清空） */
    private boolean entityCollectionExists(String collectionName) {
        try {
            String resp = HttpUtil.createGet(qdrantVectorStore.getBaseUrl() + "/collections/" + collectionName)
                    .header("Content-Type", "application/json")
                    .timeout(5000)
                    .execute()
                    .body();
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            return respMap.get("result") != null;
        } catch (Exception e) {
            return false;
        }
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private void clearEntityIndex(String knowledgeBase) {
        if (qdrantVectorStore == null) return;
        try {
            String entityCollection = qdrantVectorStore.toEntityCollectionName(knowledgeBase);
            if (!entityCollectionExists(entityCollection)) {
                log.info("[GraphRAG] Entity index '{}' not found, nothing to clear for kb='{}'",
                        entityCollection, knowledgeBase);
                return;
            }
            // 真删除集合：Qdrant 返回 {"result":true,"status":"ok"}，以 result 为准
            String resp = cn.hutool.http.HttpRequest
                    .delete(qdrantVectorStore.getBaseUrl() + "/collections/" + entityCollection)
                    .timeout(10000)
                    .execute()
                    .body();
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            boolean deleted = Boolean.TRUE.equals(respMap.get("result"));
            if (deleted) {
                log.info("[GraphRAG] Entity index '{}' deleted for kb='{}'", entityCollection, knowledgeBase);
            } else {
                log.warn("[GraphRAG] Entity index delete not performed for '{}': {}", entityCollection, resp);
            }
        } catch (Exception e) {
            log.warn("[GraphRAG] Clear entity index failed for kb='{}': {}", knowledgeBase, e.getMessage());
        }
    }

    private void deleteEntityFromIndex(String knowledgeBase, String entityId) {
        if (qdrantVectorStore == null || entityId == null) return;
        try {
            String entityCollection = qdrantVectorStore.toEntityCollectionName(knowledgeBase);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("points", List.of(Map.of("id", entityId)));
            String jsonBody = mapper.writeValueAsString(body);
            String resp = HttpUtil.createPost(qdrantVectorStore.getBaseUrl()
                    + "/collections/" + entityCollection + "/points/delete?wait=true")
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(10000)
                    .execute()
                    .body();
            log.info("[GraphRAG] Deleted entity {} from index for kb='{}'", entityId, knowledgeBase);
        } catch (Exception e) {
            log.warn("[GraphRAG] Delete entity from index failed for kb='{}', id={}: {}",
                    knowledgeBase, entityId, e.getMessage());
        }
    }

    // ========================================================================
    //  内部方法
    // ========================================================================

    private List<String> extractKeywords(String description) {
        List<String> keywords = new ArrayList<>();
        for (String word : description.split("[，,。.、；;！!？?\\s]+")) {
            String trimmed = word.trim();
            if (trimmed.length() >= 2 && trimmed.length() <= 10) {
                keywords.add(trimmed);
            }
        }
        return keywords;
    }

    /**
     * 从单个 chunk 抽取实体（带重试）
     * <p>
     * LLM 正常返回但认为该块没有实体时直接返回空（内容决定，不是故障，不重试）；
     * 调用异常重试耗尽后抛出，由上层统计失败块数。
     */
    private List<GraphEntity> extractFromChunk(KnowledgeDocument doc, String model) {
        Exception last = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                return callLlmForEntities(doc, model);
            } catch (Exception e) {
                last = e;
                log.warn("[GraphRAG] chunk '{}' attempt {}/{} failed: {}",
                        doc.getId(), attempt + 1, MAX_RETRIES + 1, e.getMessage());
            }
            if (attempt < MAX_RETRIES) {
                try { Thread.sleep(RETRY_DELAY_MS); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt(); break;
                }
            }
        }
        throw new IllegalStateException("LLM call failed after " + (MAX_RETRIES + 1)
                + " attempts: " + (last != null ? last.getMessage() : "unknown"));
    }

    /**
     * 单次 LLM 调用：抽取实体 + 生成描述
     */
    @SuppressWarnings("unchecked")
    private List<GraphEntity> callLlmForEntities(KnowledgeDocument doc, String model) throws Exception {
        LlmProperties.ProviderConfig ollamaConfig = properties.getProviders().get("ollama");
        if (ollamaConfig == null || ollamaConfig.getBaseUrl() == null) {
            throw new IllegalStateException("Ollama not configured");
        }

        String baseUrl = ollamaConfig.getBaseUrl();
        String apiKey = ollamaConfig.getApiKey() != null ? ollamaConfig.getApiKey() : "";

        String content = doc.getContent();
        if (content == null || content.trim().length() < 20) return Collections.emptyList();
        String snippet = content.length() > 1500 ? content.substring(0, 1500) : content;

        String systemPrompt = "你是一个知识图谱实体抽取助手。请从以下文本中提取实体，分为六类：\n"
                + "PERSON(人物)、ORGANIZATION(组织/机构/势力)、EVENT(事件)、TIME(年份/时期/日期)、PLACE(地点)、CONCEPT(概念/术语/功能名/组件名)。\n\n"
                + "要求：\n"
                + "1. 每个实体附带一句话描述（基于文本内容，不超过50字）\n"
                + "2. 每个实体给出 2-4 个相关的检索关键词 keywords（短语或词，别人提问时可能用到的说法）\n"
                + "3. 实体名称用规范名称（如「朱棣」而非「他」「皇帝」）\n"
                + "4. 只提取文本中明确出现的实体，不要推测；技术类文档重点提取功能名、组件名、流程名作为 CONCEPT\n"
                + "5. 最多提取 10 个最重要的实体（优先覆盖不同类型），防止输出过长被截断\n"
                + "6. 只输出 JSON 数组，不要加 markdown 标记，不要输出任何思考或解释\n"
                + "7. 下面的格式里 name/description/keywords 都只是字段占位符，"
                + "绝对不能原样输出「实体名」「一句话描述」这类占位文字，也不要输出与本文无关的实体\n\n"
                + "输出格式：[{\"name\":\"实体名\",\"type\":\"PERSON\",\"description\":\"一句话描述\",\"keywords\":[\"关键词1\"]}]";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", false);
        body.put("temperature", 0.3);
        // 限制输出长度：10 个实体约需 800 token，1000 留足余量；思考型模型不拦的话思考内容会把生成时间拖到几分钟
        body.put("max_tokens", 1000);

        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        // /no_think 是 qwen3 系列的软开关：跳过思考直接作答，其他模型会忽略它
        messages.add(Map.of("role", "user", "content", snippet + "\n/no_think"));
        body.put("messages", messages);

        String jsonBody = mapper.writeValueAsString(body);
        cn.hutool.http.HttpResponse httpResponse = HttpUtil.createPost(baseUrl + "/chat/completions")
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .body(jsonBody)
                .timeout((int) llmTimeoutMs)
                .execute();
        String resp = httpResponse.body();
        // 非 200（如模型文件损坏时 Ollama 返回 500）必须抛异常走重试与失败统计，
        // 否则错误 JSON 里没有 choices，会被下游当成「该块无实体」静默吞掉
        if (httpResponse.getStatus() != 200) {
            throw new IllegalStateException("LLM HTTP " + httpResponse.getStatus()
                    + ": " + truncate(resp, 200));
        }

        Map<String, Object> respMap = mapper.readValue(resp, Map.class);
        List<Map<String, Object>> choices = (List<Map<String, Object>>) respMap.get("choices");
        if (choices == null || choices.isEmpty()) return Collections.emptyList();

        Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
        String content0 = (String) message.get("content");

        return parseEntities(content0, doc.getId());
    }

    /**
     * 解析 LLM 返回的实体列表
     */
    @SuppressWarnings("unchecked")
    private List<GraphEntity> parseEntities(String content, String docId) {
        if (content == null || content.trim().isEmpty()) return Collections.emptyList();

        String cleaned = content.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceAll("^```[a-z]*\\n?", "").replaceAll("\\n?```$", "").trim();
        }

        try {
            List<Map<String, Object>> parsed = mapper.readValue(cleaned,
                    new TypeReference<List<Map<String, Object>>>() {});

            List<GraphEntity> entities = new ArrayList<>();
            for (Map<String, Object> obj : parsed) {
                GraphEntity e = toEntity(obj, docId);
                if (e != null) entities.add(e);
            }
            return entities;
        } catch (Exception e) {
            // 整体 JSON 损坏（4B 模型偶发漏括号 / 输出被截断）：逐个抢救完整实体对象，
            // 坏一个丢一个，好的保留，避免整块实体全部丢失
            List<GraphEntity> salvaged = salvageEntities(cleaned, docId);
            if (!salvaged.isEmpty()) {
                log.info("[GraphRAG] Chunk '{}' JSON broken ({}), salvaged {}/{} entities",
                        docId, e.getMessage().length() > 60
                                ? e.getMessage().substring(0, 60) : e.getMessage(),
                        salvaged.size(), salvaged.size() + countBrokenObjects(cleaned));
                return salvaged;
            }
            // 全部无法抢救才告警：带上输出片段，避免「模型输出异常」被误判成「无实体」
            log.warn("[GraphRAG] Parse entities failed for chunk '{}': {}, output head: {}",
                    docId, e.getMessage(), truncate(content, 200));
        }

        return Collections.emptyList();
    }

    /** 残片抢救：正则逐个提取顶层实体对象（实体对象内部无嵌套 {}），单个解析失败只丢单个 */
    private List<GraphEntity> salvageEntities(String cleaned, String docId) {
        List<GraphEntity> salvaged = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{[^{}]*\\}").matcher(cleaned);
        while (m.find()) {
            try {
                Map<String, Object> obj = mapper.readValue(m.group(),
                        new TypeReference<Map<String, Object>>() {});
                GraphEntity e = toEntity(obj, docId);
                if (e != null) salvaged.add(e);
            } catch (Exception ignored) {
                // 单个实体语法坏（如 keywords 漏 ]），丢弃，不影响其他
            }
        }
        return salvaged;
    }

    /** 统计残片中对象总数（用于日志展示救回比例） */
    private int countBrokenObjects(String cleaned) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{[^{}]*\\}").matcher(cleaned);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    /** 单个实体对象转 GraphEntity；name 缺失或超长返回 null */
    private GraphEntity toEntity(Map<String, Object> obj, String docId) {
        String name = obj.get("name") instanceof String ? (String) obj.get("name") : null;
        if (name == null || name.trim().isEmpty() || name.length() > 30) return null;
        if (isPromptArtifact(name)) return null;

        String typeStr = obj.get("type") instanceof String ? (String) obj.get("type") : "PERSON";
        GraphEntity.Type type = parseType(typeStr);

        String desc = obj.get("description") instanceof String
                ? (String) obj.get("description") : "";

        // LLM 生成的关联关键词：别人提问时可能用到的说法，直接用于查询增强
        List<String> kws = new ArrayList<>();
        Object kwObj = obj.get("keywords");
        if (kwObj instanceof List) {
            for (Object o : (List<?>) kwObj) {
                if (o instanceof String && !((String) o).isBlank()) {
                    kws.add(((String) o).trim());
                }
            }
        }

        return GraphEntity.builder()
                .name(name.trim())
                .type(type)
                .description(desc.trim())
                .relatedKeywords(kws)
                .sourceDocIds(new ArrayList<>(List.of(docId)))
                .build();
    }

    private GraphEntity.Type parseType(String typeStr) {
        if (typeStr == null) return GraphEntity.Type.PERSON;
        String upper = typeStr.toUpperCase().trim();
        if (upper.contains("ORG") || typeStr.contains("组织") || typeStr.contains("机构") || typeStr.contains("势力")) return GraphEntity.Type.ORGANIZATION;
        if (upper.contains("TIME") || typeStr.contains("时间") || typeStr.contains("年份") || typeStr.contains("时期")) return GraphEntity.Type.TIME;
        if (upper.contains("CONCEPT") || typeStr.contains("概念") || typeStr.contains("术语") || typeStr.contains("功能") || typeStr.contains("组件")) return GraphEntity.Type.CONCEPT;
        if (upper.contains("EVENT") || typeStr.contains("事件") || typeStr.contains("事")) return GraphEntity.Type.EVENT;
        if (upper.contains("PLACE") || typeStr.contains("地点") || typeStr.contains("位置") || typeStr.contains("地")) return GraphEntity.Type.PLACE;
        return GraphEntity.Type.PERSON;
    }

    // ========================================================================
    //  JSON 持久化
    // ========================================================================

    private File getEntityFile(String knowledgeBase) {
        File dir = new File(GRAPH_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sanitizeFileName(knowledgeBase) + "__entities.json");
    }

    private List<GraphEntity> loadFromDisk(String knowledgeBase) {
        File file = getEntityFile(knowledgeBase);
        if (!file.exists()) return new ArrayList<>();
        try {
            return mapper.readValue(file, new TypeReference<List<GraphEntity>>() {});
        } catch (IOException e) {
            log.warn("[GraphRAG] Failed to load entities: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    private void saveToDisk(String knowledgeBase, List<GraphEntity> entities) {
        try {
            File file = getEntityFile(knowledgeBase);
            // 覆盖前备份上一版：重跑误操作时还能找回旧卡（滚动保留最近 3 份）
            backupWithRotation(file, 3);
            mapper.writerWithDefaultPrettyPrinter().writeValue(file, entities);
        } catch (IOException e) {
            log.error("[GraphRAG] Failed to save entities: {}", e.getMessage());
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
            log.info("[GraphRAG] Backed up {} -> {}", file.getName(), backup.getName());

            // 滚动清理：同名前缀的备份按文件名（时间戳）排序，删掉最旧的，只留 keep 份
            File[] olds = file.getParentFile().listFiles(
                    f -> f.getName().startsWith(file.getName() + ".bak-"));
            if (olds != null && olds.length > keep) {
                java.util.Arrays.sort(olds, java.util.Comparator.comparing(File::getName));
                for (int i = 0; i < olds.length - keep; i++) {
                    if (olds[i].delete()) {
                        log.info("[GraphRAG] Removed old backup {}", olds[i].getName());
                    }
                }
            }
        } catch (IOException e) {
            log.warn("[GraphRAG] Backup before save failed (save continues): {}", e.getMessage());
        }
    }

    private String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]", "_");
    }

    private double[] toDoubleArray(float[] floats) {
        double[] doubles = new double[floats.length];
        for (int i = 0; i < floats.length; i++) {
            doubles[i] = floats[i];
        }
        return doubles;
    }

    private String upsertPoints(String collectionName, List<Map<String, Object>> points) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("points", points);
        String jsonBody = mapper.writeValueAsString(body);

        // Qdrant 写入点必须用 PUT：POST /collections/{c}/points 是“批量更新已有点”，
        // 要求 body 带 ids，这里传 points 会被拒（missing field `ids`），导致实体一条都进不去。
        return HttpRequest.put(qdrantVectorStore.getBaseUrl() + "/collections/" + collectionName + "/points?wait=true")
                .header("Content-Type", "application/json")
                .body(jsonBody)
                .timeout(30000)
                .execute()
                .body();
    }
}
