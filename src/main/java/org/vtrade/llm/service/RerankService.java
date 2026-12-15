package org.vtrade.llm.service;

import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.service.VectorStore.SearchResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rerank（重排）服务
 * <p>
 * 调用外部 cross-encoder 模型对向量检索的粗召结果进行精排。
 * 默认对接 HuggingFace TEI 的 /rerank 端点（模型推荐 bge-reranker-v2-m3）。
 * <p>
 * 流程：向量检索召回 N 条 → 本服务把 query + N 条文本送给 reranker
 *   → reranker 对每条 (query, doc) 配对打分 → 按 score 重排 → 取 top K。
 * <p>
 * 与双塔 dense 检索的区别：cross-encoder 把 query 和 doc 拼一起输入模型，
 * 能逐 token 对照，精度显著高于余弦相似度；代价是每次查询都要现算，不能预计算。
 */
@Slf4j
@Service
public class RerankService {

    @Autowired
    private LlmProperties properties;

    /**
     * 送精排的每条候选最大字符数。模型 max_length=512 token（中文约 600-680 字），
     * 超出部分会被模型内部丢弃；600 字为实测无损值（top5 与全量完全一致）。
     * 设为 <=0 表示不截断。
     */
    @org.springframework.beans.factory.annotation.Value("${rag.rerank-max-chars:600}")
    private int rerankMaxChars;

    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 调用 reranker 对候选结果重排。
     *
     * @param query    用户原始查询
     * @param candidates 粗召候选（通常 10-20 条）
     * @param finalK   精排后保留的数量
     * @return 按 reranker 分数降序排列的前 finalK 条；失败时返回原候选前 finalK 条（降级处理）
     */
    public List<SearchResult> rerank(String query, List<SearchResult> candidates, int finalK) {
        if (candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        // 候选只有一条或 finalK >= 候选数，没必要调 reranker
        if (candidates.size() == 1 || finalK >= candidates.size()) {
            return candidates;
        }

        LlmProperties.RagConfig rag = properties.getRag();
        String url = rag.getRerankUrl();
        int timeoutMs = rag.getRerankTimeoutMs();

        try {
            // 1. 构造 TEI /rerank 请求体
            // 每条只送前 rerankMaxChars 字：模型 max_length=512 token，中文约等于 600-680 字，
            // 超出部分模型内部本来就会丢弃；提前在句号处截断，省的是 token 处理时间，不损失精排效果
            //（实测 10 条候选：截 600 字与全量送的 top5 完全一致，截 300 字则明显失真）
            List<String> texts = new ArrayList<>(candidates.size());
            for (SearchResult r : candidates) {
                texts.add(truncateForRerank(r.getDocument().getContent(), rerankMaxChars));
            }

            // 本地 bge-reranker 服务的字段名是 documents（不是 TEI 的 texts），
            // 多余字段会被 FastAPI 忽略，这里只发最小集合。
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("query", query);
            body.put("documents", texts);

            String jsonBody = mapper.writeValueAsString(body);
            long t0 = System.currentTimeMillis();

            // 2. 调用 reranker
            String resp = HttpUtil.createPost(url)
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(timeoutMs)
                    .execute()
                    .body();

            long elapsed = System.currentTimeMillis() - t0;

            // 3. 解析响应，兼容两种格式：
            //    本地 bge-reranker：{"model":..., "results":[{"index":0,"score":0.99}, ...]}
            //    HuggingFace TEI   ：[{"index":0,"score":0.99}, ...]
            List<Map<String, Object>> ranked = parseRanked(resp);

            if (ranked == null || ranked.isEmpty()) {
                log.warn("[Rerank] Empty response from {}, fallback to original order", url);
                return truncate(candidates, finalK);
            }

            // 不依赖服务端顺序，统一按 score 降序，避免不同实现排序方向不一致
            ranked.sort((a, b) -> Double.compare(scoreOf(b), scoreOf(a)));

            // 4. 映射回原 SearchResult
            List<SearchResult> result = new ArrayList<>(Math.min(finalK, ranked.size()));
            int taken = 0;
            for (Map<String, Object> item : ranked) {
                if (taken >= finalK) break;
                int idx = indexOf(item);
                if (idx < 0 || idx >= candidates.size()) continue;
                double score = scoreOf(item);
                if (Double.isNaN(score)) continue;

                // 用 reranker 的 score 覆盖原 similarity，便于上游展示与阈值过滤
                SearchResult original = candidates.get(idx);
                result.add(new SearchResult(original.getDocument(), score));
                taken++;
            }

            log.info("[Rerank] Reranked {} → {} results in {}ms (url={})",
                    candidates.size(), result.size(), elapsed, url);
            return result;

        } catch (Exception e) {
            log.warn("[Rerank] Failed to call reranker at {}: {}. Falling back to original dense order.",
                    url, e.getMessage());
            // 降级：reranker 不可用时不阻塞主流程，按原 dense 相似度排序截断
            List<SearchResult> sorted = new ArrayList<>(candidates);
            sorted.sort(Comparator.comparingDouble(SearchResult::getSimilarity).reversed());
            return truncate(sorted, finalK);
        }
    }

    private List<SearchResult> truncate(List<SearchResult> list, int k) {
        return list.size() <= k ? list : new ArrayList<>(list.subList(0, k));
    }

    /**
     * 解析 rerank 响应，兼容对象包装和顶层数组两种格式。
     */
    private List<Map<String, Object>> parseRanked(String resp) throws Exception {
        List<Map<String, Object>> ranked = new ArrayList<>();
        JsonNode root = mapper.readTree(resp);
        if (root == null) return ranked;

        JsonNode arr;
        if (root.isArray()) {
            arr = root;
        } else if (root.has("results") && root.get("results").isArray()) {
            arr = root.get("results");
        } else {
            log.warn("[Rerank] Unrecognized response shape: {}", resp.length() > 200 ? resp.substring(0, 200) : resp);
            return ranked;
        }

        for (JsonNode n : arr) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", n.path("index").asInt(-1));
            item.put("score", n.path("score").asDouble(Double.NaN));
            ranked.add(item);
        }
        return ranked;
    }

    private int indexOf(Map<String, Object> item) {
        Object v = item.get("index");
        return v instanceof Number ? ((Number) v).intValue() : -1;
    }

    private double scoreOf(Map<String, Object> item) {
        Object v = item.get("score");
        return v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;
    }

    /**
     * 精排输入截断：在 maxChars 附近向前找最近的句末标点（最多回退 100 字），
     * 保证截断点落在完整句子结尾，避免半句话影响相关性判断。
     * 实测：600 字截断与全量送的 top5 完全一致（模型 512 token 上限约等于 680 字）。
     */
    private String truncateForRerank(String text, int maxChars) {
        if (text == null || maxChars <= 0 || text.length() <= maxChars) {
            return text != null ? text : "";
        }
        int floor = Math.max(1, maxChars - 100);
        for (int i = maxChars; i >= floor; i--) {
            char c = text.charAt(i - 1);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') {
                return text.substring(0, i);
            }
        }
        return text.substring(0, maxChars);
    }
}
