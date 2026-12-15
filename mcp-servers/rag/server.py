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


def call_vllm_list(base_url: str, timeout: float) -> dict:
    """调用 Spring Boot /api/v1/knowledge/list 接口，列出所有知识库。"""
    resp = httpx.get(f"{base_url}/api/v1/knowledge/list", timeout=timeout)
    resp.raise_for_status()
    return resp.json()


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

    # 5. 检索为空时，主动拉取可用知识库清单，帮助调用方（LLM）自我纠正
    #    后端在空结果时也会返回 availableKnowledgeBases，这里优先用后端的；
    #    若后端未返回（老版本），则主动调一次 list 接口
    if len(items) == 0:
        available = data.get("availableKnowledgeBases")
        if available is None:
            try:
                list_data = call_vllm_list(config["base_url"], config["timeout"])
                available = list_data.get("knowledgeBases", [])
            except Exception:
                available = []
        result["availableKnowledgeBases"] = available
        result["hint"] = ("未找到匹配内容。可能是知识库名称不准确（后端已做多级模糊匹配）。"
                          "可用知识库见 availableKnowledgeBases，请确认后重试。")

    return json.dumps(result, ensure_ascii=False)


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


@mcp.tool()
def listKnowledgeBases() -> str:
    """列出所有可用的知识库名称。

    在调用 searchKnowledge 前，如果不确定知识库的确切名称，
    建议先调用此工具查看可用列表，避免因名称不准确导致检索失败。
    后端已对库名做多级模糊匹配（子串包含、忽略口语尾词等），但仍建议先确认。
    """
    config = load_config()
    try:
        data = call_vllm_list(config["base_url"], config["timeout"])
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.ReadTimeout) as e:
        return json.dumps({"error": f"vllm 后端不可达: {e}"}, ensure_ascii=False)
    except httpx.HTTPStatusError as e:
        return json.dumps({"error": f"列出知识库失败: {e.response.status_code} {e.response.text}"},
                          ensure_ascii=False)
    except httpx.RequestError as e:
        return json.dumps({"error": f"vllm 后端不可达: {e}"}, ensure_ascii=False)

    if isinstance(data, dict) and "error" in data:
        return json.dumps({"error": data["error"]}, ensure_ascii=False)

    return json.dumps({
        "knowledgeBases": data.get("knowledgeBases", []),
        "count": data.get("count", 0),
    }, ensure_ascii=False)


# ==================== 入口 ====================

if __name__ == "__main__":
    mcp.run()
