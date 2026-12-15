"""BGE Reranker FastAPI 服务（TEI /rerank 契约兼容）

原生 arm64 跑，不依赖 Docker。模型从本地路径加载。
与 HuggingFace TEI 的 /rerank 接口契约一致，RerankService.java 无需修改。

启动：
    cd mcp-servers/reranker
    python3 -m venv .venv
    source .venv/bin/activate
    pip install -r requirements.txt
    python server.py

或用 manage.sh（见后）。
"""

import os
import time
import logging
from typing import List, Optional

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field
import torch
from transformers import AutoModelForSequenceClassification, AutoTokenizer

# ==================== 配置 ====================

MODEL_PATH = os.environ.get(
    "RERANKER_MODEL_PATH",
    "/Users/zhanglin/IdeaProjects/vfund/vllm/models/bge-reranker-v2-m3",
)
PORT = int(os.environ.get("RERANKER_PORT", "8008"))
# Apple Silicon 用 MPS 加速；CPU 回退
DEVICE = "mps" if torch.backends.mps.is_available() else "cpu"
# reranker 用 float32 更稳；mps 上某些算子对 float16 支持不全
DTYPE = torch.float32
MAX_LENGTH = int(os.environ.get("RERANKER_MAX_LENGTH", "512"))

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
)
log = logging.getLogger("reranker")

# ==================== 模型加载（启动时一次性）====================

log.info("Loading model from %s (device=%s, dtype=%s)", MODEL_PATH, DEVICE, DTYPE)
t0 = time.time()

tokenizer = AutoTokenizer.from_pretrained(MODEL_PATH)
model = AutoModelForSequenceClassification.from_pretrained(
    MODEL_PATH,
    torch_dtype=DTYPE,
).to(DEVICE)
model.eval()

log.info("Model loaded in %.2fs", time.time() - t0)

# ==================== API ====================

app = FastAPI(title="BGE Reranker", version="1.0")


class RerankRequest(BaseModel):
    """与 TEI /rerank 契完全一致。

    - query: 查询文本
    - texts: 候选文本列表
    - raw_scores: 是否返回原始 logits（False 时做 sigmoid 归一化到 0-1）
    - return_text: 是否在响应里带回 text（TEI 兼容字段，默认 False）
    - truncate: 是否截断超长文本（默认 True）
    """
    query: str
    texts: List[str]
    raw_scores: bool = False
    return_text: bool = False
    truncate: bool = True


class RerankResultItem(BaseModel):
    index: int
    score: float
    text: Optional[str] = None


@app.get("/health")
def health():
    return {"status": "ok", "model": MODEL_PATH, "device": DEVICE}


@app.post("/rerank")
def rerank(req: RerankRequest):
    if not req.texts:
        raise HTTPException(status_code=400, detail="texts cannot be empty")

    t0 = time.time()

    # 构造 [query, text] 配对
    pairs = [[req.query, t] for t in req.texts]

    with torch.no_grad():
        inputs = tokenizer(
            pairs,
            padding=True,
            truncation=req.truncate,
            max_length=MAX_LENGTH,
            return_tensors="pt",
        ).to(DEVICE)
        logits = model(**inputs).logits.view(-1).float()

    # bge-reranker 的 logits 范围较大，默认 sigmoid 到 [0,1] 便于上游比较
    if req.raw_scores:
        scores = logits.cpu().tolist()
    else:
        scores = torch.sigmoid(logits).cpu().tolist()

    # 按 score 降序排列
    indexed = sorted(
        [{"index": i, "score": s} for i, s in enumerate(scores)],
        key=lambda x: x["score"],
        reverse=True,
    )

    if req.return_text:
        for item in indexed:
            item["text"] = req.texts[item["index"]]

    elapsed_ms = (time.time() - t0) * 1000
    log.info(
        "Reranked %d candidates in %dms (query=%s...)",
        len(req.texts), int(elapsed_ms), req.query[:30],
    )
    return indexed


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="0.0.0.0", port=PORT, log_level="info")
