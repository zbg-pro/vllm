#!/bin/bash
# ============================================
# Qdrant 向量数据库 - 一键启动脚本
# ============================================
# 用途：RAG 知识库的向量持久化存储
#
# 启动后访问：
#   - REST API: http://localhost:6333
#   - Web UI:   http://localhost:6333/dashboard
#
# 数据持久化在 ./qdrant_data 目录
# ============================================

set -e

QDRANT_DIR="$(dirname "$0")/qdrant_data"
mkdir -p "$QDRANT_DIR"

echo "=== Qdrant 向量数据库启动 ==="
echo "数据目录: $QDRANT_DIR"
echo ""

# 检查是否已有 qdrant 容器在运行
if docker ps --filter "name=qdrant" --filter "status=running" | grep -q qdrant; then
    echo "[INFO] Qdrant 容器已在运行"
    docker ps --filter "name=qdrant" --filter "status=running" --format "  容器ID: {{.ID}}  状态: {{.Status}}  端口: {{.Ports}}"
    echo ""
    echo "Web UI: http://localhost:6333/dashboard"
    echo "REST API: http://localhost:6333"
    exit 0
fi

# 清理旧容器（如果存在但已停止）
if docker ps -a --filter "name=qdrant" | grep -q qdrant; then
    echo "[INFO] 清理旧的 qdrant 容器..."
    # docker rm -f qdrant 2>/dev/null || true
fi

echo "[INFO] 启动 Qdrant 容器..."
docker run -d \
    --name qdrant \
    -p 6333:6333 \
    -p 6334:6334 \
    -v "$QDRANT_DIR:/qdrant/storage" \
    -e QDRANT__LOG_LEVEL=INFO \
    qdrant/qdrant:latest

echo ""
echo "=== Qdrant 启动完成 ==="
echo "Web UI:   http://localhost:6333/dashboard"
echo "REST API: http://localhost:6333"
echo "数据目录: $QDRANT_DIR"
echo ""
echo "=== 在 vllm 中启用 Qdrant ==="
echo "方式1: 环境变量"
echo "  export VECTOR_STORE_TYPE=qdrant"
echo "  export QDRANT_URL=http://localhost:6333"
echo ""
echo "方式2: 修改 application.yml"
echo "  vllm:"
echo "    rag:"
echo "      vector-store-type: qdrant"
echo ""
echo "=== 停止 Qdrant ==="
echo "  docker stop qdrant && docker rm qdrant"
