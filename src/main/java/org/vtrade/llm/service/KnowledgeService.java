package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.EmbeddingResponse;
import org.vtrade.llm.model.KnowledgeDocument;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 知识库管理服务
 * <p>
 * 负责文档上传、文本分块、向量化、知识库检索。
 * <p>
 * 分块策略：
 * 1. 先按段落（双换行）拆分
 * 2. 超过 maxChunkSize 的段落再按句子拆分
 * 3. 相邻分块保留 overlapSize 字符的重叠
 */
@Slf4j
@Service
public class KnowledgeService {

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private LlmProperties properties;

    @Autowired
    private DocumentParserService documentParserService;

    @Autowired
    private GraphRagService graphRagService;

    @Autowired(required = false)
    private BM25Store bm25Store;

    /** 每块最大字符数（从配置读取，默认 1200 ≈ 800 token） */
    private int getMaxChunkSize() {
        int size = properties.getRag().getChunkSize();
        return size > 0 ? size : 1200;
    }

    /** 重叠字符数（从配置读取，默认 200） */
    private int getOverlapSize() {
        int size = properties.getRag().getChunkOverlap();
        return size >= 0 ? size : 200;
    }

    // ==================== 文档上传 ====================

    /**
     * 上传文本到知识库
     *
     * @param knowledgeBase 知识库名称
     * @param title         文档标题
     * @param content       文档原始文本
     * @return 生成的分块列表
     */
    public List<KnowledgeDocument> upload(String knowledgeBase, String title, String content) {
        return upload(knowledgeBase, title, content, null, null);
    }

    /**
     * 上传文本到知识库（指定 embedding 提供商和模型）
     *
     * @param embeddingProvider embedding 提供商（null 则用默认）
     * @param embeddingModel    embedding 模型（null 则用默认）
     */
    public List<KnowledgeDocument> upload(String knowledgeBase, String title, String content,
                                           String embeddingProvider, String embeddingModel) {
        // 1. 分块
        List<String> chunks = chunkText(content);
        log.info("[Knowledge] Split '{}' into {} chunks (embedding={}/{})",
                title, chunks.size(), embeddingProvider, embeddingModel);

        // 2. 向量化
        EmbeddingResponse embResp = embeddingService.embedBatch(chunks, embeddingProvider, embeddingModel);
        if (embResp.getError() != null) {
            log.error("[Knowledge] Embedding failed: {}", embResp.getError().getMessage());
            throw new RuntimeException("向量化失败: " + embResp.getError().getMessage());
        }
        List<float[]> vectors = embResp.getEmbeddings();

        // 2.1 确认实际使用的 embedding 提供商/模型（null 走默认），用于回填到 doc
        LlmProperties.RagConfig rag = properties.getRag();
        String actualProvider = (embeddingProvider != null && !embeddingProvider.isEmpty())
                ? embeddingProvider.toLowerCase() : rag.getDefaultEmbeddingProvider();
        String actualModel = (embeddingModel != null && !embeddingModel.isEmpty())
                ? embeddingModel : rag.getDefaultEmbeddingModel();

        // 3. 构建文档对象
        long now = System.currentTimeMillis();
        List<KnowledgeDocument> docs = new ArrayList<>();
        for (int i = 0; i < chunks.size() && i < vectors.size(); i++) {
            KnowledgeDocument doc = KnowledgeDocument.builder()
                    .knowledgeBase(knowledgeBase)
                    .title(title)
                    .content(chunks.get(i))
                    .embedding(vectors.get(i))
                    .chunkIndex(i)
                    .uploadedAt(now)
                    .embeddingProvider(actualProvider)
                    .embeddingModel(actualModel)
                    .build();
            docs.add(doc);
        }

        // 4. 存入向量库
        vectorStore.addBatch(knowledgeBase, docs);

        // 5. 同时写入 BM25 索引（Lucene + HanLP）
        if (bm25Store != null) {
            try {
                bm25Store.addBatch(knowledgeBase, docs);
            } catch (Exception e) {
                log.warn("[Knowledge] BM25 index write failed for kb='{}': {}", knowledgeBase, e.getMessage());
            }
        }

        log.info("[Knowledge] Uploaded '{}' to kb='{}': {} chunks, {} tokens",
                title, knowledgeBase, docs.size(), embResp.getTotalTokens());

        return docs;
    }

    /**
     * 上传文件到知识库（先解析为纯文本，再走分块+向量化流程）
     *
     * @param knowledgeBase     知识库名称
     * @param fileName          文件名（用于格式检测和日志）
     * @param fileData          文件二进制内容
     * @param embeddingProvider embedding 提供商（null 则用默认）
     * @param embeddingModel    embedding 模型（null 则用默认）
     * @return 生成的分块列表
     */
    public List<KnowledgeDocument> uploadFile(String knowledgeBase, String fileName, byte[] fileData,
                                               String embeddingProvider, String embeddingModel) {
        // 1. 解析文件为纯文本
        String content = documentParserService.parse(fileData, fileName);
        log.info("[Knowledge] File '{}' parsed to {} chars", fileName, content.length());

        // 2. 复用文本上传流程
        return upload(knowledgeBase, fileName, content, embeddingProvider, embeddingModel);
    }

    // ==================== 知识库检索 ====================

    /**
     * 在知识库中搜索
     *
     * @param knowledgeBase 知识库名称
     * @param query         查询文本
     * @param topK          返回数量
     * @param minSimilarity 最低相似度
     * @return 检索结果，按相似度降序
     */
    public List<VectorStore.SearchResult> search(String knowledgeBase, String query,
                                                  int topK, double minSimilarity) {
        return search(knowledgeBase, query, topK, minSimilarity, null, null);
    }

    /**
     * 在知识库中搜索（指定 embedding 提供商和模型）
     */
    public List<VectorStore.SearchResult> search(String knowledgeBase, String query,
                                                  int topK, double minSimilarity,
                                                  String embeddingProvider, String embeddingModel) {
        // 0. 模糊匹配：解析出真实的知识库名（处理"明朝那些事儿" → "明朝那些事"等情况）
        String resolvedKb = resolveKnowledgeBase(knowledgeBase);
        if (resolvedKb == null) {
            log.warn("[Knowledge] Knowledge base not found: '{}'. Available: {}",
                    knowledgeBase, vectorStore.listKnowledgeBases());
            return Collections.emptyList();
        }
        if (!resolvedKb.equals(knowledgeBase)) {
            log.info("[Knowledge] Resolved kb: '{}' → '{}'", knowledgeBase, resolvedKb);
            knowledgeBase = resolvedKb;
        }

        // 0.1 确定本次查询实际使用的 provider/model（null 走默认）
        LlmProperties.RagConfig rag = properties.getRag();
        String queryProvider = (embeddingProvider != null && !embeddingProvider.isEmpty())
                ? embeddingProvider.toLowerCase() : rag.getDefaultEmbeddingProvider();
        String queryModel = (embeddingModel != null && !embeddingModel.isEmpty())
                ? embeddingModel : rag.getDefaultEmbeddingModel();

        // 0.2 一致性校验：入库时的 embedding 模型必须与本次查询一致，否则向量空间不兼容
        VectorStore.EmbeddingInfo stored = vectorStore.getEmbeddingInfo(knowledgeBase);
        if (stored != null
                && stored.getProvider() != null && stored.getModel() != null
                && (!stored.getProvider().equalsIgnoreCase(queryProvider)
                    || !stored.getModel().equalsIgnoreCase(queryModel))) {
            log.warn("[Knowledge] Embedding model mismatch for kb='{}': stored={}/{}, query={}/{}. " +
                            "Returning empty results. Re-upload the knowledge base with the new model to fix.",
                    knowledgeBase, stored.getProvider(), stored.getModel(), queryProvider, queryModel);
            return Collections.emptyList();
        }

        // 1. 向量化查询
        EmbeddingResponse embResp = embeddingService.embed(query, embeddingProvider, embeddingModel);
        if (embResp.getError() != null) {
            log.error("[Knowledge] Search embedding failed: {}", embResp.getError().getMessage());
            return Collections.emptyList();
        }
        float[] queryVector = embResp.getEmbeddings().get(0);

        // 2. 向量检索
        List<VectorStore.SearchResult> results = vectorStore.search(
                knowledgeBase, queryVector, topK, minSimilarity);

        log.info("[Knowledge] Search kb='{}': query='{}', found {} results (topK={}, minSim={})",
                knowledgeBase, truncate(query, 50), results.size(), topK, minSimilarity);

        return results;
    }

    /**
     * 知识库名称模糊解析（多级降级匹配）。
     * <p>
     * 用户/LLM 传的库名可能和实际库名有出入（"明朝那些事儿" vs "明朝那些事"），
     * 这里按下列优先级依次尝试，命中任一即返回：
     * <ol>
     *   <li>精确匹配</li>
     *   <li>归一化匹配（去掉首尾空格、标点、?？!！等常见口语符号）</li>
     *   <li>子串包含（用户传 "明朝" 能匹配到 "明朝那些事"）</li>
     *   <li>忽略常见口语尾词差异（去掉 儿/的/大全/概要/导论/手册 等尾缀后比较）</li>
     * </ol>
     * 全部失败返回 null，调用方应返回空 + 提示。
     */
    private String resolveKnowledgeBase(String input) {
        if (input == null || input.trim().isEmpty()) {
            return null;
        }
        List<String> available = vectorStore.listKnowledgeBases();
        if (available.isEmpty()) {
            return null;
        }

        String trimmed = input.trim();

        // 1. 精确匹配
        if (available.contains(trimmed)) {
            return trimmed;
        }

        // 2. 归一化匹配：去标点、空格
        String normalized = trimmed.replaceAll("[\\s\\p{Punct}？！。，,.!?、]", "");
        for (String kb : available) {
            String kbNorm = kb.replaceAll("[\\s\\p{Punct}？！。，,.!?、]", "");
            if (kbNorm.equals(normalized)) {
                return kb;
            }
        }

        // 3. 子串包含：用户输入是被查询库名的子串，或反之
        //    要求双方归一化后长度 ≥2，避免空串或单字符误匹配（如损坏库名归一化为空）
        if (normalized.length() >= 2) {
            for (String kb : available) {
                String kbNorm = kb.replaceAll("[\\s\\p{Punct}？！。，,.!?、]", "");
                if (kbNorm.length() >= 2
                        && (kbNorm.contains(normalized) || normalized.contains(kbNorm))) {
                    return kb;
                }
            }
        }

        // 4. 忽略常见口语尾词：去掉 儿/的/大全/概要/导论/手册 等尾缀再比较
        String stripped = normalized.replaceAll("(儿|的|大全|概要|导论|手册|合集|全|篇)$", "");
        for (String kb : available) {
            String kbStripped = kb.replaceAll("[\\s\\p{Punct}？！。，,.!?、]", "")
                    .replaceAll("(儿|的|大全|概要|导论|手册|合集|全|篇)$", "");
            if (!kbStripped.isEmpty() && kbStripped.equals(stripped)) {
                return kb;
            }
        }

        return null;
    }

    // ==================== 构建增强 Prompt ====================

    /**
     * 将检索结果拼接为 RAG 上下文
     */
    public String buildContext(List<VectorStore.SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return "（未找到相关知识）";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("以下是与用户问题相关的参考知识：\n\n");
        for (int i = 0; i < results.size(); i++) {
            VectorStore.SearchResult r = results.get(i);
            KnowledgeDocument doc = r.getDocument();
            sb.append("--- 参考资料 ").append(i + 1)
                    .append(" (相关度: ").append(String.format("%.2f", r.getSimilarity())).append(") ---\n");
            if (doc.getTitle() != null) {
                sb.append("来源: ").append(doc.getTitle()).append("\n");
            }
            sb.append(doc.getContent()).append("\n\n");
        }
        sb.append("请基于以上参考资料回答用户问题，遵循以下规则：\n");
        sb.append("1. 【忠实原文】严格依据参考资料的字面内容作答，不要过度解读、美化或拔高。如果原文用词口语化、讽刺、幽默或夸张，回答中应保留这种语气，不要将其转化为正式的学术分析。例如：原文说「冬凉夏暖」是讽刺房子破旧，就不要解释成「良好的采光通风设计」。\n");
        sb.append("2. 【专注当前问题】只针对用户最新一条提问作答。历史对话（如有）仅为上下文背景，**绝对不要**主动复述、总结或重新回答之前轮次已经回答过的问题。即使参考资料中包含与当前问题无直接因果的历史信息，也不要展开——只在它直接服务于回答当前问题时才引用。\n");
        sb.append("3. 【禁止臆测】资料中没写的不要补。尤其不要用「专业知识」去解释原文的通俗表达——如果原文没说原理，就不要自行添加原理解释。宁可回答「资料中未详细说明」，也不要编造。\n");
        sb.append("4. 【标注来源】每条事实性结论后用 [参考资料 n] 标注来源；同一结论引用多条时用 [参考资料 1, 3] 的格式；通识性陈述不必标注。\n");
        sb.append("5. 【知识库缺失】若参考资料中无相关内容，请先明确说明'知识库中未找到相关内容'；随后可基于模型自身知识补充，但必须在该部分前显式标注：'以下为模型自身知识，非知识库内容，请注意核实'。\n");
        sb.append("6. 【结构化】复杂回答适当分点或使用小标题；简单问题直接回答，不要生搬硬套分点。\n");
        sb.append("7. 【语言】使用简体中文回答，保留代码、变量名、命令、错误原文等为英文。\n");
        return sb.toString();
    }

    // ==================== 管理 ====================

    public List<String> listKnowledgeBases() {
        return vectorStore.listKnowledgeBases();
    }

    public boolean deleteKnowledgeBase(String name) {
        boolean vectorDeleted = vectorStore.deleteKnowledgeBase(name);
        if (bm25Store != null) {
            try {
                bm25Store.deleteKnowledgeBase(name);
            } catch (Exception e) {
                log.warn("[Knowledge] BM25 index delete failed for kb='{}': {}", name, e.getMessage());
            }
        }
        // 联动清理 GraphRAG 实体卡（磁盘 JSON + Qdrant 实体集合），避免残留指向已删除块的卡
        try {
            graphRagService.cleanupForKnowledgeBase(name);
        } catch (Exception e) {
            log.warn("[Knowledge] GraphRAG cleanup failed for kb='{}': {}", name, e.getMessage());
        }
        return vectorDeleted;
    }

    public Map<String, Object> stats() {
        return vectorStore.stats();
    }

    // ==================== 分块算法 ====================

    /**
     * 文本分块
     * 段落优先 → 过长则句子级拆分 → overlap 保留上下文连续性
     */
    List<String> chunkText(String text) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isEmpty()) return result;

        int maxChunkSize = getMaxChunkSize();
        int overlapSize = getOverlapSize();

        // Step 1: 按段落拆分
        String[] paragraphs = text.split("\\n\\n+");
        for (String para : paragraphs) {
            para = para.trim();
            if (para.isEmpty()) continue;

            if (para.length() <= maxChunkSize) {
                result.add(para);
            } else {
                // Step 2: 超长段落按句子拆分
                result.addAll(splitLongParagraph(para, maxChunkSize));
            }
        }

        // Step 3: 添加 overlap（相邻块之间保留前一块的末尾）
        List<String> withOverlap = new ArrayList<>();
        for (int i = 0; i < result.size(); i++) {
            String chunk = result.get(i);
            if (i > 0 && overlapSize > 0) {
                String prev = result.get(i - 1);
                if (prev.length() > overlapSize) {
                    chunk = prev.substring(prev.length() - overlapSize) + "\n\n" + chunk;
                }
            }
            withOverlap.add(chunk);
        }

        return withOverlap;
    }

    /**
     * 长段落拆分为句子级分块
     */
    private List<String> splitLongParagraph(String paragraph, int maxChunkSize) {
        List<String> chunks = new ArrayList<>();
        String[] sentences = paragraph.split("(?<=[。！？.!?])\\s*");
        StringBuilder current = new StringBuilder();

        for (String sentence : sentences) {
            sentence = sentence.trim();
            if (sentence.isEmpty()) continue;

            if (current.length() + sentence.length() <= maxChunkSize) {
                current.append(sentence);
            } else {
                if (current.length() > 0) {
                    chunks.add(current.toString().trim());
                }
                current.setLength(0);
                current.append(sentence);
            }
        }
        if (current.length() > 0) {
            chunks.add(current.toString().trim());
        }

        return chunks;
    }

    // ==================== 工具方法 ====================

    private String truncate(String text, int maxLen) {
        if (text == null) return "null";
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }

    /**
     * 单次上传并构建 Prompt（便捷方法，供 RagService 调用）
     * 用于内联知识嵌入的场景（非持久化）
     */
    public String embedAndBuildContext(String text, String query, int topK) {
        List<VectorStore.SearchResult> results = search("_inline_", query, topK, 0.3);
        return buildContext(results);
    }
}
