#!/bin/bash
# ============================================
# VLLM 全量构建脚本
# 1. 编译前端 (Vue 3)
# 2. 拷贝前端产物到后端 static 目录
# 3. Maven 打包 (跳过测试)
# ============================================
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "${SCRIPT_DIR}"

echo "========================================"
echo " VLLM 全量构建"
echo "========================================"

# Step 1: 编译前端
echo ""
echo "[1/3] 编译前端 (npm run build)..."
cd chat-ui
npm run build
cd ..

# Step 2: 拷贝前端产物到 static 目录
echo ""
echo "[2/3] 拷贝前端产物到 static 目录..."
rm -rf src/main/resources/static/*
cp -r chat-ui/dist/* src/main/resources/static/
echo "  -> 已拷贝到 src/main/resources/static/"

# Step 3: Maven 打包
echo ""
echo "[3/3] Maven 打包 (mvn package -DskipTests)..."
mvn clean package -DskipTests

echo ""
echo "========================================"
echo " 构建完成!"
echo " 产物: target/vllm.jar"
echo " 分发包: target/vllm-thin-bin.tar.gz"
echo "         target/vllm-fat-bin.tar.gz"
echo "========================================"
