package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.KnowledgeDocument;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@ConditionalOnProperty(name = "vllm.rag.bm25-enabled", havingValue = "true", matchIfMissing = true)
public class LuceneBM25Store implements BM25Store {

    private final LlmProperties properties;
    private final Analyzer analyzer;
    private final String indexBasePath;

    private final Map<String, Directory> directories = new ConcurrentHashMap<>();

    public LuceneBM25Store(LlmProperties properties) {
        this.properties = properties;
        this.analyzer = new HanLPAnalyzer();
        this.indexBasePath = properties.getRag().getLuceneIndexPath();
        log.info("[LuceneBM25Store] Initialized: indexPath={}", indexBasePath);
    }

    // ==================== HanLP Lucene Analyzer ====================

    /**
     * 基于 HanLP 的 Lucene Analyzer，将中文文本分词为 Lucene token。
     * 使用 HanLP 标准分词模式（兼顾准确度和速度）。
     */
    private static class HanLPAnalyzer extends Analyzer {

        @Override
        protected TokenStreamComponents createComponents(String fieldName) {
            Tokenizer tokenizer = new HanLPTokenizer();
            return new TokenStreamComponents(tokenizer, tokenizer);
        }
    }

    /**
     * HanLP Lucene Tokenizer：调用 HanLP.segment() 分词，
     * 将每个词语输出为 Lucene token。
     */
    private static class HanLPTokenizer extends Tokenizer {

        private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
        private List<String> tokens;
        private int tokenIndex = 0;

        @Override
        public boolean incrementToken() throws IOException {
            if (tokens == null) {
                tokens = segmentInput();
                tokenIndex = 0;
            }
            if (tokenIndex >= tokens.size()) {
                return false;
            }
            clearAttributes();
            String word = tokens.get(tokenIndex++);
            termAtt.copyBuffer(word.toCharArray(), 0, word.length());
            return true;
        }

        @Override
        public void reset() throws IOException {
            super.reset();
            tokens = null;
            tokenIndex = 0;
        }

        private List<String> segmentInput() throws IOException {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[1024];
            int len;
            while ((len = input.read(buf)) != -1) {
                sb.append(buf, 0, len);
            }
            String text = sb.toString();
            if (text.isBlank()) {
                return Collections.emptyList();
            }

            List<String> result = new ArrayList<>();
            com.hankcs.hanlp.HanLP.segment(text)
                    .forEach(term -> {
                        String word = term.word.trim();
                        if (!word.isEmpty()) {
                            result.add(word);
                        }
                    });
            return result;
        }
    }

    // ==================== 写入 ====================

    @Override
    public synchronized void addBatch(String knowledgeBase, List<KnowledgeDocument> docs) {
        if (docs == null || docs.isEmpty()) return;

        try {
            IndexWriter writer = getOrCreateWriter(knowledgeBase);
            for (KnowledgeDocument doc : docs) {
                Document luceneDoc = new Document();
                luceneDoc.add(new StringField("id", doc.getId() != null ? doc.getId() : UUID.randomUUID().toString(), Field.Store.YES));
                luceneDoc.add(new TextField("content", doc.getContent() != null ? doc.getContent() : "", Field.Store.YES));
                luceneDoc.add(new StoredField("title", doc.getTitle() != null ? doc.getTitle() : ""));
                luceneDoc.add(new StoredField("knowledgeBase", knowledgeBase));
                luceneDoc.add(new IntPoint("chunkIndex", doc.getChunkIndex()));
                luceneDoc.add(new StoredField("chunkIndex", doc.getChunkIndex()));
                if (doc.getUploadedAt() != null) {
                    luceneDoc.add(new LongPoint("uploadedAt", doc.getUploadedAt()));
                    luceneDoc.add(new StoredField("uploadedAt", doc.getUploadedAt()));
                }
                writer.addDocument(luceneDoc);
            }
            writer.commit();
            log.info("[LuceneBM25Store] Added {} chunks to kb='{}'", docs.size(), knowledgeBase);
        } catch (Exception e) {
            log.error("[LuceneBM25Store] Add error for kb='{}': {}", knowledgeBase, e.getMessage(), e);
        }
    }

    // ==================== 检索 ====================

    @Override
    public List<VectorStore.SearchResult> search(String knowledgeBase, String queryText, int topK) {
        Directory dir = getDirectory(knowledgeBase);
        if (dir == null) {
            return Collections.emptyList();
        }

        try (IndexReader reader = DirectoryReader.open(dir)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            searcher.setSimilarity(new BM25Similarity());

            BooleanQuery.Builder boolBuilder = new BooleanQuery.Builder();

            List<String> queryTokens = tokenize(queryText);
            for (String token : queryTokens) {
                boolBuilder.add(new TermQuery(new Term("content", token)), BooleanClause.Occur.SHOULD);
            }

            Query query = boolBuilder.build();
            if (query.toString().isEmpty()) {
                return Collections.emptyList();
            }

            TopDocs topDocs = searcher.search(query, topK);

            List<VectorStore.SearchResult> results = new ArrayList<>();
            for (ScoreDoc scoreDoc : topDocs.scoreDocs) {
                Document doc = searcher.doc(scoreDoc.doc);
                KnowledgeDocument kd = KnowledgeDocument.builder()
                        .id(doc.get("id"))
                        .knowledgeBase(knowledgeBase)
                        .title(doc.get("title"))
                        .content(doc.get("content"))
                        .chunkIndex(doc.getField("chunkIndex") != null
                                ? doc.getField("chunkIndex").numericValue().intValue() : 0)
                        .build();
                results.add(new VectorStore.SearchResult(kd, scoreDoc.score, "sparse"));
            }

            log.debug("[LuceneBM25Store] Search kb='{}': query='{}', found {} results",
                    knowledgeBase, queryText.length() > 50 ? queryText.substring(0, 50) : queryText, results.size());
            return results;

        } catch (Exception e) {
            log.error("[LuceneBM25Store] Search error for kb='{}': {}", knowledgeBase, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    // ==================== 管理 ====================

    @Override
    public synchronized boolean deleteKnowledgeBase(String knowledgeBase) {
        Directory dir = directories.remove(knowledgeBase);
        if (dir != null) {
            try {
                dir.close();
            } catch (IOException ignored) {
            }
        }
        Path indexPath = getIndexPath(knowledgeBase);
        if (Files.exists(indexPath)) {
            try {
                Files.walk(indexPath)
                        .sorted(Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                Files.delete(p);
                            } catch (IOException ignored) {
                            }
                        });
                log.info("[LuceneBM25Store] Deleted index for kb='{}'", knowledgeBase);
                return true;
            } catch (IOException e) {
                log.error("[LuceneBM25Store] Delete error for kb='{}': {}", knowledgeBase, e.getMessage());
            }
        }
        return false;
    }

    @Override
    public List<String> listKnowledgeBases() {
        Path base = Paths.get(indexBasePath);
        if (!Files.exists(base)) {
            return Collections.emptyList();
        }
        List<String> kbs = new ArrayList<>();
        try (var stream = Files.list(base)) {
            stream.filter(Files::isDirectory)
                    .forEach(p -> kbs.add(p.getFileName().toString()));
        } catch (IOException e) {
            log.error("[LuceneBM25Store] List error: {}", e.getMessage());
        }
        return kbs;
    }

    // ==================== 内部方法 ====================

    private List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        com.hankcs.hanlp.HanLP.segment(text)
                .forEach(term -> {
                    String word = term.word.trim();
                    if (!word.isEmpty()) {
                        result.add(word);
                    }
                });
        return result;
    }

    private synchronized IndexWriter getOrCreateWriter(String knowledgeBase) throws IOException {
        Path indexPath = getIndexPath(knowledgeBase);
        Files.createDirectories(indexPath);

        IndexWriterConfig config = new IndexWriterConfig(analyzer);
        config.setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND);

        Directory dir = FSDirectory.open(indexPath);
        directories.put(knowledgeBase, dir);

        IndexWriter writer = new IndexWriter(dir, config);
        return writer;
    }

    private Directory getDirectory(String knowledgeBase) {
        Directory dir = directories.get(knowledgeBase);
        if (dir != null) {
            try {
                if (DirectoryReader.indexExists(dir)) {
                    return dir;
                }
            } catch (IOException ignored) {
            }
            return null;
        }

        Path indexPath = getIndexPath(knowledgeBase);
        if (!Files.exists(indexPath)) {
            return null;
        }
        try {
            dir = FSDirectory.open(indexPath);
            if (DirectoryReader.indexExists(dir)) {
                directories.put(knowledgeBase, dir);
                return dir;
            }
        } catch (IOException e) {
            log.error("[LuceneBM25Store] Open dir error for kb='{}': {}", knowledgeBase, e.getMessage());
        }
        return null;
    }

    private static final String COLLECTION_PREFIX = "kb_";
    private static final String B64_MARKER = "b64_";

    /**
     * 知识库名 → Lucene 目录名（与 QdrantVectorStore.toCollectionName 保持一致）。
     * 纯 ASCII 合法名直接用；中文/标点等用 Base64URL 编码，保证可逆且不冲突。
     */
    private String toDirName(String knowledgeBase) {
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return COLLECTION_PREFIX + "default";
        }
        if (knowledgeBase.matches("^[a-zA-Z0-9_-]+$")) {
            return COLLECTION_PREFIX + knowledgeBase;
        }
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(knowledgeBase.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return COLLECTION_PREFIX + B64_MARKER + encoded;
    }

    private Path getIndexPath(String knowledgeBase) {
        return Paths.get(indexBasePath, toDirName(knowledgeBase));
    }
}
