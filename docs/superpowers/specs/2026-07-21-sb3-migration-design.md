# 设计文档：JDK 17 + Spring Boot 3.3.5 迁移

- **状态**：已批准（brainstorming 完成，待写实施计划）
- **日期**：2026-07-22
- **稳定基线**：commit `5a5eb64`（feat(rag): 新增rerank精排功能并优化知识库检索）
- **作者**：brainstorming 协作产出
- **关联子项目**：子项目 1（升级）；子项目 2（Lucene + HanLP + 混合检索）将在本子项目验收后单独 brainstorm

---

## 一、背景与目标

### 1.1 起因

为引入 Lucene + HanLP 实现 BM25 + Dense 混合检索（子项目 2），需要：
- Lucene 9.5+ 要求 JDK 17+（当前项目 JDK 11，最高只能用 Lucene 9.4.2）
- HanLP portable 兼容 JDK 8+，无障碍，但希望跟上现代 Java 生态

经 brainstorming 决策，将工作分解为两个独立子项目，**先完成升级（子项目 1）并验收，再启动混合检索（子项目 2）**。

### 1.2 目标

| 目标 | 验收标准 |
|------|---------|
| 升级 JDK 11 → 17 | 编译通过、启动通过、所有现有功能正常 |
| 升级 Spring Boot 2.7.18 → 3.3.5 | 同上，且 Spring Banner 显示 3.3.5 |
| 依赖对齐 SB 3.3.5 BOM | Jackson 由 BOM 管（2.17.x），Hutool/Tika 小版本升级 |
| JDK 与其他项目隔离 | 系统 JAVA_HOME 保持 11，本项目用 17，互不影响 |
| 不引入新功能 | 业务逻辑改动为 0 行 |

### 1.3 非目标（本次不做）

- Spring Boot 3.x 的新特性启用（虚拟线程、Observability 等）
- 子项目 2（Lucene + HanLP + 混合检索）—— 验收后单独 brainstorm
- 自动化测试补全 —— 采用手动验收清单（见第三节）

---

## 二、改动总览

### 2.1 升级前后对比

```
┌─────────────────────────────────────┐    ┌─────────────────────────────────────┐
│         现状（升级前）              │    │         目标（升级后）              │
├─────────────────────────────────────┤    ├─────────────────────────────────────┤
│ JDK:        11                      │ →  │ JDK:        17                      │
│ Spring Boot: 2.7.18 (已 EOL)        │ →  │ Spring Boot: 3.3.5 (LTS 候选)      │
│ Lombok:     1.18.34                 │ →  │ Lombok:     1.18.34 (不变)          │
│ Jackson:    2.15.3 (手动)           │ →  │ Jackson:    2.17.x (BOM 管)         │
│ Hutool:     5.8.25                  │ →  │ Hutool:     5.8.33                  │
│ Tika:       2.9.2                   │ →  │ Tika:       2.9.5                   │
│ PDFBox:     2.0.31                  │ →  │ PDFBox:     2.0.31 (不变)           │
│ OkHttp:     4.12.0                  │ →  │ OkHttp:     4.12.0 (不变)           │
│ javax.annotation.PostConstruct × 7  │ →  │ jakarta.annotation.PostConstruct × 7│
│ javax.validation.constraints × 2    │ →  │ jakarta.validation.constraints × 2  │
└─────────────────────────────────────┘    └─────────────────────────────────────┘
```

### 2.2 改动文件清单（完整，共 11 个 + 2 个新建）

| 类别            | 文件                                                             | 改动                                                                                                                        |
| ------------- | -------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------- |
| **构建配置**      | `pom.xml`                                                      | java.version 11→17 / SB 2.7.18→3.3.5 / 删 jackson.version / Hutool & Tika 升小版本 / maven-compiler-plugin source/target 11→17 |
| **import 替换** | `service/AgentOrchestrator.java`                               | `javax.annotation.PostConstruct` → `jakarta.annotation.PostConstruct`                                                     |
|               | `service/ToolRegistry.java`                                    | 同上                                                                                                                        |
|               | `service/AiGatewayService.java`                                | 同上                                                                                                                        |
|               | `provider/OpenAiCompatibleProvider.java`                       | 同上                                                                                                                        |
|               | `service/PromptTemplateService.java`                           | 同上                                                                                                                        |
|               | `service/QdrantVectorStore.java`                               | 同上                                                                                                                        |
|               | `provider/wenxin/WenxinProvider.java`                          | 同上                                                                                                                        |
|               | `model/ChatRequest.java`                                       | `javax.validation.constraints.{NotBlank,NotNull}` → `jakarta.validation.constraints.{NotBlank,NotNull}`                   |
| **环境配置**      | IntelliJ Project SDK 11→17 / Maven Runner JRE 17               | 本地操作（不改代码）                                                                                                                |
| **启动脚本（新建）**  | `run.sh`                                                       | 项目专用启动脚本，显式指定 JDK 17                                                                                                      |
| **文档（新建）**    | `docs/superpowers/specs/2026-07-21-sb3-migration-design.md`    | 本 spec                                                                                                                    |
| **验收清单（新建）**  | `docs/superpowers/specs/sb3-migration-acceptance-checklist.md` | 第三节产出                                                                                                                     |

### 2.3 关键事实

- **代码改动量**：9 处机械替换（约 30 分钟）
- **业务逻辑改动**：**0** 行
- **新引入依赖**：0 个（保持现有依赖树）
- **配置文件改动**：0（application.yml 不需要改，项目未用 SB3 改名的配置如 spring.redis）
- **构建工具兼容**：maven-assembly-plugin 3.7.1 ✓ / maven-compiler-plugin 3.11.0+ ✓（SB 3.3.5 自带）
- **javax.* 使用核查**：仅 9 处（7 个 PostConstruct + 2 个 validation），无 Servlet/JPA/JDBC

---

## 三、执行计划（commit 分阶段）

采用"一次性升级 + 分阶段 commit"策略：一次性完成所有代码改动，但 git commit 分阶段，每步可独立 revert。

### 阶段 0：准备工作（不 commit）

```bash
# 1. 创建安全网分支（不删，留作应急回滚）
git branch backup-pre-sb3-migration 5a5eb64

# 2. 创建升级工作分支
git checkout -b chore/sb3-migration

# 3. 确认本地 JDK 17 可用（已知有 ms-17.0.18）
/usr/libexec/java_home -v 17
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
java -version   # 应显示 17.0.18

# 4. 记录升级前依赖树（留底对比）
mvn dependency:tree > /tmp/deps-before.txt

# 5. IntelliJ: File → Project Structure → SDK 选 17
#            File → Settings → Build → Compiler → Java Compiler → 17
```

### 阶段 1：升 JDK 11 → 17（保持 SB 2.7.18）

**改动**：
- `pom.xml` 第 22 行：`<java.version>11</java.version>` → `<java.version>17</java.version>`
- `pom.xml` 第 142-143 行：maven-compiler-plugin 的 `<source>11</source><target>11</target>` → `17`

**验证**：
```bash
mvn clean compile -q          # 编译通过
mvn spring-boot:run           # 启动成功（到 "Started LlmApplication"）
curl localhost:8090/api/v1/health   # 返回 UP
```

**提交**：
```bash
git add pom.xml
git commit -m "chore(build): upgrade JDK 11 → 17

保持 Spring Boot 2.7.18（已官方支持 JDK 17）。
为后续 SB 3.3.5 迁移铺垫基础环境。"
```

### 阶段 2：升 SB 2.7.18 → 3.3.5 + javax → jakarta

**改动**：
- `pom.xml` 第 10 行：SB parent version `2.7.18` → `3.3.5`
- 9 个 `.java` 文件的 import 替换（机械操作，可用 IDE 批量替换）：

| 文件 | 替换 |
|------|------|
| `service/AgentOrchestrator.java:14` | `javax.annotation.PostConstruct` → `jakarta.annotation.PostConstruct` |
| `service/ToolRegistry.java:9` | 同上 |
| `service/AiGatewayService.java:13` | 同上 |
| `provider/OpenAiCompatibleProvider.java:16` | 同上 |
| `service/PromptTemplateService.java:7` | 同上 |
| `service/QdrantVectorStore.java:12` | 同上 |
| `provider/wenxin/WenxinProvider.java:21` | 同上 |
| `model/ChatRequest.java:5` | `javax.validation.constraints.NotBlank` → `jakarta.validation.constraints.NotBlank` |
| `model/ChatRequest.java:6` | `javax.validation.constraints.NotNull` → `jakarta.validation.constraints.NotNull` |

**验证**：
```bash
mvn clean compile -q          # 编译通过
mvn spring-boot:run           # 启动成功（注意观察日志是否报错）
curl localhost:8090/api/v1/health
```

**提交**：
```bash
git add pom.xml src/main/java/**/*.java
git commit -m "chore(build): upgrade Spring Boot 2.7.18 → 3.3.5

- 升级 SB parent 2.7.18 → 3.3.5 (LTS 候选)
- 9 处 javax.* → jakarta.* 机械替换
  - javax.annotation.PostConstruct × 7
  - javax.validation.constraints.{NotBlank,NotNull} × 2 (ChatRequest)
- 项目未使用 Servlet/JPA/JDBC，无业务逻辑改动"
```

### 阶段 3：依赖版本调整（对齐 SB 3.3.5 BOM）

**改动**：
- `pom.xml` 第 26 行：**删除** `<jackson.version>2.15.3</jackson.version>` 属性
- `pom.xml` 第 67-68 行：**删除** `<version>${jackson.version}</version>`（让 BOM 管，自动升到 2.17.x）
- `pom.xml` 第 25 行：`<hutool.version>5.8.25</hutool.version>` → `5.8.33`
- `pom.xml` 第 96, 101 行：Tika `2.9.2` → `2.9.5`
- PDFBox / OkHttp / Lombok：**保持不变**

**验证**：
```bash
mvn clean compile -q          # 编译通过
mvn dependency:tree -Dincludes=com.fasterxml.jackson  # 确认 Jackson 2.17.x
mvn spring-boot:run           # 启动 + JSON 序列化正常
```

**提交**：
```bash
git add pom.xml
git commit -m "chore(deps): align with Spring Boot 3.3.5 BOM

- Jackson: 删除手动版本 2.15.3，让 SB BOM 管（自动 2.17.x）
- Hutool: 5.8.25 → 5.8.33 (bug 修复，无 breaking)
- Tika: 2.9.2 → 2.9.5 (PDF 解析 bug 修复)
- PDFBox / OkHttp / Lombok: 保持不变（避免 breaking change）"
```

### 阶段 4：手动验收 + 合并

**执行第三节验收清单**（逐项跑），全通过后：

```bash
git checkout master
git merge --no-ff chore/sb3-migration -m "merge: SB 3.3.5 migration complete"
git tag v1.1.0-sb3                # 打标签作为新基线
git branch -D chore/sb3-migration
# backup-pre-sb3-migration 分支保留，3 个月后确认稳定再删
```

### 执行守则

- **每个阶段独立验证**：编译 + 启动 + 健康检查，三关都过才进下一步
- **失败立即停止**：用 `git reset --hard HEAD~1` 回退最近一个 commit，分析后再试
- **不跨阶段混改**：阶段 1 不动 SB，阶段 2 不动依赖版本，阶段 3 不动 import
- **保留 backup-pre-sb3-migration**：应急回滚 `git reset --hard 5a5eb64`

---

## 四、验收清单（手动验收 B）

升级完成后**必须逐项确认**才能算"子项目 1 完成"。清单同时持久化到 `sb3-migration-acceptance-checklist.md`。

### 0. 启动验证（基础）

| # | 检查项 | 操作 | 期望结果 |
|---|--------|------|---------|
| 0.1 | JDK 版本 | `./run.sh status` | 显示 `17.0.18` |
| 0.2 | 编译 | `mvn clean compile -q` | 无错误（deprecation 警告可接受） |
| 0.3 | 启动 | IntelliJ Debug `LlmApplication` | 控制台无 stack trace，到 "Started LlmApplication in X seconds" |
| 0.4 | Spring 版本 | 启动日志 Spring Banner | 显示 `Spring Boot 3.3.5` 或更高 |
| 0.5 | 健康检查 | `curl localhost:8090/api/v1/health` | `{"status":"UP"}` |

### 1. Chat 模块（核心功能）

| #   | 检查项                | 操作               | 期望结果                       |
| --- | ------------------ | ---------------- | -------------------------- |
| 1.1 | Provider 列表        | 前端切换 provider 下拉 | 至少能看到 qwen/openai/deepseek |
| 1.2 | 非流式 Chat           | 前端发送一条消息         | 正常响应（关 SSE 回退）             |
| 1.3 | 流式 SSE Chat        | 前端发送一条消息         | 流式输出，逐字显示                  |
| 1.4 | 至少 1 个 provider 可用 | 用 qwen3:8b 实测    | 端到端响应正常                    |
| 1.5 | Jackson 序列化        | 检查请求/响应 JSON     | 字段名正确（小驼峰）、时间格式正常          |

### 2. Knowledge 模块（文档管理）

| # | 检查项 | 操作 | 期望结果 |
|---|--------|------|---------|
| 2.1 | 列出知识库 | `GET /api/v1/knowledge/list` 或前端 | 显示已有库（明朝那些事等） |
| 2.2 | 文档上传 PDF | 前端上传一个 PDF（用 Tika 解析） | 解析成功、分块入库 |
| 2.3 | 文档上传 TXT | 前端上传一个 TXT | 解析成功、分块入库 |
| 2.4 | 搜索 | `POST /api/v1/knowledge/search` | 返回 chunks，相似度分数正常 |
| 2.5 | 删除知识库 | 删除一个测试库 | 成功删除 |
| 2.6 | Tika 兼容性 | 重点测 PDF（PDFBox 未升级，Tika 升级到 2.9.5） | 解析无异常 |

### 3. RAG 模块（核心场景）

| # | 检查项 | 操作 | 期望结果 |
|---|--------|------|---------|
| 3.1 | RAG 对话 | 前端问"明朝第 3 个皇帝是谁" | 流式回答，带 `[参考资料 n]` 标注 |
| 3.2 | 检索结果展示 | 检查参考资料列表 | 显示来源 + 相似度 |
| 3.3 | 模糊匹配 | 输入"明朝那些事儿"（带"儿"） | 匹配到"明朝那些事"知识库 |
| 3.4 | Embedding 一致性校验 | 切换 embeddingProvider 测一下 | 不一致时返回空 + 提示 |
| 3.5 | 多轮对话（修过的 bug） | 连问两轮 | 第二轮不复述第一轮答案 |
| 3.6 | 专注当前问题（新规则） | 连问朱高炽和朱瞻基 | 答朱瞻基时不复述朱高炽 |

### 4. Agent 模块（工具调用）

| # | 检查项 | 操作 | 期望结果 |
|---|--------|------|---------|
| 4.1 | Agent 启动 | 前端进入 Agent 视图 | 正常加载 |
| 4.2 | 工具列表 | 查看注册的工具 | 至少显示 Knowledge 工具 |
| 4.3 | 工具调用 | 触发一次知识库查询工具 | 工具正常执行 |

### 5. 外部依赖连通性

| # | 检查项 | 操作 | 期望结果 |
|---|--------|------|---------|
| 5.1 | Ollama 连接 | 调用任意 chat | Ollama :11434 正常 |
| 5.2 | Qdrant 连接 | Knowledge 搜索 | Qdrant :6333 正常 |
| 5.3 | Reranker 连接 | 触发 RAG rerank | Reranker :8008 正常 |
| 5.4 | Redis 连接 | 检查启动日志 | Redis 连接成功（或优雅降级） |

### 6. 回归重点（之前修过的功能）

| # | 检查项 | 操作 | 期望结果 |
|---|--------|------|---------|
| 6.1 | buildContext 规则 1 | 检查 RAG 回答是否专注当前问题 | 规则 1 在新 prompt 中存在 |
| 6.2 | ragChat.js 历史修复 | 连续两轮 RAG 对话 | 第二轮只答当前问题 |
| 6.3 | Reranker 精排 | 查看检索结果顺序 | bge-reranker 排序生效 |
| 6.4 | 模糊库名匹配 | "明朝那些事儿"→匹配 | 匹配成功 |

### 验收判定

- **全通过** → 子项目 1 完成，可进入子项目 2 brainstorming
- **有失败项** → 用 `git reset --hard HEAD~1` 回退，分析问题
- **大部分通过 + 个别非关键失败** → 评估是否可以接受并补丁

---

## 五、错误处理与回滚

### 5.1 已识别的潜在风险（按概率排序）

| 风险 | 概率 | 影响 | 应对 |
|------|------|------|------|
| Jackson 2.15→2.17 序列化行为细微差异 | 中 | 低 | 验收 1.5 重点测 JSON 序列化 |
| Tika 2.9.2→2.9.5 PDF 解析异常 | 低 | 中 | 验收 2.6 重点测 PDF 上传 |
| Lombok 1.18.34 + SB 3.3.5 注解处理器冲突 | 低 | 高 | IntelliJ 升级 Lombok 插件到最新 |
| Spring WebFlux API 隐式破坏 | 低 | 中 | 验收 1.x 系列覆盖 |
| Logback 配置不兼容（如用了 logback.xml） | 低 | 低 | 验收 0.3 启动日志正常 |
| Redis 配置 key 改名 | 已排除 | — | 项目未用 spring.redis |

### 5.2 每阶段失败回滚

| 阶段 | 失败现象 | 回滚命令 | 影响范围 |
|------|---------|---------|---------|
| 阶段 1 | 编译失败 | `git reset --hard 5a5eb64` | 仅本项目 |
| 阶段 2 | 启动失败 / ClassNotFound | `git reset --hard HEAD~1`（回到阶段 1） | 仅本项目 |
| 阶段 3 | Jackson 行为异常 | `git reset --hard HEAD~1`（回到阶段 2） | 仅本项目 |
| 验收 | 某项失败无法修复 | `git checkout backup-pre-sb3-migration` | 仅本项目 |

**关键：所有回滚不影响系统 JDK 11 全局配置，不影响其他 IntelliJ 项目**。

### 5.3 常见报错对照表

| 报错 | 原因 | 解决 |
|------|------|------|
| `java: error: release version 17 not supported` | 编译器是 JDK 11 | IntelliJ Maven Runner JRE 设为 17 |
| `NoSuchMethodError: javax.servlet.*` | 残留 javax 引用 | grep 全项目找遗漏的 `import javax.` |
| `ClassNotFoundException: jakarta.validation.*` | validation starter 没引 | 检查 spring-boot-starter-validation 在 pom |
| `Cannot find annotation processor Lombok` | 注解处理器版本冲突 | IntelliJ Lombok 插件升级到最新 |
| `java.lang.UnsupportedClassVersionError` | 运行的 java 是 11 | 用 `./run.sh jar` 而非系统 java |
| Jackson `InvalidDefinitionException` | 序列化配置差异 | 检查 ChatResponse 等模型的注解 |

### 5.4 应急预案

**最坏情况**：升级后核心功能大面积失效、定位无果。

```bash
# 1. 立即回滚到稳定节点
git checkout master
git reset --hard 5a5eb64

# 2. 清理 Maven 本地缓存（如果怀疑是缓存问题）
rm -rf ~/.m2/repository/org/springframework

# 3. IntelliJ: File → Invalidate Caches / Restart

# 4. 重新编译验证
mvn clean compile
mvn spring-boot:run

# 5. 如果还是不行，启动 backup-pre-sb3-migration 分支单独排查
git checkout backup-pre-sb3-migration
```

---

## 六、JDK 切换指南（本项目专用）

### 6.1 隔离策略

**方案 A：IntelliJ per-project + 项目内启动脚本**

```
系统 JAVA_HOME:      11（保持不变，其他项目、命令行默认）
本项目 IntelliJ:     17（IDE 项目级配置）
本项目命令行:        run.sh 显式 export JAVA_HOME=17
其他 IntelliJ 项目:  各自的 SDK 配置（互不影响）
```

### 6.2 IntelliJ 一次性配置（仅本项目）

```
1. File → Project Structure (⌘;) → Project
     Project SDK:        选 17 (ms-17.0.18)
     Language level:     17 - Sealed types, always-strict floating-point

2. File → Project Structure → Modules → Sources
     Language level: 17 (项目继承，一般无需单独设)

3. File → Settings (⌘,) → Build, Execution, Deployment →
   Build Tools → Maven → Runner
     JRE: Project SDK (默认) 或显式选 17

4. File → Settings → Build, Execution, Deployment →
   Compiler → Java Compiler
     Project bytecode version: 17
     Per-module bytecode version: 17
```

**Run/Debug 自动继承 Project SDK**：设置完成后，日常点 `LlmApplication` 主类的绿色虫子图标 Debug 启动，自动用 JDK 17，无需额外操作。

### 6.3 项目内启动脚本 `run.sh`

放在项目根目录，显式指定 JDK 17，不影响系统全局 JAVA_HOME：

```bash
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
```

### 6.4 三种启动方式汇总（升级后）

| 启动方式 | JDK 来源 | 操作 |
|---------|---------|------|
| **IntelliJ Debug（日常）** | IntelliJ Project SDK = 17 | 点虫子图标，自动用 17 |
| **命令行 mvn dev** | `run.sh` 显式 export JAVA_HOME | `./run.sh dev` |
| **命令行 java -jar** | `run.sh` 显式指定 java 路径 | `./run.sh jar` |
| **系统其他项目** | 系统 JAVA_HOME = 11（不变） | 完全不受影响 |

### 6.5 故障排查

| 现象 | 原因 | 解决 |
|------|------|------|
| IntelliJ 启动报 "source 17 需要 JDK 17" | Maven Runner JRE 没设为 17 | 见 6.2 第 3 步 |
| `java -jar` 报 UnsupportedClassVersionError | 用了系统 java（11）而非 17 | 用 `./run.sh jar` |
| 其他 IntelliJ 项目受影响 | 不应发生（per-project） | 检查其他项目的 Project SDK 设置 |

---

## 七、术语表

| 术语 | 含义 |
|------|------|
| **稳定基线** | `5a5eb64` commit，升级前的安全回滚锚点 |
| **backup 分支** | `backup-pre-sb3-migration`，指向 5a5eb64，永不删除 |
| **工作分支** | `chore/sb3-migration`，升级期间的工作分支 |
| **阶段 commit** | JDK / SB / 依赖 三个独立 commit，失败可精确 revert |
| **per-project SDK** | IntelliJ 项目级 SDK 配置，每个项目独立 |
