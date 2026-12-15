package org.vtrade.llm.service;

import cn.hutool.http.HttpRequest;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.KnowledgeDocument;

import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Qdrant 向量数据库实现
 * <p>
 * Qdrant 是专为向量搜索设计的开源数据库：
 * <ul>
 *   <li>支持 HNSW 索引，百万级向量毫秒检索</li>
 *   <li>数据持久化到磁盘，重启不丢失</li>
 *   <li>支持 payload 元数据过滤</li>
 *   <li>REST API，无需额外 SDK 依赖</li>
 * </ul>
 *
 * <p>部署：Docker 一键启动
 * <pre>
 *   docker run -d --name qdrant -p 6333:6333 -p 6334:6334 \
 *     -v $(pwd)/qdrant_data:/qdrant/storage qdrant/qdrant
 * </pre>
 *
 * <p>启用：配置 <code>vllm.rag.vector-store-type=qdrant</code>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "vllm.rag.vector-store-type", havingValue = "qdrant")
public class QdrantVectorStore implements VectorStore {

    private final LlmProperties properties;
    private final ObjectMapper mapper = new ObjectMapper();

    /** Qdrant 服务地址，如 http://localhost:6333 */
    private String baseUrl;

    /** 向量维度（需与 Embedding 模型输出维度一致） */
    private int vectorSize;

    /** Collection 名称前缀，避免与 Qdrant 其他用途冲突 */
    private static final String COLLECTION_PREFIX = "kb_";

    /** Base64 编码标记（非 ASCII 名称用此前缀标识，使映射可逆） */
    private static final String B64_MARKER = "b64_";

    public QdrantVectorStore(LlmProperties properties) {
        this.properties = properties;
    }

    public String getBaseUrl() {
        if (baseUrl == null) {
            LlmProperties.RagConfig rag = properties.getRag();
            baseUrl = rag != null ? rag.getQdrantUrl() : "http://localhost:6333";
        }
        return baseUrl;
    }

    @PostConstruct
    public void init() {
        LlmProperties.RagConfig rag = properties.getRag();
        this.baseUrl = rag.getQdrantUrl();
        this.vectorSize = rag.getQdrantVectorSize();

        log.info("[QdrantVectorStore] Initializing: url={}, vectorSize={}", baseUrl, vectorSize);

        // 检查 Qdrant 服务是否可用
        try {
            String resp = HttpRequest.get(baseUrl + "/healthz")
                    .timeout(5000)
                    .execute()
                    .body();
            log.info("[QdrantVectorStore] Connected to Qdrant: {}", resp);
        } catch (Exception e) {
            log.error("[QdrantVectorStore] Cannot connect to Qdrant at {}: {}", baseUrl, e.getMessage());
            log.error("[QdrantVectorStore] Please start Qdrant first: docker run -d --name qdrant -p 6333:6333 -v $(pwd)/qdrant_data:/qdrant/storage qdrant/qdrant");
            throw new RuntimeException("Qdrant connection failed: " + e.getMessage(), e);
        }
    }

    // ==================== 写入 ====================

    @Override
    public void add(String knowledgeBase, KnowledgeDocument doc) {
        addBatch(knowledgeBase, Collections.singletonList(doc));
    }

    @Override
    public void addBatch(String knowledgeBase, List<KnowledgeDocument> docs) {
        if (docs == null || docs.isEmpty()) return;

        String collectionName = toCollectionName(knowledgeBase);
        ensureCollection(collectionName);

        // 构建 Qdrant points
        List<Map<String, Object>> points = new ArrayList<>(docs.size());
        for (KnowledgeDocument doc : docs) {
            points.add(buildPoint(knowledgeBase, doc));
        }

        int batchSize = 100;
        try {
            for (int i = 0; i < points.size(); i += batchSize) {
                int end = Math.min(i + batchSize, points.size());
                List<Map<String, Object>> batch = points.subList(i, end);
                String resp = upsertPoints(collectionName, batch);

                @SuppressWarnings("unchecked")
                Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
                String status = (String) respMap.getOrDefault("status", "error");
                if (!"ok".equalsIgnoreCase(status)) {
                    log.error("[QdrantVectorStore] Upsert failed for kb='{}': {}", knowledgeBase, resp);
                    throw new RuntimeException("Qdrant upsert failed: " + resp);
                }
            }

            log.info("[QdrantVectorStore] Added {} chunks to kb='{}' (total: {})",
                    docs.size(), knowledgeBase, getCount(knowledgeBase));

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("[QdrantVectorStore] Upsert error for kb='{}': {}", knowledgeBase, e.getMessage(), e);
            throw new RuntimeException("Qdrant upsert error: " + e.getMessage(), e);
        }
    }

    /**
     * 构建单个 Qdrant point（向量 + payload 元数据）
     */
    private Map<String, Object> buildPoint(String knowledgeBase, KnowledgeDocument doc) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("knowledgeBase", knowledgeBase);
        payload.put("title", doc.getTitle());
        payload.put("content", doc.getContent());
        payload.put("chunkIndex", doc.getChunkIndex());
        payload.put("uploadedAt", doc.getUploadedAt());
        payload.put("embeddingProvider", doc.getEmbeddingProvider());
        payload.put("embeddingModel", doc.getEmbeddingModel());

        Map<String, Object> point = new LinkedHashMap<>();
        point.put("id", doc.getId());                  // Qdrant point ID（UUID 字符串）
        point.put("vector", toDoubleArray(doc.getEmbedding()));
        point.put("payload", payload);
        return point;
    }

    /**
     * 执行 Qdrant upsert 请求（写入/更新 points）
     */
    private String upsertPoints(String collectionName, List<Map<String, Object>> points) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("points", points);
        String jsonBody = mapper.writeValueAsString(body);

        return HttpRequest.put(baseUrl + "/collections/" + collectionName + "/points?wait=true")
                .header("Content-Type", "application/json")
                .body(jsonBody)
                .timeout(30000)
                .execute()
                .body();
    }

    // ==================== 检索 ====================

    @Override
    @SuppressWarnings("unchecked")
    public List<SearchResult> search(String knowledgeBase, float[] queryVector,
                                     int topK, double minSimilarity) {
        String collectionName = resolveCollectionName(knowledgeBase);

        // 检查 collection 是否存在
        if (!collectionExists(collectionName)) {
            log.debug("[QdrantVectorStore] Collection '{}' not found, return empty", collectionName);
            return Collections.emptyList();
        }

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("vector", toDoubleArray(queryVector));
            body.put("limit", topK);
            body.put("score_threshold", minSimilarity);
            body.put("with_payload", true);
            body.put("with_vector", false);

            String jsonBody = mapper.writeValueAsString(body);
            String resp = HttpRequest.post(baseUrl + "/collections/" + collectionName + "/points/search")
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(30000)
                    .execute()
                    .body();

            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});

            String status = (String) respMap.getOrDefault("status", "error");
            if (!"ok".equalsIgnoreCase(status)) {
                log.error("[QdrantVectorStore] Search failed for kb='{}': {}", knowledgeBase, resp);
                return Collections.emptyList();
            }

            List<Map<String, Object>> results = (List<Map<String, Object>>) respMap.get("result");
            if (results == null || results.isEmpty()) {
                return Collections.emptyList();
            }

            List<SearchResult> searchResults = new ArrayList<>();
            for (Map<String, Object> r : results) {
                double score = ((Number) r.getOrDefault("score", 0.0)).doubleValue();
                Map<String, Object> payload = (Map<String, Object>) r.get("payload");
                if (payload == null) continue;

                // point id 在 result 顶层，payload 里不再冗余存
                Object idVal = r.get("id");

                KnowledgeDocument doc = KnowledgeDocument.builder()
                        .id(idVal != null ? idVal.toString() : null)
                        .knowledgeBase(knowledgeBase)
                        .title((String) payload.get("title"))
                        .content((String) payload.get("content"))
                        .chunkIndex(payload.get("chunkIndex") != null
                                ? ((Number) payload.get("chunkIndex")).intValue() : 0)
                        .uploadedAt(payload.get("uploadedAt") != null
                                ? ((Number) payload.get("uploadedAt")).longValue() : null)
                        .embeddingProvider((String) payload.get("embeddingProvider"))
                        .embeddingModel((String) payload.get("embeddingModel"))
                        .build();

                searchResults.add(new SearchResult(doc, score));
            }

            // Qdrant 返回的结果已按 score 降序排列
            log.debug("[QdrantVectorStore] Search kb='{}': found {} results", knowledgeBase, searchResults.size());
            return searchResults;

        } catch (Exception e) {
            log.error("[QdrantVectorStore] Search error for kb='{}': {}", knowledgeBase, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    // ==================== Embedding 模型校验 ====================

    /**
     * 拉取该知识库一条样本 point 的 payload，读出入库时使用的 embedding 模型信息。
     * 用于查询时一致性校验。老数据未记录则字段为 null，由调用方放行。
     */
    @Override
    @SuppressWarnings("unchecked")
    public EmbeddingInfo getEmbeddingInfo(String knowledgeBase) {
        String collectionName = resolveCollectionName(knowledgeBase);
        if (!collectionExists(collectionName)) {
            return null;
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("limit", 1);
            body.put("with_payload", true);
            body.put("with_vector", false);
            String jsonBody = mapper.writeValueAsString(body);

            String resp = HttpRequest.post(baseUrl + "/collections/" + collectionName + "/points/scroll")
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(10000)
                    .execute()
                    .body();

            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            Map<String, Object> result = (Map<String, Object>) respMap.get("result");
            if (result == null) return null;
            List<Map<String, Object>> points = (List<Map<String, Object>>) result.get("points");
            if (points == null || points.isEmpty()) return null;

            Map<String, Object> payload = (Map<String, Object>) points.get(0).get("payload");
            if (payload == null) return null;

            return new EmbeddingInfo(
                    (String) payload.get("embeddingProvider"),
                    (String) payload.get("embeddingModel"));
        } catch (Exception e) {
            log.warn("[QdrantVectorStore] getEmbeddingInfo error for kb='{}': {}", knowledgeBase, e.getMessage());
            return null;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<KnowledgeDocument> getAllDocuments(String knowledgeBase) {
        String collectionName = resolveCollectionName(knowledgeBase);
        if (!collectionExists(collectionName)) {
            return Collections.emptyList();
        }

        List<KnowledgeDocument> all = new ArrayList<>();
        try {
            Object scrollOffset = null;
            while (true) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("limit", 256);
                body.put("with_payload", true);
                body.put("with_vector", false);
                if (scrollOffset != null) {
                    body.put("offset", scrollOffset);
                }
                String jsonBody = mapper.writeValueAsString(body);

                String resp = HttpRequest.post(baseUrl + "/collections/" + collectionName + "/points/scroll")
                        .header("Content-Type", "application/json")
                        .body(jsonBody)
                        .timeout(30000)
                        .execute()
                        .body();

                Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
                String status = (String) respMap.getOrDefault("status", "error");
                if (!"ok".equalsIgnoreCase(status)) {
                    log.error("[QdrantVectorStore] scroll failed for kb='{}': {}", knowledgeBase, resp);
                    break;
                }

                Map<String, Object> result = (Map<String, Object>) respMap.get("result");
                if (result == null) break;

                List<Map<String, Object>> points = (List<Map<String, Object>>) result.get("points");
                if (points == null || points.isEmpty()) break;

                for (Map<String, Object> p : points) {
                    Object idVal = p.get("id");
                    Map<String, Object> payload = (Map<String, Object>) p.get("payload");
                    if (payload == null) continue;

                    all.add(KnowledgeDocument.builder()
                            .id(idVal != null ? idVal.toString() : null)
                            .knowledgeBase(knowledgeBase)
                            .title((String) payload.get("title"))
                            .content((String) payload.get("content"))
                            .chunkIndex(payload.get("chunkIndex") != null
                                    ? ((Number) payload.get("chunkIndex")).intValue() : 0)
                            .uploadedAt(payload.get("uploadedAt") != null
                                    ? ((Number) payload.get("uploadedAt")).longValue() : null)
                            .embeddingProvider((String) payload.get("embeddingProvider"))
                            .embeddingModel((String) payload.get("embeddingModel"))
                            .build());
                }

                scrollOffset = result.get("next_page_offset");
                if (scrollOffset == null) break;
            }

            log.debug("[QdrantVectorStore] getAllDocuments kb='{}': {} chunks", knowledgeBase, all.size());
            return all;

        } catch (Exception e) {
            log.error("[QdrantVectorStore] getAllDocuments error for kb='{}': {}", knowledgeBase, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    // ==================== 管理 ====================

    @Override
    @SuppressWarnings("unchecked")
    public List<String> listKnowledgeBases() {
        try {
            String resp = HttpRequest.get(baseUrl + "/collections")
                    .timeout(10000)
                    .execute()
                    .body();

            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            // Qdrant 返回结构: { "result": { "collections": [ {"name": "..."} ] } }
            Map<String, Object> result = (Map<String, Object>) respMap.get("result");
            if (result == null) return Collections.emptyList();
            List<Map<String, Object>> collections = (List<Map<String, Object>>) result.get("collections");
            if (collections == null) return Collections.emptyList();

            return collections.stream()
                    .map(c -> (String) c.get("name"))
                    .filter(name -> name != null && name.startsWith(COLLECTION_PREFIX))
                    .map(name -> fromCollectionName(name))
                    .collect(Collectors.toList());

        } catch (Exception e) {
            log.error("[QdrantVectorStore] List collections error: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public int getCount(String knowledgeBase) {
        String collectionName = resolveCollectionName(knowledgeBase);
        try {
            String resp = HttpRequest.get(baseUrl + "/collections/" + collectionName)
                    .timeout(10000)
                    .execute()
                    .body();

            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            Map<String, Object> result = (Map<String, Object>) respMap.get("result");
            if (result == null) return 0;

            // Qdrant 返回 points_count/vectors_count/indexed_vectors_count
            // 优先用 points_count（实际点数），fallback 到 vectors_count
            Object count = result.get("points_count");
            if (count == null) count = result.get("vectors_count");
            if (count == null) count = result.get("indexed_vectors_count");
            if (count instanceof Number) {
                return ((Number) count).intValue();
            }
            return 0;
        } catch (Exception e) {
            log.debug("[QdrantVectorStore] Get count error for kb='{}': {}", knowledgeBase, e.getMessage());
            return 0;
        }
    }

    @Override
    public boolean deleteKnowledgeBase(String knowledgeBase) {
        String collectionName = resolveCollectionName(knowledgeBase);
        try {
            String resp = HttpRequest.delete(baseUrl + "/collections/" + collectionName)
                    .timeout(10000)
                    .execute()
                    .body();

            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            // Qdrant 删除不存在的集合时返回 HTTP 200 + {"result":false,"status":"ok"}，
            // 只看 status 会误判成删除成功，所以必须再看 result 为 true。
            Object result = respMap.get("result");
            boolean ok = Boolean.TRUE.equals(result);

            if (ok) {
                log.info("[QdrantVectorStore] Deleted kb='{}' (collection='{}')", knowledgeBase, collectionName);
            } else {
                log.warn("[QdrantVectorStore] Delete not performed: kb='{}', collection='{}', resp={}",
                        knowledgeBase, collectionName, resp);
            }
            return ok;

        } catch (Exception e) {
            log.error("[QdrantVectorStore] Delete collection error for kb='{}': {}", knowledgeBase, e.getMessage());
            return false;
        }
    }

    /**
     * 知识库统计信息
     * <p>
     * 注意：每个 KB 的 count 是独立 HTTP 请求，KB 数量多时会有 N+1 查询。
     * 通常 KB 数量在个位数，影响可忽略。如需优化可考虑 Qdrant 的 batch 接口。
     */
    @Override
    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("type", "qdrant");
        stats.put("url", baseUrl);
        stats.put("vectorSize", vectorSize);

        List<String> kbs = listKnowledgeBases();
        stats.put("totalKbs", kbs.size());

        int totalChunks = 0;
        Map<String, Integer> kbStats = new LinkedHashMap<>();
        Map<String, String> collections = new LinkedHashMap<>();
        for (String kb : kbs) {
            int count = getCount(kb);
            kbStats.put(kb, count);
            collections.put(kb, resolveCollectionName(kb));
            totalChunks += count;
        }
        stats.put("totalChunks", totalChunks);
        stats.put("knowledgeBases", kbStats);
        stats.put("collections", collections);
        return stats;
    }

    // ==================== 内部方法 ====================

    /**
      * 知识库名 → Qdrant entity collection 名（在 chunk collection 基础上追加 _entities）
      */
     public String toEntityCollectionName(String knowledgeBase) {
         return toCollectionName(knowledgeBase) + "_entities";
     }

     /**
      * 知识库名 → Qdrant collection 名
      * <p>
      * Qdrant collection 名称规范：字母、数字、下划线、连字符，不能以数字开头。
      * 中文等非 ASCII 字符会被替换为下划线；为避免不同中文名映射到同一 collection
      * （如 "交易规则" 和 "交易历史" 都会变成 kb______），追加原始 hashCode 后缀。
      */
     /**
     * 知识库名 → Qdrant collection 名（供页面展示与人工核对）
     */
    @Override
    public String getCollectionName(String knowledgeBase) {
        return resolveCollectionName(knowledgeBase);
    }

    /**
     * 展示名 → 真实 collection 名。
     * <p>
     * 页面下拉里的名字是 {@link #fromCollectionName} 反解出来的展示名，
     * 对旧格式数据（中文被替换成下划线再拼 hash）无法反推回真实集合名，
     * 例如展示名 "______" 对应的是 "kb________372323259"。
     * 这里先按当前真实集合列表建一份映射，映射不到再退回按新规则拼接。
     */
    private String resolveCollectionName(String knowledgeBase) {
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return toCollectionName(knowledgeBase);
        }
        // 已经是真实集合名（页面从 stats 拿到后再传回来），直接使用
        if (knowledgeBase.startsWith(COLLECTION_PREFIX)) {
            Map<String, String> real = realCollectionNames();
            if (real.containsKey(knowledgeBase)) {
                return knowledgeBase;
            }
        }
        String mapped = kbToCollection().get(knowledgeBase);
        return mapped != null ? mapped : toCollectionName(knowledgeBase);
    }

    /** 当前 Qdrant 里所有以 kb_ 开头的真实集合名 */
    @SuppressWarnings("unchecked")
    private Map<String, String> realCollectionNames() {
        Map<String, String> names = new LinkedHashMap<>();
        try {
            String resp = HttpRequest.get(baseUrl + "/collections")
                    .timeout(10000)
                    .execute()
                    .body();
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            Map<String, Object> result = (Map<String, Object>) respMap.get("result");
            if (result == null) return names;
            List<Map<String, Object>> collections = (List<Map<String, Object>>) result.get("collections");
            if (collections == null) return names;
            for (Map<String, Object> c : collections) {
                String name = (String) c.get("name");
                if (name != null && name.startsWith(COLLECTION_PREFIX)) {
                    names.put(name, name);
                }
            }
        } catch (Exception e) {
            log.debug("[QdrantVectorStore] realCollectionNames failed: {}", e.getMessage());
        }
        return names;
    }

    /** 展示名 → 真实集合名（同名的多个集合取第一个） */
    private Map<String, String> kbToCollection() {
        Map<String, String> map = new LinkedHashMap<>();
        for (String real : realCollectionNames().keySet()) {
            map.putIfAbsent(fromCollectionName(real), real);
        }
        return map;
    }

    /**
     * 批量校验 chunk id 是否仍然存在。
     * <p>
     * 用 Qdrant 的批量取点接口，一次请求最多 256 个 id。
     * 用途：评估前发现测试集指向的 chunk 已被新数据替换。
     */
    @Override
    public int countExistingIds(String knowledgeBase, Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        String collectionName = resolveCollectionName(knowledgeBase);
        if (!collectionExists(collectionName)) return 0;

        List<String> idList = new ArrayList<>(ids);
        int existing = 0;
        int batchSize = 256;
        for (int i = 0; i < idList.size(); i += batchSize) {
            List<String> batch = idList.subList(i, Math.min(i + batchSize, idList.size()));
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ids", batch);
                body.put("with_payload", false);
                body.put("with_vector", false);
                String resp = HttpRequest.post(baseUrl + "/collections/" + collectionName + "/points")
                        .header("Content-Type", "application/json")
                        .body(mapper.writeValueAsString(body))
                        .timeout(10000)
                        .execute()
                        .body();
                Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
                Object result = respMap.get("result");
                if (result instanceof List) {
                    existing += ((List<?>) result).size();
                }
            } catch (Exception e) {
                log.warn("[QdrantVectorStore] countExistingIds failed for kb='{}': {}", knowledgeBase, e.getMessage());
                return existing;
            }
        }
        return existing;
    }

    private String toCollectionName(String knowledgeBase) {
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return COLLECTION_PREFIX + "default";
        }
        // 仅当纯 ASCII 且只含合法字符（字母/数字/下划线/连字符）时，直接用原名
        // 否则（中文、空格、标点等）→ Base64URL 编码，完全可逆
        if (knowledgeBase.matches("^[a-zA-Z0-9_-]+$")) {
            return COLLECTION_PREFIX + knowledgeBase;
        }
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(knowledgeBase.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return COLLECTION_PREFIX + B64_MARKER + encoded;
    }

    /**
     * Qdrant collection 名 → 展示名（去除前缀和 hash 后缀）
     * <p>
     * 与 {@link #toCollectionName} 互逆：
     * - 纯英文名：kb_RAG → RAG
     * - 中文名（带hash）：kb_RAG____123456789 → RAG____  （去除 _123456789 后缀）
     */
    private String fromCollectionName(String collectionName) {
        if (collectionName == null || !collectionName.startsWith(COLLECTION_PREFIX)) {
            return collectionName;
        }
        String name = collectionName.substring(COLLECTION_PREFIX.length());
        // Base64 编码的名称 → 解码还原
        if (name.startsWith(B64_MARKER)) {
            String encoded = name.substring(B64_MARKER.length());
            try {
                return new String(
                        java.util.Base64.getUrlDecoder().decode(encoded),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                // 解码失败（可能旧数据），退化为去掉 hash 后缀的显示
                return stripHashSuffix(name);
            }
        }
        // 纯 ASCII 名称：兼容旧格式（可能带 hashCode 后缀）
        return stripHashSuffix(name);
    }

    /** 去除旧格式的 hashCode 后缀（最后一个 _数字 部分） */
    private String stripHashSuffix(String name) {
        // 旧格式形如 kb_RAG____123456789，用连续下划线分隔 hash 后缀。
        // 新格式允许库名自带 _数字（如 mingchao_2026），不能误截，因此要求出现 "__" 才处理。
        if (!name.contains("__")) {
            return name;
        }
        int lastUnderscore = name.lastIndexOf('_');
        if (lastUnderscore > 0) {
            String suffix = name.substring(lastUnderscore + 1);
            try {
                Integer.parseInt(suffix);
                return name.substring(0, lastUnderscore);
            } catch (NumberFormatException ignored) {
            }
        }
        return name;
    }

    /**
     * 确保 collection 存在，不存在则创建
     */
    public void ensureCollection(String collectionName) {
        if (collectionExists(collectionName)) {
            return;
        }

        try {
            Map<String, Object> vectors = new LinkedHashMap<>();
            vectors.put("size", vectorSize);
            vectors.put("distance", "Cosine");

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("vectors", vectors);

            String jsonBody = mapper.writeValueAsString(body);
            String resp = HttpRequest.put(baseUrl + "/collections/" + collectionName + "?timeout=60")
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(30000)
                    .execute()
                    .body();

            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            String status = (String) respMap.getOrDefault("status", "error");
            if (!"ok".equalsIgnoreCase(status)) {
                log.error("[QdrantVectorStore] Create collection '{}' failed: {}", collectionName, resp);
                throw new RuntimeException("Qdrant create collection failed: " + resp);
            }

            log.info("[QdrantVectorStore] Created collection '{}' (dim={}, distance=Cosine)",
                    collectionName, vectorSize);

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("[QdrantVectorStore] Create collection error: {}", e.getMessage(), e);
            throw new RuntimeException("Qdrant create collection error: " + e.getMessage(), e);
        }
    }

    /**
     * 检查 collection 是否存在
     */
    private boolean collectionExists(String collectionName) {
        try {
            String resp = HttpRequest.get(baseUrl + "/collections/" + collectionName)
                    .timeout(5000)
                    .execute()
                    .body();

            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, new TypeReference<Map<String, Object>>() {});
            String status = (String) respMap.getOrDefault("status", "error");
            return "ok".equalsIgnoreCase(status);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * float[] → double[]（Qdrant REST API 要求 JSON 数字，double 精度更高）
     */
    private double[] toDoubleArray(float[] floats) {
        double[] doubles = new double[floats.length];
        for (int i = 0; i < floats.length; i++) {
            doubles[i] = floats[i];
        }
        return doubles;
    }
}
