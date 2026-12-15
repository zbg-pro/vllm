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
