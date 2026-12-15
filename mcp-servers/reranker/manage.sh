#!/usr/bin/env bash
# Reranker 服务管理脚本
#
# 用法：
#   ./manage.sh setup     安装依赖（首次使用）
#   ./manage.sh start     前台启动（看日志）
#   ./manage.sh start-bg  后台启动
#   ./manage.sh stop      停止
#   ./manage.sh restart   重启
#   ./manage.sh status    查看状态
#   ./manage.sh logs      查看后台日志
#   ./manage.sh health    健康检查

set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR"

VENV_DIR="$SCRIPT_DIR/.venv"
PID_FILE="$SCRIPT_DIR/.reranker.pid"
LOG_FILE="$SCRIPT_DIR/reranker.log"
DEFAULT_MODEL="/Users/zhanglin/IdeaProjects/vfund/vllm/models/bge-reranker-v2-m3"

# 激活 venv（如果存在）
activate_venv() {
  if [ -f "$VENV_DIR/bin/activate" ]; then
    source "$VENV_DIR/bin/activate"
  fi
}

# ==================== 命令 ====================

cmd_setup() {
  echo ">>> 创建虚拟环境..."
  python3 -m venv "$VENV_DIR"
  activate_venv
  echo ">>> 安装依赖（torch 较大，约 200MB，请耐心等待）..."
  pip install --upgrade pip
  pip install -r requirements.txt
  echo ">>> ✅ 安装完成"
}

cmd_start() {
  activate_venv
  export RERANKER_MODEL_PATH="${RERANKER_MODEL_PATH:-$DEFAULT_MODEL}"
  export RERANKER_PORT="${RERANKER_PORT:-8008}"
  echo ">>> 启动 reranker (model=$RERANKER_MODEL_PATH, port=$RERANKER_PORT)"
  echo ">>> Ctrl+C 停止"
  python server.py
}

cmd_start_bg() {
  activate_venv
  if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "⚠️ 已有进程运行: PID $(cat "$PID_FILE")"
    exit 1
  fi
  export RERANKER_MODEL_PATH="${RERANKER_MODEL_PATH:-$DEFAULT_MODEL}"
  export RERANKER_PORT="${RERANKER_PORT:-8008}"
  nohup python server.py > "$LOG_FILE" 2>&1 &
  PID=$!
  echo "$PID" > "$PID_FILE"
  echo ">>> ✅ 后台启动 PID $PID"
  echo ">>> 日志: $LOG_FILE"
  echo ">>> 等待 8 秒..."
  sleep 8
  cmd_health || echo ">>> 服务可能还在启动中，查日志: ./manage.sh logs"
}

cmd_stop() {
  if [ ! -f "$PID_FILE" ]; then
    echo ">>> 未找到 PID 文件，可能没运行"
    exit 0
  fi
  PID=$(cat "$PID_FILE")
  if kill -0 "$PID" 2>/dev/null; then
    kill "$PID"
    sleep 2
    if kill -0 "$PID" 2>/dev/null; then
      echo ">>> 强制终止..."
      kill -9 "$PID"
    fi
    echo ">>> ✅ 已停止"
  else
    echo ">>> 进程不存在"
  fi
  rm -f "$PID_FILE"
}

cmd_restart() {
  cmd_stop || true
  sleep 1
  cmd_start_bg
}

cmd_status() {
  if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "✅ 运行中 (PID $(cat "$PID_FILE"))"
  else
    echo "❌ 未运行"
  fi
}

cmd_logs() {
  tail -f "$LOG_FILE"
}

cmd_health() {
  PORT="${RERANKER_PORT:-8008}"
  curl -sS --max-time 3 "http://localhost:$PORT/health" || echo "❌ 不可达"
  echo ""
}

# ==================== 入口 ====================

case "${1:-help}" in
  setup)     cmd_setup ;;
  start)     cmd_start ;;
  start-bg)  cmd_start_bg ;;
  stop)      cmd_stop ;;
  restart)   cmd_restart ;;
  status)    cmd_status ;;
  logs)      cmd_logs ;;
  health)    cmd_health ;;
  *)
    grep -E '^#|^  ' "$0" | head -20
    exit 1
    ;;
esac
