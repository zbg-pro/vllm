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
    echo "   2. 确保 Spring Boot 应用已启动: ${VLLM_BASE_URL:-http://localhost:8090}"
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
