#!/bin/bash
# 获取脚本所在目录，切换到打包根目录
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "${SCRIPT_DIR}/.." || { echo "[ERROR] Cannot find package root"; exit 1; }
PKG_ROOT="$(pwd)"

if [ -f "${PKG_ROOT}/logs/.pid" ]; then
  PID=$(cat "${PKG_ROOT}/logs/.pid")
  if kill -0 "$PID" 2>/dev/null; then
    echo "Stopping VLLM Gateway, PID: $PID"
    kill $PID
    rm -f "${PKG_ROOT}/logs/.pid"
  else
    echo "Process not running"
    rm -f "${PKG_ROOT}/logs/.pid"
  fi
else
  echo "No PID file found"
fi
