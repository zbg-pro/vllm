<div align="center">

# BitV AI

**可以本地部署的 AI 知识库问答 + 代码助手平台：RAG 检索 · GraphRAG 实体图谱 · 本地工具调用 · 效果评估 · 链路追踪**

Spring Boot 3 (WebFlux) · Vue 3 · Qdrant · Ollama / 云端大模型

</div>

---

## 一眼看全

### 对话：多轮上下文、流式输出、Markdown / 表格 / 公式 / 代码块完整渲染

![对话](docs/screenshots/01-chat.jpg)

### 代码助手：模型自己决定调用哪个本地工具，读文件、跑命令、改代码

![代码助手](docs/screenshots/02-agent.jpg)

它不只会聊天——模型可以自主发起工具调用，把「分析」和「动手」串起来：

| 工具 | 作用 |
| --- | --- |
| `readFile` | 读本地任意文本文件（代码、配置、文档） |
| `writeFile` | 把结果写成文件（报告、补丁、说明文档） |
| `executeShell` | 在本地执行命令：`grep` / `find` / 跑测试 / 组合管道 |
| `searchKnowledge` | 检索本地知识库 |
| `query_rewrite` | 把口语问题改写成适合向量检索的关键词 |
| `askHuman` | 关键决策前反问用户，给出 2-3 个选项 |
| `generatePdf` | 生成带格式的中文 PDF 报告 |
| `getMarketPrice` / `getMarketNews` | 行情与资讯查询 |

上图是真实跑出来的：问一句"前端请求怎么到后端、深链刷新为什么不会 404"，模型**自己**先 `executeShell` 用 `find` 定位文件（第一次路径猜错，它自己换路径重试），再 `readFile` 读源码，最后给出结论和代码级解释——全程没有人工指定读哪个文件。

### 知识库问答：按资料回答，带引用片段与相关度

![知识库问答](docs/screenshots/03-rag-chat.jpg)

### 回答一键转脑图：可缩放、可导出矢量 SVG

![回答脑图](docs/screenshots/04-mindmap.jpg)

### 知识库管理：上传即分块入向量库，支持语义检索

![知识库](docs/screenshots/05-knowledge.jpg)

### 实体关系图谱：662 个实体、3695 条关系，一眼看清谁和谁有关

![实体关系图谱](docs/screenshots/06-graph.jpg)

### 效果评估：自动出题、跑评估、看指标

![效果评估](docs/screenshots/07-rag-eval.jpg)

### 质量追踪：每次请求的检索时延、LLM 时延、Token、命中片段全都记下来

![质量追踪](docs/screenshots/08-trace.jpg)

---

## 功能

| 模块 | 能力 |
| --- | --- |
| 知识库问答 | 文档入库自动分块 + 向量化；Hybrid（Dense + BM25）粗召 + bge-reranker 精排；回答带引用片段与相关度；一键导出 PDF 报告、一键转脑图 |
| 代码助手 | 单 Agent / 多 Agent 两种模式；模型自主调用本地工具读文件、执行命令、写文件、生成报告；工具调用全过程可视化；可直接改本地代码并说明改了哪里 |
| 对话 | 多轮上下文、会话记忆（Redis）、上下文 Token 压缩、流式输出、斜杠命令 |
| 知识库 | 文本粘贴 / 文件上传；Word、Excel、CSV 在前端直接解析成文本（原文件不出浏览器）；语义检索 |
| 实体关系图谱 | 从知识库抽取实体与关系；同一片段共现推导关系强度；按关联度取前 N 个节点做力导向布局；支持搜索并展开一跳邻居 |
| 效果评估 | 按 chunk 自动生成测试题，可预览删改；跑评估输出召回率、答案相关性等指标；支持调参对比 |
| 质量追踪 | 每次 RAG 请求落一条 trace（检索/LLM/总时延、Token、chunk 数、检索模式），支持 badcase 标记与筛选 |
| 向量库 | 知识库集合总览、维度、点数、健康状态 |
| 多模型 | Ollama 本地（qwen / gemma 等）、通义千问、DeepSeek、OpenAI、OpenCode，可在页面切换 |

## 技术栈

- **后端**：Spring Boot 3.3.5 / Java 17 / WebFlux（响应式，SSE 流式返回）/ Redis（会话记忆）/ Qdrant（向量库）/ bge-reranker-v2-m3（精排）
- **前端**：Vue 3 / Vite 5 / Pinia / Vue Router / Tailwind；ECharts（图谱）、markmap（脑图）、markdown-it + KaTeX（公式）、highlight.js（代码）、html2pdf（报告）
- **模型**：Ollama 本地模型，或任意 OpenAI 兼容接口
- **工具调用**：OpenAI 兼容 function calling + 多轮 tool 结果回灌 + 本地执行器（读文件 / 写文件 / 执行命令）

## 目录结构

```
vllm/
├── chat-ui/                     # 前端（Vue3 + Vite）
│   ├── src/views/               # 页面：对话 / 代码助手 / 知识库 / 图谱 / 评估 / 追踪
│   ├── src/components/          # 组件（含 MindmapModal 脑图、实体图）
│   └── public/vendor/           # mermaid 等静态第三方库
├── src/main/java/org/vtrade/llm/
│   ├── controller/              # REST 接口
│   ├── service/                 # RAG、GraphRAG、Agent、评估、追踪
│   ├── tool/                    # 本地工具（读文件 / 写文件 / 执行命令 …）
│   ├── provider/                # 各大模型厂商适配
│   └── config/                  # 配置与过滤器（SPA 回退等）
├── config/                      # 本地密钥（secrets.yml 不入库）
└── docs/screenshots/            # README 截图
```

## 快速开始

### 0. 前置依赖

| 依赖 | 版本 | 用途 |
| --- | --- | --- |
| JDK | 17 | 后端运行 |
| Maven | 3.8+ | 打包 |
| Node.js | 18+ | 前端构建 |
| Redis | 6+ | 会话记忆（可选，不启也能跑） |
| Qdrant | 1.x | 向量库，`docker run -p 6333:6333 qdrant/qdrant` |
| Ollama | 最新 | 本地模型，`ollama pull qwen3:8b` |
| bge-reranker-v2-m3 | — | **精排服务**（默认开），HTTP `http://localhost:7997/rerank` |

### 0.1 精排服务（可选，但默认开启）

检索是两段式：向量 + BM25 先粗召 10 条，再由 cross-encoder 精排取前 5 条。模型是 `BAAI/bge-reranker-v2-m3`，CPU 可跑，20 条以内 1-3 秒。

两种起法，选一种：

```bash
# A. 官方 TEI 镜像（最快，注意容器内是 80 端口）
docker run -d --name bge-reranker -p 7997:80 \
  ghcr.io/huggingface/text-embeddings-inference:cpu-latest \
  --model-id BAAI/bge-reranker-v2-m3

# B. 自建服务（自带 hf-mirror 与模型缓存，离线可用；目录在 docker 仓库的 reranker/ 下）
cd docker/reranker && docker compose up -d --build
```

模型约 2.2G，首次启动要下载，之后离线可跑。用 B 方案时模型缓存在 `docker/reranker/models`，换机器把这个目录一起拷走就不用再下。

探活（返回 `results` 数组即正常）：

```bash
curl -s -X POST http://localhost:7997/rerank \
  -H 'Content-Type: application/json' \
  -d '{"model":"bge-reranker-v2-m3","query":"明朝","documents":["明朝财政","清朝皇帝"]}'
```

不需要精排就关掉，检索自动退化成单段召回，问答功能不受影响：

```yaml
# config/secrets.yml
vllm:
  rag:
    rerank-enabled: false
```

### 1. 配置密钥

仓库里**不含任何密钥**。复制模板填自己的：

```bash
cp config/secrets.example.yml config/secrets.yml
# 编辑 config/secrets.yml，填入 openai / deepseek / qwen / opencode 的 api-key
```

`config/secrets.yml` 已被 `.gitignore` 忽略。**没有这个文件也能启动**，只是对应云端厂商不可用，本机 Ollama 照常工作。

### 2. 构建前端并打进 jar

```bash
cd chat-ui && npm install && npm run build && cd ..
rsync -a --delete chat-ui/dist/ src/main/resources/static/
mvn -DskipTests package
```

### 3. 启动

```bash
java -jar target/vllm.jar --server.port=8090
# 开发期也可以用：mvn spring-boot:run
```

> 必须在项目根目录启动：`config/secrets.yml` 按相对路径 `./config/secrets.yml` 加载。

打开 <http://localhost:8090>。需要走代理访问云端模型时：

```bash
java -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7890 \
     -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7890 \
     -jar target/vllm.jar
```

### 4. 第一次使用

1. 「知识库」页新建知识库，粘贴文本或上传 Word / Excel / CSV；
2. 「知识库问答」左侧选知识库，提问；
3. 「代码助手」直接提需求，模型会自己找文件、读代码、执行命令；
4. 「实体图谱」页选同一个知识库，抽取实体后即可可视化；
5. 「效果评估」页生成测试题 → 跑评估 → 看指标。

## 主要接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/v1/chat/stream` | 普通对话（SSE） |
| POST | `/api/v1/agent/stream` | 代码助手（带工具调用，SSE） |
| GET | `/api/v1/agent/tools` | 可用工具列表 |
| POST | `/api/v1/rag/stream` | RAG 流式问答（SSE） |
| POST | `/api/v1/knowledge` | 新建知识库 |
| POST | `/api/v1/knowledge/{kb}/documents` | 上传文档（自动分块向量化） |
| GET | `/api/v1/knowledge/stats` | 知识库列表与分块统计 |
| GET | `/api/v1/graph/{kb}` | 实体与关系 |
| POST | `/api/v1/rag-eval/generate` | 自动生成测试题 |
| POST | `/api/v1/rag-eval/run` | 跑评估 |
| GET | `/api/v1/trace/list` | 请求追踪列表与统计 |
| GET | `/api/v1/models` | 可用模型列表 |

## 说明与限制

- 代码助手的 `executeShell` 是**完整模式**（支持管道、重定向），等于把本机 shell 交给模型。个人自用没问题，**不要暴露到公网**；要给他人使用请先收紧工具白名单与工作目录。
- 聊天记录保存在浏览器 localStorage，不落服务端，换浏览器或清缓存即消失。
- 前端为 SPA，深链刷新由后端 `SpaFallbackFilter` 回退到 `index.html`。
- 知识库数据在 Qdrant，删除知识库需同时清理对应 collection。
- 云端厂商密钥只从 `config/secrets.yml` 读取，`application.yml` 里没有明文密钥。
- 精排服务不可用时会自动降级（只做向量 + BM25 召回并在结果里标注），不会让问答直接失败。
- README 里的截图在 `docs/screenshots/`，GitHub 国内访问慢时图片可能加载不出来，直接点进目录也能看。

## 更多文档

- 网关与多厂商适配的历史说明：[docs/README-gateway.md](docs/README-gateway.md)