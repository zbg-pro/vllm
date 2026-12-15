#!/bin/bash
# 项目专用启动脚本 - 显式指定 JDK 17，不影响系统全局 JAVA_HOME
# 使用方法:
#   ./run.sh dev      # 开发模式 mvn spring-boot:run
#   ./run.sh jar      # 打包后用 JDK 17 运行 fat jar
#   ./run.sh status   # 检查 JDK 配置

JDK17_HOME="/Users/zhanglin/Library/Java/JavaVirtualMachines/ms-17.0.18/Contents/Home"

if [ ! -d "$JDK17_HOME" ]; then
  echo "JDK 17 未找到: $JDK17_HOME"
  echo "用 /usr/libexec/java_home -V 查看本地 JDK"
  exit 1
fi

export JAVA_HOME="$JDK17_HOME"
export PATH="$JAVA_HOME/bin:$PATH"

case "${1:-dev}" in
  dev)
    echo "启动开发模式 (JDK $(java -version 2>&1 | head -1))"
    mvn spring-boot:run
    ;;
  jar)
    echo "打包并运行 fat jar"
    mvn clean package -DskipTests || exit 1
    "$JAVA_HOME/bin/java" -jar target/vllm.jar
    ;;
  status)
    echo "JAVA_HOME=$JAVA_HOME"
    java -version
    ;;
  *)
    echo "用法: ./run.sh [dev|jar|status]"
    exit 1
    ;;
esac
