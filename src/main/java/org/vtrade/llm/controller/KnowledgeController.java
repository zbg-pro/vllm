package org.vtrade.llm.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.*;
import org.vtrade.llm.model.KnowledgeDocument;
import org.vtrade.llm.service.KnowledgeService;
import org.vtrade.llm.service.VectorStore;
import reactor.core.publisher.Mono;

import java.util.*;

/**
 * 知识库管理 API
 *
 * <p>接口列表：
 * POST   /api/v1/knowledge/upload   — 上传文本到知识库
 * GET    /api/v1/knowledge/search   — 语义检索知识库
 * GET    /api/v1/knowledge/list     — 列出所有知识库
 * DELETE /api/v1/knowledge/{name}   — 删除知识库
 * GET    /api/v1/knowledge/stats    — 知识库统计
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {

    @Autowired
    private KnowledgeService knowledgeService;

    @Autowired
    private VectorStore vectorStore;

    // ==================== 文档上传 ====================

    /** 文件上传最大支持 50MB */
    private static final long MAX_FILE_SIZE = 50 * 1024 * 1024;

    /**
     * 上传文本文档到知识库
     *
     * <pre>
     * POST /api/v1/knowledge/upload
     * {
     *   "knowledgeBase": "trading-rules",
     *   "title": "交易规则说明",
     *   "content": "本文档描述了平台交易规则...\n\n第二条..."
     * }
     * </pre>
     */
    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestBody Map<String, String> req) {
        String knowledgeBase = req.get("knowledgeBase");
        String title = req.getOrDefault("title", "未命名文档");
        String content = req.get("content");
        String embeddingProvider = req.getOrDefault("embeddingProvider", null);
        String embeddingModel = req.getOrDefault("embeddingModel", null);

        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("knowledgeBase 不能为空");
        }
        if (content == null || content.isEmpty()) {
            return error("content 不能为空");
        }

        try {
            List<KnowledgeDocument> docs = knowledgeService.upload(
                    knowledgeBase, title, content, embeddingProvider, embeddingModel);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true);
            result.put("knowledgeBase", knowledgeBase);
            result.put("collectionName", vectorStore.getCollectionName(knowledgeBase));
            result.put("title", title);
            result.put("chunks", docs.size());
            result.put("totalChunks", vectorStore.getCount(knowledgeBase));
            result.put("chunkIds", docs.stream().map(KnowledgeDocument::getId).toArray());
            return result;

        } catch (Exception e) {
            log.error("[Knowledge] Upload failed: {}", e.getMessage(), e);
            return error("上传失败: " + e.getMessage());
        }
    }

    /**
     * 上传文件到知识库（multipart/form-data）
     * <p>
     * 支持 PDF / Word(.doc/.docx) / HTML / TXT / Markdown
     * <p>
     * 注意：WebFlux 使用 FilePart（非 MultipartFile），文件内容通过 DataBuffer 流读取。
     *
     * <pre>
     * POST /api/v1/knowledge/upload-file
     * Content-Type: multipart/form-data
     * - file: 文件
     * - knowledgeBase: 知识库名称
     * - title: 文档标题（可选，默认取文件名）
     * - embeddingProvider: embedding 提供商（可选）
     * - embeddingModel: embedding 模型（可选）
     * </pre>
     */
    @PostMapping("/upload-file")
    public Mono<Map<String, Object>> uploadFile(
            @RequestPart("file") FilePart file,
            @RequestPart("knowledgeBase") String knowledgeBase,
            @RequestPart(value = "title", required = false) String title,
            @RequestPart(value = "embeddingProvider", required = false) String embeddingProvider,
            @RequestPart(value = "embeddingModel", required = false) String embeddingModel) {

        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return Mono.just(error("knowledgeBase 不能为空"));
        }
        if (file == null) {
            return Mono.just(error("文件不能为空"));
        }

        String fileName = file.filename();
        String docTitle = (title != null && !title.isEmpty()) ? title : fileName;

        // 读取 FilePart 内容为 byte[]（WebFlux 响应式方式）
        return DataBufferUtils.join(file.content())
                .map(dataBuffer -> {
                    byte[] fileData = new byte[dataBuffer.readableByteCount()];
                    dataBuffer.read(fileData);
                    DataBufferUtils.release(dataBuffer);

                    if (fileData.length > MAX_FILE_SIZE) {
                        return errorWithSize(fileData.length);
                    }

                    try {
                        List<KnowledgeDocument> docs = knowledgeService.uploadFile(
                                knowledgeBase, fileName, fileData,
                                embeddingProvider, embeddingModel);

                        Map<String, Object> result = new LinkedHashMap<>();
                        result.put("success", true);
                        result.put("knowledgeBase", knowledgeBase);
                        result.put("collectionName", vectorStore.getCollectionName(knowledgeBase));
                        result.put("title", docTitle);
                        result.put("fileName", fileName);
                        result.put("fileSize", fileData.length);
                        result.put("chunks", docs.size());
                        result.put("totalChunks", vectorStore.getCount(knowledgeBase));
                        return result;

                    } catch (Exception e) {
                        log.error("[Knowledge] File upload failed: {}", e.getMessage(), e);
                        return error("文件上传失败: " + e.getMessage());
                    }
                })
                .onErrorResume(e -> {
                    log.error("[Knowledge] File read failed: {}", e.getMessage(), e);
                    return Mono.just(error("文件读取失败: " + e.getMessage()));
                });
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> errorWithSize(long bytes) {
        return error("文件过大，最大支持 50MB，当前: " + (bytes / 1024 / 1024) + "MB");
    }

    // ==================== 知识库检索 ====================

    /**
     * 语义检索知识库
     *
     * <pre>
     * GET /api/v1/knowledge/search?kb=trading-rules&q=如何设置止损&topK=3&minSim=0.3
     * </pre>
     */
    @GetMapping("/search")
    public Map<String, Object> search(
            @RequestParam("kb") String knowledgeBase,
            @RequestParam("q") String query,
            @RequestParam(defaultValue = "5") int topK,
            @RequestParam(defaultValue = "0.3") double minSimilarity,
            @RequestParam(required = false) String embeddingProvider,
            @RequestParam(required = false) String embeddingModel) {

        if (query == null || query.isEmpty()) {
            return error("查询参数 q 不能为空");
        }

        try {
            List<VectorStore.SearchResult> results = knowledgeService.search(
                    knowledgeBase, query, topK, minSimilarity, embeddingProvider, embeddingModel);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("knowledgeBase", knowledgeBase);
            result.put("query", query);
            result.put("totalResults", results.size());

            // 检索为空时附带可用知识库清单，帮助调用方（LLM/前端）自我纠正
            if (results.isEmpty()) {
                result.put("availableKnowledgeBases", knowledgeService.listKnowledgeBases());
                result.put("hint", "知识库不存在或未匹配到内容，请检查 knowledgeBase 名称。可用列表见 availableKnowledgeBases");
            }

            List<Map<String, Object>> items = new ArrayList<>();
            for (VectorStore.SearchResult r : results) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", r.getDocument().getId());
                item.put("title", r.getDocument().getTitle());
                item.put("content", r.getDocument().getContent());
                item.put("similarity", Math.round(r.getSimilarity() * 10000.0) / 10000.0);
                item.put("chunkIndex", r.getDocument().getChunkIndex());
                items.add(item);
            }
            result.put("results", items);
            return result;

        } catch (Exception e) {
            log.error("[Knowledge] Search failed: {}", e.getMessage(), e);
            return error("检索失败: " + e.getMessage());
        }
    }

    // ==================== 管理接口 ====================

    /**
     * 列出所有知识库
     */
    @GetMapping("/list")
    public Map<String, Object> list() {
        List<String> kbs = knowledgeService.listKnowledgeBases();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("knowledgeBases", kbs);
        result.put("count", kbs.size());
        return result;
    }

    /**
     * 删除知识库
     */
    @DeleteMapping("/{name}")
    public Map<String, Object> delete(@PathVariable String name) {
        boolean deleted = knowledgeService.deleteKnowledgeBase(name);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", deleted);
        result.put("knowledgeBase", name);
        if (!deleted) {
            result.put("message", "知识库不存在");
        }
        return result;
    }

    /**
     * 知识库统计
     */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return knowledgeService.stats();
    }

    private Map<String, Object> error(String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("success", false);
        err.put("error", message);
        return err;
    }
}
