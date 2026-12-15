# vLLM RAG MCP Server 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现一个独立的 Python MCP server，通过 stdio 协议向 opencode 暴露 `searchKnowledge` 工具，内部通过 HTTP 调用现有 Spring Boot 应用的 `/api/v1/knowledge/search` 接口。

**Architecture:** opencode 通过 stdio 拉起 MCP server 子进程 → MCP server 调用 `httpx.get` 请求 Spring Boot 应用的检索接口 → 字段精简后以 JSON 字符串返回给 LLM。MCP server 是纯协议适配器，零业务逻辑。

**Tech Stack:**
- Python 3.14（固定使用 `/opt/homebrew/bin/python3.14`，系统 `python3` 是 3.9.6 不兼容）
- `mcp` （官方 MCP Python SDK，FastMCP 高层封装）
- `httpx` （同步 HTTP 客户端）
- `pytest` （测试框架，配合 monkeypatch mock httpx）

## Global Constraints

以下约束对每个 Task 都有效，源自设计文档 `docs/superpowers/specs/2026-07-20-vllm-rag-mcp-server-design.md`：

- **不改 Java 项目任何代码**（硬约束，设计文档第 15、26 行）
- **Python 解释器固定**：`/opt/homebrew/bin/python3.14`（设计文档第 118-119 行）
- **依赖隔离**：所有依赖装进 `mcp-servers/rag/.venv/`，opencode 通过 `.venv/bin/python` 绝对路径拉起（设计文档第 121-122 行）
- **HTTP 接口真实参数名**：查询参数是 `kb` 和 `q`（不是 `knowledgeBase` 和 `query`），`topK` 默认 5，`minSim` 默认 0.3（`KnowledgeController.java:174-181`）
- **MCP 工具返回字段**：只保留 `title/content/similarity` 三字段，对齐 `KnowledgeSearchTool.java:93-100`（设计文档第 80-95 行样例）
- **错误以 tool result 返回**：不抛异常打断 opencode（设计文档第 171 行）
- **文件布局**：只有 `server.py` 一个源文件（设计文档第 107 行）
- **manage.sh 风格**：对齐 `benchtest/manage.sh`——头部注释 + 配置区 + 函数式 + case 分发 + 中文 emoji
- **commit 规范**：Conventional Commits（`feat:` / `chore:` / `test:` / `docs:`）

---

## File Structure

实施开始前，最终文件布局如下（每个文件的职责）：

```
vllm/mcp-servers/rag/
├── server.py             # MCP server 主程序（~90 行）
│                         #   - load_config()        读环境变量
│                         #   - call_vllm_search()   HTTP 调用 Spring Boot
│                         #   - searchKnowledge()    MCP 工具（参数校验 + 字段精简 + 错误处理）
│                         #   - FastMCP 注册 + mcp.run() 入口
├── manage.sh             # 项目管理脚本（setup/test/run/check/clean）
├── requirements.txt      # 依赖锁定（mcp, httpx, pytest）
├── .gitignore            # 忽略 .venv/ 等
├── .env.example          # 环境变量样例
├── tests/
│   └── test_server.py    # 单元测试（pytest + monkeypatch）
├── .venv/                # setup 时创建，不入 git
└── README.md             # 使用说明
```

**文件职责边界**（为什么只有单 server.py）：
- 总代码量约 90 行，拆分成 config.py/client.py/server.py 会违反 YAGNI
- 三个函数（load_config、call_vllm_search、searchKnowledge）虽然职责不同，但紧密耦合且改变一起
- 函数级清晰分层已足够可测试（不需要文件级分离）

---

## Task 1: 项目骨架 + manage.sh

**Files:**
- Create: `mcp-servers/rag/requirements.txt`
- Create: `mcp-servers/rag/.gitignore`
- Create: `mcp-servers/rag/.env.example`
- Create: `mcp-servers/rag/manage.sh`

**Interfaces:**
- Consumes: 无（首个 Task）
- Produces:
  - `manage.sh setup` 命令：用 `/opt/homebrew/bin/python3.14` 创建 `.venv/` 并安装 `requirements.txt`
  - `manage.sh test` 命令：运行 `python -m pytest tests/ -v`
  - `manage.sh run` 命令：前台运行 `python server.py`（调试用）
  - `manage.sh check` 命令：检查 Python 解释器、venv、mcp 包、后端连通性
  - `manage.sh clean` 命令：删除 `.venv/`

- [ ] **Step 1: 创建项目目录结构**

```bash
mkdir -p mcp-servers/rag/tests
```

验证目录已创建：

```bash
ls -la mcp-servers/rag/
```

预期：看到 `tests/` 子目录。

- [ ] **Step 2: 创建 requirements.txt**

文件内容（对齐 `benchtest/requirements.txt` 的分组注释 + `>=` 版本风格）：

```
# MCP 协议
mcp>=1.0

# HTTP 客户端
httpx>=0.27

# 测试（仅开发时使用）
pytest>=8.0
```

- [ ] **Step 3: 创建 .gitignore**

文件内容：

```
.venv/
__pycache__/
*.pyc
.pytest_cache/
```

- [ ] **Step 4: 创建 .env.example**

文件内容（对齐设计文档第 6 节环境变量表）：

```
# Spring Boot 应用地址
VLLM_BASE_URL=http://localhost:8090

# HTTP 调用超时秒数
VLLM_RAG_TIMEOUT=30

# 工具未传 topK 时的默认值
VLLM_RAG_DEFAULT_TOP_K=3

# 与现有 RAG 默认值对齐
VLLM_RAG_MIN_SIMILARITY=0.3
```

- [ ] **Step 5: 创建 manage.sh**

参考 `benchtest/manage.sh` 风格（头部注释 + 配置区 + 函数式 + case 分发 + 中文 emoji），但适配 MCP server 场景（无 start/stop/restart——MCP server 由 opencode 拉起，不需要服务管理）。

文件内容：

```bash
#!/bin/bash
# ============================================
# vLLM RAG MCP Server 管理脚本
# 用法:
#   bash manage.sh setup    # 首次安装依赖（创建 .venv + pip install）
#   bash manage.sh test     # 运行 pytest 测试
#   bash manage.sh run      # 前台运行 MCP server（调试用）
#   bash manage.sh check    # 检查环境是否就绪
#   bash manage.sh clean    # 清理虚拟环境
# ============================================

# 配置项（按需修改）
PYTHON_BIN="/opt/homebrew/bin/python3.14"
APP_DIR="$(cd "$(dirname "$0")" && pwd)"
VENV_DIR="$APP_DIR/.venv"

# ============================================
# 以下为脚本逻辑，一般不需要修改
# ============================================

setup() {
    echo "📦 安装依赖..."

    # 1. 检查 Python 解释器
    if [ ! -x "$PYTHON_BIN" ]; then
        echo "❌ Python 解释器不存在: $PYTHON_BIN"
        echo "   请先安装 Python 3.10+: brew install python@3.14"
        exit 1
    fi
    echo "✅ Python 解释器: $PYTHON_BIN ($("$PYTHON_BIN" --version 2>&1))"

    # 2. 创建虚拟环境
    if [ ! -d "$VENV_DIR" ]; then
        "$PYTHON_BIN" -m venv "$VENV_DIR"
        echo "✅ 虚拟环境已创建: $VENV_DIR"
    else
        echo "ℹ️  虚拟环境已存在，跳过创建"
    fi

    # 3. 安装依赖
    . "$VENV_DIR/bin/activate"
    pip install -r requirements.txt -q
    echo "✅ 依赖安装完成"

    echo ""
    echo "📋 下一步:"
    echo "   1. 在 ~/.config/opencode/opencode.json 的 mcp 字段添加配置（见 README.md）"
    echo "   2. 确保 Spring Boot 应用已启动: $VLLM_BASE_URL"
    echo "   3. 运行检查: bash manage.sh check"
}

run_test() {
    if [ ! -d "$VENV_DIR" ]; then
        echo "❌ 虚拟环境不存在，请先执行: bash manage.sh setup"
        exit 1
    fi
    . "$VENV_DIR/bin/activate"
    cd "$APP_DIR"
    python -m pytest tests/ -v
}

run_server() {
    if [ ! -d "$VENV_DIR" ]; then
        echo "❌ 虚拟环境不存在，请先执行: bash manage.sh setup"
        exit 1
    fi
    . "$VENV_DIR/bin/activate"
    cd "$APP_DIR"
    echo "🚀 启动 MCP server（stdio 模式，等待 JSON-RPC 输入，Ctrl+C 退出）..."
    echo "   注意: 正常使用时由 opencode 自动拉起，此命令仅用于调试"
    python server.py
}

check() {
    echo "🔍 环境检查..."
    local ok=true

    # 1. Python 解释器
    if [ -x "$PYTHON_BIN" ]; then
        echo "✅ Python: $PYTHON_BIN ($("$PYTHON_BIN" --version 2>&1))"
    else
        echo "❌ Python 解释器不存在: $PYTHON_BIN"
        ok=false
    fi

    # 2. venv
    if [ -d "$VENV_DIR" ]; then
        echo "✅ 虚拟环境: $VENV_DIR"
    else
        echo "⚠️  虚拟环境不存在，请执行: bash manage.sh setup"
        ok=false
    fi

    # 3. mcp 包
    if [ -d "$VENV_DIR" ]; then
        if "$VENV_DIR/bin/python" -c "import mcp" 2>/dev/null; then
            echo "✅ mcp 包已安装"
        else
            echo "❌ mcp 包未安装，请执行: bash manage.sh setup"
            ok=false
        fi
    fi

    # 4. 后端连通性（可选，不阻塞 setup）
    local base_url="${VLLM_BASE_URL:-http://localhost:8090}"
    if curl -s --max-time 3 "$base_url/api/v1/knowledge/list" >/dev/null 2>&1; then
        echo "✅ 后端可达: $base_url"
    else
        echo "⚠️  后端不可达: $base_url（MCP server 调用时会返回错误提示）"
    fi

    echo ""
    if $ok; then
        echo "🎉 环境就绪！"
    else
        echo "❌ 环境未就绪，请按提示修复后重试"
        exit 1
    fi
}

clean() {
    echo "🧹 清理虚拟环境..."
    rm -rf "$VENV_DIR"
    echo "✅ 已清理 $VENV_DIR"
    echo "   重新创建: bash manage.sh setup"
}

case "$1" in
    setup)  setup ;;
    test)   run_test ;;
    run)    run_server ;;
    check)  check ;;
    clean)  clean ;;
    *)
        echo "用法: bash manage.sh {setup|test|run|check|clean}"
        echo ""
        echo "  setup   首次安装依赖（创建 .venv + pip install）"
        echo "  test    运行 pytest 测试"
        echo "  run     前台运行 MCP server（调试用）"
        echo "  check   检查环境是否就绪（Python/venv/mcp 包/后端连通性）"
        echo "  clean   清理虚拟环境"
        exit 1
        ;;
esac
```

- [ ] **Step 6: 验证 manage.sh setup 能创建 venv**

```bash
cd mcp-servers/rag && bash manage.sh setup
```

预期输出包含：
- `✅ Python 解释器: /opt/homebrew/bin/python3.14 (Python 3.14.x)`
- `✅ 虚拟环境已创建: .../.venv`（或"已存在，跳过创建"）
- `✅ 依赖安装完成`

验证 venv 和依赖：

```bash
ls mcp-servers/rag/.venv/bin/python
mcp-servers/rag/.venv/bin/python -c "import mcp; import httpx; print('ok')"
```

预期：打印 `ok`。

- [ ] **Step 7: 验证 manage.sh check**

```bash
cd mcp-servers/rag && bash manage.sh check
```

预期输出包含 `✅ Python`、`✅ 虚拟环境`、`✅ mcp 包已安装`。后端连通性取决于 Spring Boot 是否运行（`⚠️` 不阻塞）。

- [ ] **Step 8: 验证 .gitignore 生效**

```bash
cd mcp-servers/rag && git status --ignored
```

预期：`.venv/` 出现在 Ignored files 中，不会被提交。

- [ ] **Step 9: Commit**

```bash
git add mcp-servers/rag/requirements.txt mcp-servers/rag/.gitignore mcp-servers/rag/.env.example mcp-servers/rag/manage.sh
git commit -m "chore(mcp-rag): 项目骨架 + manage.sh 脚本

- 创建 mcp-servers/rag/ 目录结构
- requirements.txt 锁定 mcp/httpx/pytest 依赖
- manage.sh 提供 setup/test/run/check/clean 命令
- .gitignore 忽略 .venv/
- .env.example 环境变量样例"
```

---

## Task 2: HTTP 客户端函数 + 配置加载（TDD）

**Files:**
- Create: `mcp-servers/rag/server.py`
- Create: `mcp-servers/rag/tests/test_server.py`

**Interfaces:**
- Consumes: Task 1 的 `.venv`（含 mcp、httpx、pytest）
- Produces:
  - `load_config() -> dict`：返回 `{base_url: str, timeout: float, default_top_k: int, min_similarity: float}`
  - `call_vllm_search(kb: str, query: str, top_k: int, min_similarity: float, base_url: str, timeout: float) -> dict`：调用 Spring Boot `/api/v1/knowledge/search`，返回解析后的 JSON dict

**关键实现决策：**
- HTTP 查询参数用 `kb`、`q`、`topK`、`minSim`（对齐 `KnowledgeController.java:176-179` 的 `@RequestParam`）
- `call_vllm_search` 把 `base_url` 和 `timeout` 作为显式参数（依赖注入），不读全局变量，便于测试
- 不在本 Task 做字段精简——那是 Task 3 的 `searchKnowledge` 的职责

- [ ] **Step 1: 写 load_config 的失败测试**

创建 `mcp-servers/rag/tests/test_server.py`，写入以下内容：

```python
"""server.py 的单元测试。"""

import json

import httpx
import pytest

from server import load_config


# ==================== load_config 测试 ====================

def test_load_config_defaults(monkeypatch):
    """无环境变量时使用默认值。"""
    for key in ("VLLM_BASE_URL", "VLLM_RAG_TIMEOUT",
                "VLLM_RAG_DEFAULT_TOP_K", "VLLM_RAG_MIN_SIMILARITY"):
        monkeypatch.delenv(key, raising=False)

    config = load_config()

    assert config["base_url"] == "http://localhost:8090"
    assert config["timeout"] == 30.0
    assert config["default_top_k"] == 3
    assert config["min_similarity"] == 0.3


def test_load_config_from_env(monkeypatch):
    """环境变量覆盖默认值。"""
    monkeypatch.setenv("VLLM_BASE_URL", "http://example.com:9090")
    monkeypatch.setenv("VLLM_RAG_TIMEOUT", "60")
    monkeypatch.setenv("VLLM_RAG_DEFAULT_TOP_K", "5")
    monkeypatch.setenv("VLLM_RAG_MIN_SIMILARITY", "0.5")

    config = load_config()

    assert config["base_url"] == "http://example.com:9090"
    assert config["timeout"] == 60.0
    assert config["default_top_k"] == 5
    assert config["min_similarity"] == 0.5
```

- [ ] **Step 2: 运行测试验证失败**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：FAIL，错误信息包含 `ModuleNotFoundError: No module named 'server'`（因为 server.py 还没创建）。

- [ ] **Step 3: 创建 server.py 并实现 load_config**

创建 `mcp-servers/rag/server.py`，写入以下内容（仅 load_config 部分，后续 Task 会追加更多函数）：

```python
"""vLLM RAG MCP Server

通过 MCP 协议向 opencode 暴露 vllm 项目的知识库检索能力。
内部通过 HTTP 调用 Spring Boot 应用的 /api/v1/knowledge/search 接口。
"""

import json
import os
from typing import Optional

import httpx
from mcp.server.fastmcp import FastMCP


# ==================== 配置 ====================

def load_config() -> dict:
    """从环境变量加载配置，带默认值。

    对齐设计文档第 6 节环境变量表。
    """
    return {
        "base_url": os.environ.get("VLLM_BASE_URL", "http://localhost:8090"),
        "timeout": float(os.environ.get("VLLM_RAG_TIMEOUT", "30")),
        "default_top_k": int(os.environ.get("VLLM_RAG_DEFAULT_TOP_K", "3")),
        "min_similarity": float(os.environ.get("VLLM_RAG_MIN_SIMILARITY", "0.3")),
    }
```

- [ ] **Step 4: 运行测试验证通过**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：2 passed。

- [ ] **Step 5: 写 call_vllm_search 的失败测试**

在 `mcp-servers/rag/tests/test_server.py` 末尾追加以下内容（含测试辅助类 + 两个测试）：

```python
# ==================== 测试辅助 ====================


class FakeResponse:
    """模拟 httpx.Response 的最小实现。"""

    def __init__(self, status_code: int, json_data: dict):
        self.status_code = status_code
        self._json_data = json_data
        self.text = json.dumps(json_data, ensure_ascii=False)

    def raise_for_status(self):
        if self.status_code >= 400:
            req = httpx.Request("GET", "http://localhost:8090/fake")
            resp = httpx.Response(self.status_code, text=self.text, request=req)
            raise httpx.HTTPStatusError(
                f"HTTP {self.status_code}", request=req, response=resp
            )

    def json(self):
        return self._json_data


# ==================== call_vllm_search 测试 ====================

from server import call_vllm_search


def test_call_vllm_search_success(monkeypatch):
    """正常调用返回解析后的 JSON，查询参数名是 kb/q/topK/minSim。"""

    captured = {}

    def fake_get(url, params=None, timeout=None):
        captured["url"] = url
        captured["params"] = params
        captured["timeout"] = timeout
        return FakeResponse(200, {
            "knowledgeBase": "trading-rules",
            "totalResults": 1,
            "results": [
                {"id": "d1", "title": "风控.pdf", "content": "...",
                 "similarity": 0.87, "chunkIndex": 0}
            ],
        })

    monkeypatch.setattr(httpx, "get", fake_get)

    result = call_vllm_search(
        "trading-rules", "如何止损", 3, 0.3,
        "http://localhost:8090", 30,
    )

    # 验证 HTTP 请求的 URL 和参数名
    assert captured["url"] == "http://localhost:8090/api/v1/knowledge/search"
    assert captured["params"] == {
        "kb": "trading-rules", "q": "如何止损",
        "topK": 3, "minSim": 0.3,
    }
    assert captured["timeout"] == 30

    # 验证返回的 JSON 解析
    assert result["totalResults"] == 1
    assert result["results"][0]["title"] == "风控.pdf"


def test_call_vllm_search_connect_error(monkeypatch):
    """连接失败时抛出 httpx.ConnectError（由上层处理）。"""

    def fake_get(url, params=None, timeout=None):
        raise httpx.ConnectError("Connection refused")

    monkeypatch.setattr(httpx, "get", fake_get)

    with pytest.raises(httpx.ConnectError):
        call_vllm_search("kb", "q", 3, 0.3, "http://localhost:8090", 30)
```

- [ ] **Step 6: 运行测试验证失败**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：新增的 2 个测试 FAIL，错误信息包含 `ImportError: cannot import name 'call_vllm_search'`（前 2 个 load_config 测试仍 PASS）。

- [ ] **Step 7: 实现 call_vllm_search**

在 `mcp-servers/rag/server.py` 的 `load_config` 函数之后追加以下内容：

```python
# ==================== HTTP 客户端 ====================


def call_vllm_search(kb: str, query: str, top_k: int, min_similarity: float,
                     base_url: str, timeout: float) -> dict:
    """调用 Spring Boot /api/v1/knowledge/search 接口。

    查询参数名对齐 KnowledgeController: kb/q/topK/minSim。
    返回后端原始 JSON dict（未做字段精简，精简在 searchKnowledge 中做）。

    Raises:
        httpx.ConnectError / httpx.RequestError: 网络/连接错误
        httpx.HTTPStatusError: 后端返回非 2xx
    """
    resp = httpx.get(
        f"{base_url}/api/v1/knowledge/search",
        params={"kb": kb, "q": query, "topK": top_k, "minSim": min_similarity},
        timeout=timeout,
    )
    resp.raise_for_status()
    return resp.json()
```

- [ ] **Step 8: 运行测试验证通过**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：4 passed。

- [ ] **Step 9: Commit**

```bash
git add mcp-servers/rag/server.py mcp-servers/rag/tests/test_server.py
git commit -m "feat(mcp-rag): 配置加载 + HTTP 客户端函数

- load_config() 从环境变量读取配置（对齐设计文档第 6 节）
- call_vllm_search() 封装对 /api/v1/knowledge/search 的调用
  查询参数名对齐 KnowledgeController: kb/q/topK/minSim
- 单元测试覆盖默认值/环境变量覆盖/正常调用/连接错误"
```

---

## Task 3: searchKnowledge MCP 工具（参数校验 + 字段精简 + 错误处理，TDD）

**Files:**
- Modify: `mcp-servers/rag/server.py`
- Modify: `mcp-servers/rag/tests/test_server.py`

**Interfaces:**
- Consumes:
  - Task 2 的 `load_config()`、`call_vllm_search()`
- Produces:
  - `search_knowledge(knowledge_base: str, query: str, top_k: Optional[int]) -> str`：MCP 工具的**纯逻辑核心**（不带 FastMCP 装饰器，便于直接单元测试），返回 JSON 字符串
  - 语义：参数校验 → 调用 `call_vllm_search` → 字段精简（只留 `title/content/similarity`）→ 结构化 JSON；任何异常都转成 `{"error": ...}` 字符串返回，绝不抛出

**关键实现决策：**
- **工具逻辑与 MCP 装饰器分离**：把核心逻辑写成普通函数 `search_knowledge()`，Task 4 再用 `@mcp.tool()` 薄封装。这样单元测试无需拉起 MCP runtime，直接调函数即可（对齐 Global Constraints「函数级清晰分层已足够可测试」）。
- **返回字段精简对齐 `KnowledgeSearchTool.java:93-106`**：外层 `{knowledgeBase, query, totalResults, results}`，`results[]` 只保留 `title/content/similarity` 三字段（丢弃后端返回的 `id`、`chunkIndex`）。
- **错误语义对齐设计文档第 8 节**：
  - `knowledgeBase`/`query` 为空 → 直接返回 `{"error": ...}`，**不发 HTTP**
  - `httpx.ConnectError`/`RequestError`（后端不可达） → `{"error": "vllm 后端不可达: <原因>"}`
  - `httpx.HTTPStatusError`（非 2xx） → `{"error": "检索失败: <状态码+body>"}`
  - 后端返回的业务错误体（`{"error": ...}`，如 KnowledgeController 的 `error("查询参数 q 不能为空")`）→ **透传** 该 error
  - 知识库不存在/为空 → 透传后端的 `{"totalResults": 0, "results": []}`
- **JSON 序列化**：`json.dumps(..., ensure_ascii=False)`，保证中文内容可读。
- **topK 默认值处理**：`top_k is None` 时用 `load_config()["default_top_k"]`；`min_similarity` 始终取 config 值（工具不暴露该参数，对齐设计文档工具只有 3 个参数）。

- [ ] **Step 1: 写参数校验的失败测试**

在 `mcp-servers/rag/tests/test_server.py` 末尾追加以下内容：

```python
# ==================== search_knowledge 测试 ====================

from server import search_knowledge


def test_search_knowledge_empty_kb_no_http(monkeypatch):
    """knowledgeBase 为空时直接返回错误，不发 HTTP。"""

    def boom(*args, **kwargs):
        raise AssertionError("不应发起 HTTP 请求")

    monkeypatch.setattr(httpx, "get", boom)

    out = json.loads(search_knowledge("", "如何止损", None))
    assert "error" in out


def test_search_knowledge_empty_query_no_http(monkeypatch):
    """query 为空时直接返回错误，不发 HTTP。"""

    def boom(*args, **kwargs):
        raise AssertionError("不应发起 HTTP 请求")

    monkeypatch.setattr(httpx, "get", boom)

    out = json.loads(search_knowledge("trading-rules", "   ", None))
    assert "error" in out
```

- [ ] **Step 2: 运行测试验证失败**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：新增 2 个测试 FAIL，错误信息包含 `ImportError: cannot import name 'search_knowledge'`（前 4 个测试仍 PASS）。

- [ ] **Step 3: 写正常检索 + 字段精简的失败测试**

在 `mcp-servers/rag/tests/test_server.py` 末尾追加以下内容：

```python
def test_search_knowledge_success_field_slim(monkeypatch):
    """正常检索：只保留 title/content/similarity，丢弃 id/chunkIndex。"""

    def fake_get(url, params=None, timeout=None):
        return FakeResponse(200, {
            "knowledgeBase": "trading-rules",
            "query": "如何止损",
            "totalResults": 1,
            "results": [
                {"id": "d1", "title": "风控.pdf", "content": "止损位应设置在...",
                 "similarity": 0.8731, "chunkIndex": 0}
            ],
        })

    monkeypatch.setattr(httpx, "get", fake_get)

    out = json.loads(search_knowledge("trading-rules", "如何止损", None))

    assert out["knowledgeBase"] == "trading-rules"
    assert out["query"] == "如何止损"
    assert out["totalResults"] == 1
    assert out["results"] == [
        {"title": "风控.pdf", "content": "止损位应设置在...", "similarity": 0.8731}
    ]
    # 精简掉的字段不应出现
    assert "id" not in out["results"][0]
    assert "chunkIndex" not in out["results"][0]


def test_search_knowledge_default_top_k(monkeypatch):
    """top_k 为 None 时使用配置默认值（3）。"""
    for key in ("VLLM_RAG_DEFAULT_TOP_K",):
        monkeypatch.delenv(key, raising=False)

    captured = {}

    def fake_get(url, params=None, timeout=None):
        captured["params"] = params
        return FakeResponse(200, {"totalResults": 0, "results": []})

    monkeypatch.setattr(httpx, "get", fake_get)

    search_knowledge("kb", "q", None)
    assert captured["params"]["topK"] == 3


def test_search_knowledge_explicit_top_k(monkeypatch):
    """显式传 top_k 时透传该值。"""

    captured = {}

    def fake_get(url, params=None, timeout=None):
        captured["params"] = params
        return FakeResponse(200, {"totalResults": 0, "results": []})

    monkeypatch.setattr(httpx, "get", fake_get)

    search_knowledge("kb", "q", 7)
    assert captured["params"]["topK"] == 7


def test_search_knowledge_empty_kb_result(monkeypatch):
    """知识库不存在/为空：透传 totalResults=0，不报错。"""

    def fake_get(url, params=None, timeout=None):
        return FakeResponse(200, {
            "knowledgeBase": "nope", "query": "q",
            "totalResults": 0, "results": [],
        })

    monkeypatch.setattr(httpx, "get", fake_get)

    out = json.loads(search_knowledge("nope", "q", None))
    assert out["totalResults"] == 0
    assert out["results"] == []
    assert "error" not in out
```

- [ ] **Step 4: 写错误处理的失败测试**

在 `mcp-servers/rag/tests/test_server.py` 末尾追加以下内容：

```python
def test_search_knowledge_backend_unreachable(monkeypatch):
    """后端不可达（ConnectError）→ 返回 '后端不可达' 错误，不抛异常。"""

    def fake_get(url, params=None, timeout=None):
        raise httpx.ConnectError("Connection refused")

    monkeypatch.setattr(httpx, "get", fake_get)

    out = json.loads(search_knowledge("kb", "q", None))
    assert "error" in out
    assert "后端不可达" in out["error"]


def test_search_knowledge_http_error(monkeypatch):
    """后端返回非 2xx → 返回 '检索失败' 错误，含状态码。"""

    def fake_get(url, params=None, timeout=None):
        return FakeResponse(500, {"message": "Internal Server Error"})

    monkeypatch.setattr(httpx, "get", fake_get)

    out = json.loads(search_knowledge("kb", "q", None))
    assert "error" in out
    assert "检索失败" in out["error"]
    assert "500" in out["error"]


def test_search_knowledge_passthrough_backend_error(monkeypatch):
    """后端返回业务错误体 {"error": ...} → 透传该 error。"""

    def fake_get(url, params=None, timeout=None):
        return FakeResponse(200, {"error": "查询参数 q 不能为空"})

    monkeypatch.setattr(httpx, "get", fake_get)

    out = json.loads(search_knowledge("kb", "q", None))
    assert out.get("error") == "查询参数 q 不能为空"
```

- [ ] **Step 5: 运行测试验证失败**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：新增测试全部 FAIL（`ImportError: cannot import name 'search_knowledge'`），已有 4 个测试仍 PASS。

- [ ] **Step 6: 实现 search_knowledge**

在 `mcp-servers/rag/server.py` 的 `call_vllm_search` 函数之后追加以下内容：

```python
# ==================== 工具核心逻辑 ====================


def search_knowledge(knowledge_base: str, query: str,
                     top_k: Optional[int] = None) -> str:
    """从本地知识库中检索与问题相关的文档（纯逻辑，无 MCP 装饰器）。

    参数校验 → 调用后端 → 字段精简（只留 title/content/similarity）→ JSON 字符串。
    所有错误都以 {"error": ...} 的 JSON 字符串返回，绝不抛异常。
    """
    # 1. 参数校验（不发 HTTP）
    if not knowledge_base or not knowledge_base.strip():
        return json.dumps({"error": "knowledgeBase 参数不能为空"},
                          ensure_ascii=False)
    if not query or not query.strip():
        return json.dumps({"error": "query 参数不能为空"},
                          ensure_ascii=False)

    config = load_config()
    top_k = top_k if top_k is not None else config["default_top_k"]

    # 2. 调用后端
    try:
        data = call_vllm_search(
            knowledge_base, query, top_k, config["min_similarity"],
            config["base_url"], config["timeout"],
        )
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.ReadTimeout) as e:
        return json.dumps({"error": f"vllm 后端不可达: {e}"},
                          ensure_ascii=False)
    except httpx.HTTPStatusError as e:
        return json.dumps(
            {"error": f"检索失败: {e.response.status_code} {e.response.text}"},
            ensure_ascii=False,
        )
    except httpx.RequestError as e:
        return json.dumps({"error": f"vllm 后端不可达: {e}"},
                          ensure_ascii=False)

    # 3. 透传后端业务错误
    if isinstance(data, dict) and "error" in data:
        return json.dumps({"error": data["error"]}, ensure_ascii=False)

    # 4. 字段精简（只留 title/content/similarity，对齐 KnowledgeSearchTool.java）
    items = []
    for r in data.get("results", []):
        items.append({
            "title": r.get("title"),
            "content": r.get("content"),
            "similarity": r.get("similarity"),
        })

    result = {
        "knowledgeBase": knowledge_base,
        "query": query,
        "totalResults": len(items),
        "results": items,
    }
    return json.dumps(result, ensure_ascii=False)
```

- [ ] **Step 7: 运行测试验证全部通过**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：13 passed（load_config×2 + call_vllm_search×2 + search_knowledge×9）。

- [ ] **Step 8: Commit**

```bash
git add mcp-servers/rag/server.py mcp-servers/rag/tests/test_server.py
git commit -m "feat(mcp-rag): searchKnowledge 工具核心逻辑

- search_knowledge() 实现参数校验/字段精简/错误处理
- 返回字段对齐 KnowledgeSearchTool: 只留 title/content/similarity
- 错误语义对齐设计文档第 8 节：空参数不发 HTTP、后端不可达、
  非 2xx、透传后端业务错误
- 工具逻辑与 MCP 装饰器分离，便于纯函数单元测试
- 单元测试覆盖 9 个场景（校验/精简/默认 topK/空库/各类错误）"
```

---

## Task 4: FastMCP 注册 + stdio 入口

**Files:**
- Modify: `mcp-servers/rag/server.py`

**Interfaces:**
- Consumes:
  - Task 3 的 `search_knowledge()` 核心逻辑
- Produces:
  - `FastMCP` 实例 `mcp`（server 名称 `vllm-rag`）
  - `@mcp.tool()` 装饰的 `searchKnowledge` 工具（薄封装，直接委托 `search_knowledge()`）
  - `if __name__ == "__main__": mcp.run()` stdio 入口

**关键实现决策：**
- **工具名用 `searchKnowledge`（驼峰）**：与设计文档第 4 节、Agent 工具链的工具名一致。FastMCP 默认用函数名，因此工具函数直接命名 `searchKnowledge`（内部委托给蛇形的 `search_knowledge()` 核心逻辑）。
- **参数名对齐设计文档第 4 节**：`knowledgeBase`、`query`、`topK`（驼峰，面向 LLM）。
- **docstring 即工具描述**：FastMCP 用函数 docstring 作为 tool description，参数用 type hints + docstring。描述文案对齐 `KnowledgeSearchTool.java:38` 的中文说明，让 opencode 侧和 Agent 侧的工具语义一致。
- **`mcp.run()` 默认 stdio**：无需显式指定 transport（设计文档第 3 节：只支持 stdio）。
- **入口不做额外初始化**：`load_config()` 在每次工具调用时读取（Task 3 已实现），因此进程启动时不需要预加载配置——保持冷启动快、避免启动期因环境问题崩溃。

- [ ] **Step 1: 写入口可导入的冒烟测试**

在 `mcp-servers/rag/tests/test_server.py` 末尾追加以下内容（验证 mcp 实例与工具注册存在，不拉起 runtime）：

```python
# ==================== MCP 注册冒烟测试 ====================

def test_mcp_instance_exists():
    """server 模块暴露名为 vllm-rag 的 FastMCP 实例。"""
    import server
    assert hasattr(server, "mcp")
    assert server.mcp.name == "vllm-rag"


def test_searchknowledge_tool_registered():
    """searchKnowledge 工具已注册到 mcp。"""
    import asyncio
    import server
    tools = asyncio.run(server.mcp.list_tools())
    names = [t.name for t in tools]
    assert "searchKnowledge" in names
```

> 说明：`list_tools()` 是 FastMCP 的异步方法，用 `asyncio.run` 驱动即可，无需启动 stdio 传输。若目标 mcp SDK 版本的内省 API 不同，允许调整为等价的注册断言（如检查 `mcp._tool_manager` 中的工具名），但断言语义（工具名为 `searchKnowledge`）不变。

- [ ] **Step 2: 运行测试验证失败**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：新增 2 个测试 FAIL（`AttributeError: module 'server' has no attribute 'mcp'`），已有 13 个测试仍 PASS。

- [ ] **Step 3: 实现 FastMCP 注册 + 入口**

在 `mcp-servers/rag/server.py` 末尾（`search_knowledge` 之后）追加以下内容：

```python
# ==================== MCP 注册 ====================

mcp = FastMCP("vllm-rag")


@mcp.tool()
def searchKnowledge(knowledgeBase: str, query: str,
                    topK: Optional[int] = None) -> str:
    """从本地知识库中检索与问题相关的文档。

    知识库包含用户上传的文档（PDF/Word/TXT/Markdown 等），
    经过分块和向量化后可通过语义检索。

    Args:
        knowledgeBase: 知识库名称
        query: 检索的问题或关键词
        topK: 返回结果数量，默认 3
    """
    return search_knowledge(knowledgeBase, query, topK)


# ==================== 入口 ====================

if __name__ == "__main__":
    mcp.run()
```

- [ ] **Step 4: 运行测试验证全部通过**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：15 passed。

- [ ] **Step 5: 冒烟验证 stdio server 能启动并列出工具**

用 JSON-RPC 握手 + `tools/list` 请求验证 server 能正常拉起（模拟 opencode 冷启动，对齐设计文档验证标准第 1 条）：

```bash
cd mcp-servers/rag
printf '%s\n%s\n%s\n' \
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"smoke","version":"0"}}}' \
  '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
  '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' \
  | .venv/bin/python server.py
```

预期：stdout 输出的 JSON-RPC 响应中包含 `"name":"searchKnowledge"`。（进程在 stdin EOF 后退出；若阻塞则 Ctrl+C。）

> 若上面的手动握手在当前 SDK 版本下不便验证，可退化为 `.venv/bin/python -c "import server; print(server.mcp.name)"` 确认模块可加载、实例存在，工具注册以 Step 4 的单元测试为准。

- [ ] **Step 6: Commit**

```bash
git add mcp-servers/rag/server.py mcp-servers/rag/tests/test_server.py
git commit -m "feat(mcp-rag): FastMCP 注册 + stdio 入口

- 注册名为 vllm-rag 的 FastMCP 实例
- searchKnowledge 工具（驼峰参数 knowledgeBase/query/topK）薄封装核心逻辑
- docstring 作为工具描述，语义对齐 Agent 侧 KnowledgeSearchTool
- mcp.run() 提供 stdio 入口，由 opencode 拉起
- 新增 MCP 注册冒烟测试"
```

---

## Task 5: README + opencode 接入配置 + .env 说明

**Files:**
- Create: `mcp-servers/rag/README.md`

**Interfaces:**
- Consumes:
  - Task 1-4 完成的 `manage.sh`、`server.py`、`.env.example`
- Produces:
  - 面向使用者的完整接入文档（安装 → 配置 opencode → 验证 → 排错）

**关键实现决策：**
- README 是唯一的对外文档（设计文档第 5 节文件布局要求）。
- 必须显式强调设计文档第 7 节的两个「关键点」：
  1. opencode 的 `command` 必须用 `.venv/bin/python` **绝对路径**（系统 `python3` 是 3.9.6 不兼容）
  2. 首次使用前**必须** `bash manage.sh setup`，否则 opencode 拉起进程会因找不到 `mcp` 包立即崩溃
- opencode 配置 JSON 直接复制设计文档第 7 节的样例（路径已是本机绝对路径）。

- [ ] **Step 1: 创建 README.md**

创建 `mcp-servers/rag/README.md`，包含以下章节：

1. **简介**：一句话说明——把 vllm 的知识库检索能力通过 MCP 暴露给 opencode。
2. **前置条件**：
   - Python 3.10+（本机固定 `/opt/homebrew/bin/python3.14`）
   - Spring Boot 应用已在 `http://localhost:8090` 运行
3. **安装**：
   ```bash
   cd vllm/mcp-servers/rag
   bash manage.sh setup
   bash manage.sh check   # 确认环境就绪
   ```
4. **接入 opencode**：在 `~/.config/opencode/opencode.json` 的 `mcp` 字段添加（直接引用设计文档第 7 节 JSON），并用醒目提示强调两个「关键点」。
5. **可用工具**：`searchKnowledge(knowledgeBase, query, topK?)`——参数表 + 返回样例（引用设计文档第 4 节）。
6. **环境变量**：引用设计文档第 6 节表格，说明可在 opencode 配置的 `env` 字段覆盖。
7. **manage.sh 命令**：`setup/test/run/check/clean` 各自用途。
8. **排错**：
   - opencode 里看不到工具 → 检查是否 `setup`、`command` 路径是否绝对路径、`bash manage.sh check`
   - 工具返回「后端不可达」→ 检查 Spring Boot 是否启动、`VLLM_BASE_URL` 是否正确
   - 检索结果为空 → 确认知识库名称正确、知识库已上传文档
9. **不改动原 RAG 的说明**：引用设计文档第 9 节——web 页面 / Agent 工具链 / opencode 三条路径并存，数据一致。

- [ ] **Step 2: 校验 README 中的 opencode 配置 JSON 合法**

```bash
cd mcp-servers/rag
# 从 README 中复制 mcp 配置片段到临时文件后校验（或直接目测）
.venv/bin/python -c "import json,sys; json.load(open('/tmp/opencode-mcp-snippet.json'))" && echo "JSON OK"
```

预期：`JSON OK`（或人工确认 JSON 语法正确、路径为绝对路径且指向 `.venv/bin/python`）。

- [ ] **Step 3: Commit**

```bash
git add mcp-servers/rag/README.md
git commit -m "docs(mcp-rag): README 接入文档

- 安装（manage.sh setup/check）
- opencode 接入配置（绝对路径 .venv/bin/python + 首次必须 setup）
- searchKnowledge 工具参数/返回样例
- 环境变量说明、manage.sh 命令、排错、原 RAG 并存说明"
```

---

## Task 6: 端到端验证（对齐设计文档第 11 节验证标准）

**Files:**
- 无（仅验证，可能微调 server.py / 文档修 bug）

**Interfaces:**
- Consumes: Task 1-5 全部产物 + 运行中的 Spring Boot 应用
- Produces: 设计文档第 11 节 6 个验证场景全部通过的确认

**前置条件：**
- Spring Boot 应用已启动（`http://localhost:8090`），且至少有一个已上传文档的知识库（用于「正常检索」场景）。
- 已执行 `bash manage.sh setup`。

- [ ] **Step 1: 全量单元测试通过**

```bash
cd mcp-servers/rag && bash manage.sh test
```

预期：15 passed，0 failed。

- [ ] **Step 2: 环境检查通过（含后端连通性）**

```bash
cd mcp-servers/rag && bash manage.sh check
```

预期：`✅ Python`、`✅ 虚拟环境`、`✅ mcp 包已安装`、`✅ 后端可达`，最后 `🎉 环境就绪！`。

- [ ] **Step 3: 验证场景 1——冷启动（工具列表出现 searchKnowledge）**

复用 Task 4 Step 5 的 JSON-RPC 握手命令，确认 `tools/list` 返回包含 `searchKnowledge`。
（或在 opencode 中重启后，确认 MCP server `vllm-rag` 已连接、工具可见。）

预期：✅ 工具列表包含 `searchKnowledge`。

- [ ] **Step 4: 验证场景 2——正常检索（返回非空 results）**

对真实运行的后端做一次端到端检索（用已存在、含文档的知识库名和相关 query）：

```bash
cd mcp-servers/rag
.venv/bin/python -c "
import server
print(server.search_knowledge('<真实知识库名>', '<相关问题>', 3))
"
```

预期：返回 JSON `totalResults > 0`，`results[]` 每项含 `title/content/similarity` 三字段（无 `id`/`chunkIndex`）。

- [ ] **Step 5: 验证场景 3——空知识库（totalResults=0，不报错）**

```bash
cd mcp-servers/rag
.venv/bin/python -c "
import server
print(server.search_knowledge('__不存在的知识库__', '任意问题', 3))
"
```

预期：返回 `{"totalResults": 0, "results": []}`（透传后端语义），无 `error` 字段，进程正常退出。

- [ ] **Step 6: 验证场景 4——参数校验（空参数不发 HTTP，返回结构化错误）**

```bash
cd mcp-servers/rag
.venv/bin/python -c "
import server
print(server.search_knowledge('', 'q', None))
print(server.search_knowledge('kb', '  ', None))
"
```

预期：两次都返回 `{"error": "...参数不能为空"}`（此场景无需后端，由单元测试 + 此处双重确认）。

- [ ] **Step 7: 验证场景 5——后端不可达**

停止 Spring Boot 应用（或临时指向错误端口），再调用：

```bash
cd mcp-servers/rag
VLLM_BASE_URL="http://localhost:9" .venv/bin/python -c "
import server
print(server.search_knowledge('kb', 'q', None))
"
```

预期：返回 `{"error": "vllm 后端不可达: ..."}`，进程正常退出（不抛异常、不打断）。恢复 Spring Boot 后再继续。

- [ ] **Step 8: 验证场景 6——回归（原 RAG 三条路径不变）**

确认未改动任何 Java 代码：

```bash
git diff --name-only HEAD~5 -- 'vllm/src/**/*.java'
```

预期：**无输出**（本期所有改动都在 `mcp-servers/rag/` 下，`src/` 的 Java 代码零改动）。

再手动确认（对齐设计文档第 9 节）：
- 原 web 页面 RAG 检索正常（浏览器操作）
- Agent 工具链 `searchKnowledge` 行为不变（`GET /api/v1/knowledge/search` 直接请求返回结构一致）

```bash
curl -s "http://localhost:8090/api/v1/knowledge/search?kb=<真实知识库名>&q=<相关问题>&topK=3" | .venv/bin/python -m json.tool
```

预期：HTTP 接口返回结构与既有一致（含 `id/title/content/similarity/chunkIndex`），证明后端未受影响。

- [ ] **Step 9: 验证清单归档（可选）**

在 PR 描述或 commit body 中勾选设计文档第 11 节 6 个场景的通过状态。

- [ ] **Step 10: 最终 Commit（如有验证期微调）**

```bash
# 仅当验证过程中修了 bug / 文档才需要
git add mcp-servers/rag/
git commit -m "test(mcp-rag): 端到端验证通过（设计文档第 11 节 6 场景）"
```

---

## 完成标准（Definition of Done）

全部满足才算本计划完成：

- [ ] Task 1-6 所有 Step 的 checkbox 均勾选
- [ ] `bash manage.sh test` → 15 passed
- [ ] `bash manage.sh check` → 🎉 环境就绪（后端运行时）
- [ ] 设计文档第 11 节 6 个验证场景全部通过
- [ ] `git diff` 确认 Java 代码零改动（硬约束）
- [ ] opencode 中 `vllm-rag` MCP server 已连接、`searchKnowledge` 可调用并返回真实检索结果
- [ ] README 完整，新人按文档可独立完成安装与接入

## 风险与回滚

| 风险 | 缓解 / 回滚 |
|---|---|
| mcp SDK 版本 API 与计划中的内省方法不一致（Task 4 Step 1） | 冒烟测试允许退化为等价断言；工具注册以运行时 `tools/list` 为准 |
| `/opt/homebrew/bin/python3.14` 不存在 | `manage.sh setup/check` 已显式检测并给出 `brew install python@3.14` 提示 |
| opencode 拉起时报找不到 `mcp` 包 | README 已强调首次必须 `setup`；`command` 用 `.venv/bin/python` 绝对路径 |
| 后端接口参数/字段未来变更 | 参数名/字段集中在 `call_vllm_search` 与 `search_knowledge`，单元测试会立即暴露不一致 |
| 回滚 | 本期改动全部隔离在 `mcp-servers/rag/` 目录 + opencode 配置；删除该目录并移除 opencode `mcp.vllm-rag` 配置即可完全回滚，原 RAG 不受任何影响 |
