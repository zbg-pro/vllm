#!/bin/bash
# ============================================
# VLLM Gateway — Fat Jar 启动脚本
# ============================================
# Fat jar: 所有依赖已内嵌, java -jar 直接运行
# 外部配置: 若 conf/application.yml 存在则自动加载
#
# 用法:
#   ./start-fat.sh [端口]
#   ./start-fat.sh          # 默认端口 8090
#   ./start-fat.sh 9090     # 自定义端口
#
# 代理开关: 改下面 PROXY_ENABLED 即可，true 开启 / false 关闭
# ============================================

# ---- 代理配置（按需开关）----
PROXY_ENABLED=true
PROXY_HOST=127.0.0.1
PROXY_PORT=7890
PROXY_OPTS=""
if [ "${PROXY_ENABLED}" = "true" ]; then
    PROXY_OPTS="-Dhttp.proxyHost=${PROXY_HOST} -Dhttp.proxyPort=${PROXY_PORT} -Dhttps.proxyHost=${PROXY_HOST} -Dhttps.proxyPort=${PROXY_PORT}"
    echo "[INFO] HTTP proxy enabled: ${PROXY_HOST}:${PROXY_PORT}"
fi

APP_NAME="vllm"
APP_PORT=${1:-8090}

# 获取脚本所在目录，切换到打包根目录（脚本在 bin/ 下）
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "${SCRIPT_DIR}/.." || { echo "[ERROR] Cannot find package root"; exit 1; }
PKG_ROOT="$(pwd)"

echo "[INFO] Package root: ${PKG_ROOT}"

APP_JAR="${PKG_ROOT}/${APP_NAME}.jar"

# 检查 jar 是否存在
if [ ! -f "${APP_JAR}" ]; then
    echo "[ERROR] Jar not found: ${APP_JAR}"
    exit 1
fi

# 创建日志目录
mkdir -p "${PKG_ROOT}/logs"

# 外部配置文件
CONFIG_OPTS=""
if [ -f "${PKG_ROOT}/conf/application.yml" ]; then
    CONFIG_OPTS="--spring.config.additional-location=${PKG_ROOT}/conf/"
    echo "[INFO] Using external config: ${PKG_ROOT}/conf/application.yml"
fi

# JVM 参数 (可根据需要调整)
JVM_OPTS="-Xms256m -Xmx512m -XX:+UseG1GC"

echo "[INFO] Starting VLLM Gateway (fat jar) on port ${APP_PORT}"
java ${JVM_OPTS} ${PROXY_OPTS} -jar ${APP_JAR} \
    ${CONFIG_OPTS} \
    --server.port=${APP_PORT} \
    > "${PKG_ROOT}/logs/console.log" 2>&1 &

PID=$!
echo "[INFO] PID: ${PID}"
echo ${PID} > "${PKG_ROOT}/logs/.pid"
