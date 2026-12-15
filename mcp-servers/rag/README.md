# vLLM RAG MCP Server

把 vllm 项目的**知识库检索能力**通过 MCP（Model Context Protocol）暴露给 opencode，
让你在编码过程中直接检索本地知识库。

内部实现为一个纯协议适配器：opencode 通过 stdio 拉起本 server → server 通过 HTTP 调用
现有 Spring Boot 应用的 `/api/v1/knowledge/search` 接口 → 精简字段后返回给 LLM。
**不改动原项目任何代码，原有 web 页面 / Agent 工具链的 RAG 能力完全不受影响。**

---

## 前置条件

- **Python 3.10+**：本机固定使用 `/opt/homebrew/bin/python3.14`
  （系统自带 `python3` 是 3.9.6，mcp SDK 不兼容）
- **Spring Boot 应用已运行**：默认地址 `http://localhost:8090`

---

## 安装

```bash
cd vllm/mcp-servers/rag
bash manage.sh setup     # 创建 .venv 并安装依赖（mcp/httpx/pytest）
bash manage.sh check     # 确认环境就绪（Python / venv / mcp 包 / 后端连通性）
```

> ⚠️ **首次使用前必须执行 `bash manage.sh setup`**，否则 opencode 拉起进程时会因找不到
> `mcp` 包而立即崩溃。

---

## 接入 opencode

在 `~/.config/opencode/opencode.json` 的 `mcp` 字段添加：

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

> ⚠️ **两个关键点，务必遵守：**
>
> 1. **`command` 第一项必须是 `.venv/bin/python` 的绝对路径**，不能用系统 `python3`。
>    系统 `python3` 是 3.9.6，mcp SDK 不兼容；且所有依赖都装在 `.venv/` 内，系统解释器
>    根本 import 不到 `mcp`。
> 2. **首次使用前必须先 `bash manage.sh setup`**，否则进程启动即崩溃。

配置后重启 opencode，`vllm-rag` server 会自动连接，工具列表中出现 `searchKnowledge`。

---

## 可用工具

### `searchKnowledge`

从本地知识库中检索与问题相关的文档。

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `knowledgeBase` | string | 是 | - | 知识库名称 |
| `query` | string | 是 | - | 检索问题或关键词 |
| `topK` | int | 否 | 3 | 返回结果数量 |

**返回**（JSON 字符串，只含 `title/content/similarity` 三字段，与 Agent 侧一致）：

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

出错时返回 `{"error": "..."}`（不抛异常打断 opencode）。

---

## 环境变量

可在 opencode 配置的 `env` 字段覆盖：

| 变量名 | 默认值 | 说明 |
|---|---|---|
| `VLLM_BASE_URL` | `http://localhost:8090` | Spring Boot 应用地址 |
| `VLLM_RAG_TIMEOUT` | `30` | HTTP 调用超时秒数 |
| `VLLM_RAG_DEFAULT_TOP_K` | `3` | 工具未传 `topK` 时的默认值 |
| `VLLM_RAG_MIN_SIMILARITY` | `0.3` | 与现有 RAG 默认值对齐 |

样例见 `.env.example`。

---

## manage.sh 命令

| 命令 | 用途 |
|---|---|
| `bash manage.sh setup` | 首次安装依赖（创建 `.venv` + pip install） |
| `bash manage.sh test` | 运行 pytest 测试 |
| `bash manage.sh run` | 前台运行 MCP server（调试用，正常由 opencode 拉起） |
| `bash manage.sh check` | 检查环境是否就绪（Python / venv / mcp 包 / 后端连通性） |
| `bash manage.sh clean` | 清理虚拟环境 |

---

## 排错

| 现象 | 排查 |
|---|---|
| opencode 里看不到 `searchKnowledge` 工具 | 是否执行过 `setup`？`command` 是否用了 `.venv/bin/python` 绝对路径？运行 `bash manage.sh check` |
| 工具返回「vllm 后端不可达」 | Spring Boot 是否已启动？`VLLM_BASE_URL` 是否正确？ |
| 检索结果为空（`totalResults=0`） | 知识库名称是否正确？该知识库是否已上传文档？ |
| 启动即崩溃、找不到 `mcp` 包 | 没执行 `setup`，或 `command` 用了系统 `python3` 而非 `.venv/bin/python` |

---

## 原 RAG 是否继续可用

**完全可用。** 三条路径并存、互不干扰，最终都调用同一个 `KnowledgeService.search()`，数据一致：

| 路径 | 入口 | 是否改动 |
|---|---|---|
| 原 web 页面 | Spring Boot HTTP 接口 | 不变 |
| Agent 工具链 | `KnowledgeSearchTool.java` | 不变 |
| opencode | 本 MCP server | 新增 |

回滚方式：删除本目录 + 移除 opencode 的 `mcp.vllm-rag` 配置即可，原 RAG 不受任何影响。
