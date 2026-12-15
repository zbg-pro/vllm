# vLLM RAG MCP Server 设计文档

- **日期**: 2026-07-20
- **状态**: 已批准（待实施）
- **作者**: brainstorming 协作产出

## 1. 背景与目标

当前 vllm 项目已实现完整的 RAG 能力（知识库上传 / 分块 / 向量化 / 余弦检索 / 上下文拼接），
并通过 Spring Boot HTTP 接口和 Agent 工具链两种方式对外提供服务。

为了让 opencode 客户端（当前使用的 AI 编码助手）也能在编码过程中直接检索知识库，
需要把 RAG 的检索能力包装为 MCP（Model Context Protocol）服务接入 opencode。

**硬约束**：原有项目的 RAG 能力必须继续可用（web 页面、Agent 工具链均保持原样）。

## 2. 范围与非目标

### 范围
- 实现一个独立的 Python MCP server，对外暴露 `searchKnowledge` 一个工具
- 通过 stdio 协议接入 opencode
- 内部通过 HTTP 调用现有 Spring Boot 应用的 `/api/v1/knowledge/search`

### 非目标（YAGNI）
- 不暴露 upload / delete / listKnowledgeBases（继续走原 web 页面）
- 不改 Java 项目任何代码
- 不做缓存层
- 不做多客户端支持（只针对 opencode 的 stdio 协议）
- 不实现 SSE / HTTP 远程协议

## 3. 架构

```
┌─────────────────────────────────────────────────────────────┐
│  opencode 客户端                                            │
│  └─ MCP 配置：注册一个 stdio 类型的 MCP server               │
└──────────────────────┬──────────────────────────────────────┘
                       │ stdio (JSON-RPC over stdin/stdout)
                       ▼
┌─────────────────────────────────────────────────────────────┐
│  mcp-rag-server (独立 Python 进程，由 opencode 拉起)         │
│  └─ 工具：searchKnowledge(kb, query, topK?)                  │
│     内部 HTTP 调用 ↓                                         │
└──────────────────────┬──────────────────────────────────────┘
                       │ HTTP GET
                       ▼
┌─────────────────────────────────────────────────────────────┐
│  现有 Spring Boot 应用 (localhost:8090，原样不动)             │
│  ├─ /api/v1/knowledge/search  ← MCP server 调这个            │
│  ├─ /api/v1/knowledge/upload  ← 原 web 页面继续用            │
│  └─ KnowledgeService → EmbeddingService(ollama/bge-m3)       │
│                       → VectorStore(Qdrant)                  │
└─────────────────────────────────────────────────────────────┘
```

### 关键性质
- MCP server 是纯协议适配器，零业务逻辑
- Spring 应用 + RAG 后端完全不动
- 数据流终点仍是 `KnowledgeService.search()`，三条路径数据完全一致：
  - 原 web 页面（HTTP）
  - Agent 工具链（Java 内调用）
  - opencode（新增的 MCP 路径）

## 4. 暴露的 MCP 工具

只暴露 1 个工具。

### `searchKnowledge`

从本地知识库中检索与问题相关的文档。

**参数**：

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `knowledgeBase` | string | 是 | - | 知识库名称 |
| `query` | string | 是 | - | 检索问题或关键词 |
| `topK` | int | 否 | 3 | 返回结果数量 |

**返回**：JSON 字符串，结构对齐现有 HTTP 接口：

```json
{
  "knowledgeBase": "trading-rules",
  "query": "如何止损",
  "totalResults": 2,
  "results": [
    {
      "title": "风控策略.pdf",
      "content": "止损位应设置在...",
      "similarity": 0.8731
    }
  ]
}
```

## 5. 文件布局

放在当前 vllm 项目下的 `mcp-servers/rag/` 子目录，与后端 Java 代码同仓库管理。
项目结构与依赖管理对齐同仓库的 `/Users/zhanglin/IdeaProjects/vfund/benchtest/manage.sh` 风格（venv + manage.sh） 参考这个仓库/Users/zhanglin/IdeaProjects/vfund/benchtest：

```
vllm/
├── src/                          # 原 Spring Boot 应用（不动）
├── mcp-servers/
│   └── rag/
│       ├── server.py             # MCP server 主程序（~100 行）
│       ├── manage.sh             # 项目管理脚本（setup 启动依赖安装）
│       ├── requirements.txt      # 依赖锁定：mcp, httpx
│       ├── tests/
│       │   └── test_server.py    # 单元测试（pytest）
│       ├── .venv/                # setup 时创建，不入 git
│       ├── README.md             # 使用说明
│       └── .env.example          # 环境变量样例
└── ...
```

**venv 解释器**：固定使用 `/opt/homebrew/bin/python3.14`（满足 mcp SDK 的 3.10+ 要求；
系统自带 `python3` 是 3.9.6 不兼容）。

**依赖隔离**：所有运行时依赖装进 `.venv/`，opencode 通过 `.venv/bin/python` 绝对路径
拉起 MCP server，避免依赖系统 PATH 的 `python3` 解析到错误版本。

## 6. 环境变量

| 变量名 | 默认值 | 说明 |
|---|---|---|
| `VLLM_BASE_URL` | `http://localhost:8090` | Spring Boot 应用地址 |
| `VLLM_RAG_TIMEOUT` | `30` | HTTP 调用超时秒数 |
| `VLLM_RAG_DEFAULT_TOP_K` | `3` | 工具未传 topK 时的默认值 |
| `VLLM_RAG_MIN_SIMILARITY` | `0.3` | 与现有 RAG 默认值对齐 |

## 7. opencode 接入配置

在 `~/.config/opencode/opencode.json` 的 `mcp` 字段新增。

**关键点**：`command` 必须指向项目 `.venv/bin/python` 绝对路径，不能用系统 `python3`
（系统 `python3` 是 3.9.6，mcp SDK 不兼容；且依赖装在 venv 内，系统解释器 import 不到）。

```json
{
  "mcp": {
    "vllm-rag": {
      "type": "local",
      "command": [
        "/Users/zhanglin/IdeaProjects/vfund/vllm/mcp-servers/rag/.venv/bin/python",
        "/Users/zhanglin/IdeaProjects/vfund/vllm/mcp-servers/rag/server.py"
      ],
      "env": {
        "VLLM_BASE_URL": "http://localhost:8090"
      },
      "enabled": true
    }
  }
}
```

**首次使用前**：必须在项目目录执行 `bash manage.sh setup` 创建 venv 并安装依赖，
否则 opencode 拉起进程时会因找不到 `mcp` 包而立即崩溃。

## 8. 错误处理

| 场景 | 行为 |
|---|---|
| Spring 应用未启动 / 不可达 | 工具返回 `{"error": "vllm 后端不可达: <原因>"}` |
| HTTP 接口返回非 2xx | 工具返回 `{"error": "检索失败: <状态码+body>"}` |
| `knowledgeBase` 参数为空 | MCP server 直接校验返回，不发 HTTP |
| `query` 参数为空 | MCP server 直接校验返回，不发 HTTP |
| 知识库不存在 / 为空 | 返回 `{"totalResults": 0, "results": []}`（与 HTTP 接口语义一致） |

所有错误以正常的 tool result 返回，不抛异常打断 opencode。

## 9. 原 RAG 是否继续可用

**完全可用**。三条路径并存且互不干扰：

| 路径 | 入口 | 是否改动 |
|---|---|---|
| 原 web 页面 | Spring Boot HTTP 接口 | 不变 |
| Agent 工具链 | `KnowledgeSearchTool.java` | 不变 |
| opencode | 新增 MCP server | 新增 |

所有路径最终调用同一个 `KnowledgeService.search()`，数据一致。

## 10. 依赖

- Python ≥ 3.10（当前开发机固定使用 `/opt/homebrew/bin/python3.14`）
- `mcp` （官方 MCP Python SDK）
- `httpx` （HTTP 客户端，支持同步）
- `pytest` （仅测试时使用）

运行时仅前两项，无其他。所有依赖通过 `requirements.txt` 锁定，由 `manage.sh setup`
安装进项目本地 `.venv/`。

## 11. 验证标准

实施完成后，以下场景必须全部通过：

1. **冷启动**：opencode 启动时能成功拉起 MCP server，工具列表中出现 `searchKnowledge`
2. **正常检索**：传入已存在的知识库 + query，返回非空 results
3. **空知识库**：传入不存在的知识库，返回 `totalResults=0`，不报错
4. **参数校验**：`knowledgeBase` 或 `query` 为空时，返回结构化错误，不发 HTTP
5. **后端不可达**：停止 Spring 应用后调用工具，返回 `"vllm 后端不可达"` 错误
6. **回归**：原 web 页面的 RAG 检索 / Agent 工具链的 searchKnowledge 行为完全不变

## 12. 后续可能扩展（不在本期范围）

- 暴露 `listKnowledgeBases` 工具
- 暴露 `uploadText` 工具（纯文本，避开二进制）
- 多客户端支持（SSE / HTTP 远程协议）
- 检索结果缓存
