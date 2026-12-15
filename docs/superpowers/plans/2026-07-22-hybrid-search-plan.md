# 混合检索实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task.

**Goal:** 实现 BM25 + Dense 混合检索，支持 dense/sparse/hybrid 三种策略，含前端切换和来源标注。

**Architecture:** Lucene BM25 独立索引（HanLP 分词），与 Qdrant Dense 并行检索，RRF 融合，可选 Rerank 精排。

**Tech Stack:** Lucene 9.12.1, HanLP portable-1.8.4, Spring Boot 3.3.5, JDK 17, Vue 3

---

## Global Constraints

- Lucene 9.12.1, HanLP portable-1.8.4
- 不回填旧数据（仅新上传有双路索引）
- RRF k=60
- 索引路径 `./data/lucene/{kb}/`
- 保持现有 dense-only 和 rerank 逻辑不受破坏

---

### Task 1: 添加 Lucene + HanLP 依赖

**Files:**
- Modify: `pom.xml`

- [ ] **Step 1: 添加依赖到 pom.xml**

在 `</dependencies>` 之前添加 lucene-core、lucene-queryparser、hanlp 三个依赖。

- [ ] **Step 2: 验证依赖下载**

Run: `mvn compile -q`
Expected: 无错误，Lucene/HanLP jar 下载成功

- [ ] **Step 3: Commit**

```bash
git add pom.xml && git commit -m "feat(hybrid): add Lucene 9.12.1 + HanLP portable-1.8.4 dependencies"
```

---

### Task 2: BM25Store 接口 + SearchResult source 字段 + 配置

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/BM25Store.java`
- Modify: `src/main/java/org/vtrade/llm/service/VectorStore.java`
- Modify: `src/main/java/org/vtrade/llm/config/LlmProperties.java`
- Modify: `src/main/resources/application.yml`

- [ ] **Step 1: 创建 BM25Store 接口**
- [ ] **Step 2: VectorStore.SearchResult 加 source 字段 + 构造器**
- [ ] **Step 3: LlmProperties.RagConfig 加 bm25 配置字段**
- [ ] **Step 4: application.yml 加配置项**
- [ ] **Step 5: 编译验证**
- [ ] **Step 6: Commit**

---

### Task 3: LuceneBM25Store 实现

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/LuceneBM25Store.java`

- [ ] **Step 1: 实现 HanLP Lucene Analyzer（内部类）**
- [ ] **Step 2: 实现 addBatch（写 Lucene 索引）**
- [ ] **Step 3: 实现 search（BM25 查询）**
- [ ] **Step 4: 实现 deleteKnowledgeBase / listKnowledgeBases**
- [ ] **Step 5: 编译验证**
- [ ] **Step 6: Commit**

---

### Task 4: HybridFusion（RRF 融合）

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/HybridFusion.java`

- [ ] **Step 1: 实现 RRF 算法**
- [ ] **Step 2: 编译验证**
- [ ] **Step 3: Commit**

---

### Task 5: KnowledgeService 双写 + 删除同步

**Files:**
- Modify: `src/main/java/org/vtrade/llm/service/KnowledgeService.java`

- [ ] **Step 1: 注入 BM25Store**
- [ ] **Step 2: upload() 末尾加 bm25Store.addBatch()**
- [ ] **Step 3: deleteKnowledgeBase() 加 bm25Store.deleteKnowledgeBase()**
- [ ] **Step 4: 编译验证**
- [ ] **Step 5: Commit**

---

### Task 6: RagService 三策略检索 + RagChatRequest

**Files:**
- Modify: `src/main/java/org/vtrade/llm/service/RagService.java`
- Modify: `src/main/java/org/vtrade/llm/model/RagChatRequest.java`

- [ ] **Step 1: RagChatRequest 加 retrievalStrategy 字段**
- [ ] **Step 2: RagService.retrieveWithRerank 改为支持三策略**
- [ ] **Step 3: chat()/chatStream() 传递 retrievalStrategy**
- [ ] **Step 4: 编译验证**
- [ ] **Step 5: Commit**

---

### Task 7: 前端改造

**Files:**
- Modify: `chat-ui/src/stores/ragChat.js`
- Modify: `chat-ui/src/views/RagChatView.vue`

- [ ] **Step 1: ragChat.js 加 retrievalStrategy ref + 传入请求体**
- [ ] **Step 2: RagChatView.vue 加检索策略下拉选择**
- [ ] **Step 3: build + 验证**
- [ ] **Step 4: Commit**

---

### Task 8: 集成测试 + 验收

- [ ] **Step 1: 启动服务**
- [ ] **Step 2: 上传一个新文档（产生双路索引）**
- [ ] **Step 3: 分别用 dense/sparse/hybrid 检索，验证结果**
- [ ] **Step 4: 验证来源标注**
- [ ] **Step 5: 验收通过后合并到 master**
