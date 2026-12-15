# VLLM Gateway 打包与部署说明

## 打包命令

```bash
cd vllm && mvn package -DskipTests
```

产出物在 `vllm/target/` 目录下：

| 文件 | 说明 |
|------|------|
| `vllm.jar` | Fat jar (可执行, 依赖内嵌, 32M) |
| `vllm.jar.original` | Thin jar (只含项目 class, 不含依赖) |
| `vllm-fat-bin.tar.gz` | Fat jar 分发包 (jar + conf + bin + static) |
| `vllm-thin-bin.tar.gz` | Thin jar 分发包 (thin jar + lib + conf + bin + static) |

## 瘦 jar vs Fat jar 选择

| 维度 | Fat Jar | Thin Jar |
|------|---------|----------|
| 启动方式 | `java -jar vllm.jar` (简单) | `java -cp vllm.jar.original:lib/* MainClass` (需指定 classpath) |
| 升级依赖 | 需重新打包整个 jar | 只替换 `lib/` 下对应的依赖 jar |
| 单独更新配置 | 不支持更新内嵌的配置 | `conf/` 外部化，随时修改 |
| 部署复杂度 | 一个文件即可 | 需完整目录结构 (jar + lib + conf) |
| 适用场景 | 快速部署、Docker 镜像 | 需要灵活替换依赖或配置 |

**建议**：对于 vllm 这种轻量网关服务，**推荐 Fat Jar**。部署简单，升级时重新打一个 jar 即可。如果需要频繁修改配置而不重启，两者都支持外部配置文件覆盖。

## 分发包目录结构

### Fat jar 分发包 (`vllm-fat-bin.tar.gz`)

```
vllm/
├── vllm.jar              # 可执行 fat jar
├── conf/
│   └── application.yml   # 外部配置 (可选, 会覆盖 jar 内配置)
├── bin/
│   ├── start-fat.sh      # Fat jar 启动脚本
│   ├── start-thin.sh     # Thin jar 启动脚本 (备用)
│   └── stop.sh           # 停止脚本
└── static/               # 前端静态资源 (如有)
```

### Thin jar 分发包 (`vllm-thin-bin.tar.gz`)

```
vllm/
├── vllm.jar.original     # 项目瘦 jar (只含项目 class)
├── lib/                  # 第三方依赖 (~50个 jar)
├── conf/
│   └── application.yml   # 外部配置
├── bin/
│   ├── start-fat.sh
│   ├── start-thin.sh
│   └── stop.sh
└── static/
```

## 部署与启动

### 解压

```bash
# Fat jar 分发包
tar xzf vllm-fat-bin.tar.gz
cd vllm

# 或 Thin jar 分发包
tar xzf vllm-thin-bin.tar.gz
cd vllm
```

### 启动

```bash
# Fat jar 启动 (推荐)
./bin/start-fat.sh           # 默认端口 8090
./bin/start-fat.sh 9090      # 自定义端口

# Thin jar 启动
./bin/start-thin.sh           # 默认端口 8090
./bin/start-thin.sh 9090      # 自定义端口
```

### 停止

```bash
./bin/stop.sh
```

### 外部配置覆盖

两种启动方式都支持外部配置文件覆盖。将 `application.yml` 放在 `conf/` 目录下，启动脚本会自动检测并加载：

```bash
# Fat jar: 通过 spring.config.additional-location
# Thin jar: 通过 -Dspring.config.additional-location JVM 参数
```

也可手动指定配置路径：

```bash
# Fat jar 手动指定
java -jar vllm.jar --spring.config.additional-location=./conf/

# Thin jar 手动指定
java -Dspring.config.additional-location=./conf/ -cp "vllm.jar.original:lib/*" org.vtrade.llm.LlmApplication
```

### 关键配置项 (`application.yml`)

```yaml
server:
  port: 8090                    # 服务端口

spring:
  redis:
    host: ${REDIS_HOST:localhost}  # Redis 地址 (会话记忆)
    port: ${REDIS_PORT:6379}

vllm:
  default-provider: qwen        # 默认 AI 提供商
  session:
    enabled: true               # 是否启用会话记忆
    ttl-minutes: 120            # 会话过期时间
```

环境变量覆盖示例：

```bash
export REDIS_HOST=redis.prod.internal
export QWEN_API_KEY=sk-xxxx
./bin/start-fat.sh
```

## 前端集成部署

将前端打包产物集成到后端，由 Spring Boot 统一提供静态文件服务：

```bash
cd chat-ui && npm run build
rm -rf ../src/main/resources/static/*
cp -r dist/* ../src/main/resources/static/
cd .. && mvn package -DskipTests   # 重新打包，前端资源会包含在 jar 内
```

## Docker 部署 (Fat jar)

```dockerfile
FROM eclipse-temurin:11-jre
WORKDIR /app
COPY target/vllm-fat-bin.tar.gz .
RUN tar xzf vllm-fat-bin.tar.gz && rm vllm-fat-bin.tar.gz
EXPOSE 8090
CMD ["./bin/start-fat.sh"]
```