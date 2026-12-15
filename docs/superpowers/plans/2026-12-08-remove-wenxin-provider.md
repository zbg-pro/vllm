# 摘除 wenxinProvider 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 彻底删除百度文心一言 Provider 的全部代码、配置、前端入口与文档引用，其余 Provider 行为不变。

**Architecture:** `WenxinProvider` 是 `@Component` + `@ConditionalOnProperty` 装配的独立 `AiProvider` 实现，`AiGatewayService` 通过 `getBeansOfType` 自动收集——删除组件后注册表自动收敛，网关零改动。删除枚举值 `ModelProvider.WENXIN`（`fromCode` 无调用方）与专属配置字段 `LlmProperties.ProviderConfig.secretKey`（仅文心读取）。

**Tech Stack:** Java 11 / Spring Boot 2.7.18 / WebFlux / Vue 3 chat-ui / Maven

**Spec:** `docs/superpowers/specs/2026-12-08-remove-wenxin-provider-design.md`

## Global Constraints

- 独立 commit，每任务一个，不混入 `feat/hitl-agent-pause` 分支上的 HITL 改动。
- commit 风格沿用仓库惯例：`chore(provider): 中文描述`。
- `models/` 目录下 bge-reranker 分词器文件中的 `dernier/vernietig` 等为分词误报，不算残留，不修改。
- `docs/superpowers/specs/2026-07-21-sb3-migration-design.md` 历史文档保留不动（用户已确认）。
- `README.md:459` 末尾历史冲突标记 `>>>>>>> 545d5c2 (add:vllm init)` 不属于本任务，不动。
- Redis 运行时数据 `vllm:wenxin:token` 不清理（代码删除后自然失效）。

## Review Focus

- 历史请求体里若仍传 `"provider": "wenxin"`：网关 `getProvider("wenxin")` 返回 null，应命中"无效 provider"友好错误（`GatewayIntegrationTest` 第 41 条已有该行为测试），不得 500。回归验证靠全量测试。
- 先删类、后删 yml 的中间态不得让启动失败（Spring `ignoreUnknownFields` 默认 true，安全）；最终态两处都必须删净，用 grep 兜底。
- `useModels.js` 的 `FALLBACK_MODELS` 删行后，`FALLBACK_MODELS[provider] || []` 兜底对未知 provider 已安全，无 undefined 引用风险。
- README 架构图是手绘 ASCII，删 WenxinProvider 分支后必须保持框线对齐、无悬空箭头。
- 文档先行/代码滞后的不一致：任务 3 的全项目 grep 是最终兜底。

---

### Task 1: 后端代码与配置摘除

**Files:**
- Delete: `src/main/java/org/vtrade/llm/provider/wenxin/`（整包，仅 `WenxinProvider.java` 一个文件）
- Modify: `src/main/java/org/vtrade/llm/model/ModelProvider.java:15`（删 1 行）
- Modify: `src/main/java/org/vtrade/llm/config/LlmProperties.java:151`（删 1 行）
- Modify: `src/main/java/org/vtrade/llm/LlmApplication.java:10`（改 1 行注释）
- Modify: `src/main/resources/application.yml:258-273`（删 16 行）

**Interfaces:**
- Consumes: 无（删除任务，无前置依赖）
- Produces: 后端不再存在 `wenxinProvider` bean、`ModelProvider.WENXIN` 枚举值、`ProviderConfig.secretKey` 字段——Task 2/3 依赖这一最终态做残留校验

- [ ] **Step 1: 删除 wenxin 包**

```bash
git rm -r src/main/java/org/vtrade/llm/provider/wenxin/
```

- [ ] **Step 2: 删枚举值 `WENXIN`**

`ModelProvider.java` 删除第 15 行整行：

```java
    WENXIN("wenxin", "百度文心一言"),
```

删除后枚举首值为 `OPENAI(...)`，尾值仍为 `OPENCODE(...);`。

- [ ] **Step 3: 删 `secretKey` 字段**

`LlmProperties.java` 删除 `ProviderConfig` 内第 151 行整行：

```java
        private String secretKey;  // 百度文心需要
```

保留 `apiKey`、`baseUrl`、`numCtx`、`defaultModel`、`models`（其余 provider 仍在用）。

- [ ] **Step 4: 更新启动类注释**

`LlmApplication.java:10`：

```java
 * 支持对接 OpenAI / DeepSeek / 通义千问 / 文心一言等大模型
```

改为：

```java
 * 支持对接 OpenAI / DeepSeek / 通义千问等大模型
```

- [ ] **Step 5: 删 application.yml wenxin 配置块**

`application.yml` 删除 258-273 行整块（含 `# ---- 百度文心一言 ----` 注释行至文心 Speed 8K 的 `max-tokens: 8192`），保留前后的 ollama 块与 opencode 块及各自注释。

- [ ] **Step 6: 编译验证**

Run: `mvn -q clean compile`
Expected: BUILD SUCCESS，无输出（-q 静默模式）

- [ ] **Step 7: 后端残留检查**

Run: `grep -ri "wenxin\|ernie" src/ --include="*.java" --include="*.yml" | wc -l`
Expected: `0`

- [ ] **Step 8: Commit**

```bash
git add -A
git commit -m "chore(provider): 移除百度文心一言 Provider（后端代码与配置）"
```

---

### Task 2: 前端入口摘除

**Files:**
- Modify: `chat-ui/src/composables/useModels.js:17`（删 1 行）
- Modify: `chat-ui/src/components/ProviderSelect.vue:33`（删 1 行）

**Interfaces:**
- Consumes: Task 1 的最终态（后端已无 wenxin）
- Produces: 前端无 wenxin 选项与 fallback 模型映射

- [ ] **Step 1: 删 fallback 模型映射行**

`useModels.js` 删除 `FALLBACK_MODELS` 对象内第 17 行：

```js
  wenxin: ['ernie-4.0-8k', 'ernie-4.0-turbo-8k', 'ernie-speed-8k'],
```

保留 `opencode` 行与 `ollama: []` 行，对象语法保持完整。

- [ ] **Step 2: 删提供商下拉选项**

`ProviderSelect.vue` 删除第 33 行：

```html
        <option value="wenxin">文心一言</option>
```

保留 `opencode` 与 `ollama-local` 两个 option。

- [ ] **Step 3: 前端残留检查**

Run: `grep -ri "wenxin\|ernie\|文心" chat-ui/src/ | wc -l`
Expected: `0`

- [ ] **Step 4: Commit**

```bash
git add chat-ui/src/composables/useModels.js chat-ui/src/components/ProviderSelect.vue
git commit -m "chore(ui): 移除前端文心一言提供商入口"
```

---

### Task 3: README 与 pom 同步

**Files:**
- Modify: `README.md`（11 处）
- Modify: `pom.xml:19`（改 1 行）

**Interfaces:**
- Consumes: Task 1/2 的最终态（代码、配置、前端均已无 wenxin）
- Produces: 全项目（排除项见残留检查命令）grep 零残留，分支达到交付态

- [ ] **Step 1: 厂商表删行（L13）**

删除表格行：

```markdown
| **百度文心一言** | ERNIE Bot SDK (独立协议) | ERNIE 4.0 8K, ERNIE 4.0 Turbo, ERNIE Speed |
```

- [ ] **Step 2: 目录树两处（L35、L47、L61）**

- L35 改 `提供商枚举: OPENAI / DEEPSEEK / QWEN / WENXIN` 为 `提供商枚举: OPENAI / DEEPSEEK / QWEN / OLLAMA / OPENCODE`（同步为枚举实际值）。
- L47 删除整行 `│   │   └── wenxin/WenxinProvider.java          # 文心一言 (独立实现: token 刷新 + ERNIE 协议)`，并把 L46 qwen 行的 `├──` 改为 `└──`。
- L61 改 `四厂商完整配置模板` 为 `多厂商完整配置模板`。

- [ ] **Step 3: 架构图重画（L80-93 代码块内）**

将 WenxinProvider 独立分支删除，`AiProvider` 箭头收敛为 OpenAI 协议基类单线，替换为：

```
  ┌──────────────┐         ┌──────────────────────┐
  │  AiProvider   │◄────────│  Provider Registry   │
  │  (统一接口)    │         │  (按需自动注册)       │
  └──────┬───────┘         └──────────────────────┘
         │
         ▼
  OpenAiCompatibleProvider
  ├─ OpenAiProvider
  ├─ DeepSeekProvider
  ├─ QwenProvider
  ├─ OllamaProvider
  └─ OpenCodeProvider
```

注意：`AiProvider` 框的宽度与上下行对齐，删除原右侧 Token 刷新说明框（L88-92）。

- [ ] **Step 4: 分层职责表删行（L104）**

删除：

```markdown
| **WenxinProvider** | 百度文心独立实现 | access_token 管理 (Redis 缓存 + 定时刷新) / ERNIE Bot 协议适配 |
```

- [ ] **Step 5: 配置示例删块（L141-145）与 env 删行（L164-165）**

- 删除 yml 示例中的 `wenxin:` 块（含 api-key、secret-key、base-url 三行及注释）。
- 删除 env 示例中 `export WENXIN_API_KEY=...` 与 `export WENXIN_SECRET_KEY=...` 两行。

- [ ] **Step 6: 测试段删块（L356-366）与预期输出删行（L387）**

- 删除 `### 文心一言测试` 标题及其下整个 bash 代码块。
- 删除预期输出 JSON 中 `"wenxin": [ ... ]` 一行，并把 L386 `"qwen": [ ... ],` 行尾逗号去掉。

- [ ] **Step 7: 接入指南去引用（L438-440）**

L438 保留"如果不兼容 OpenAI 协议"引导语，L440：

```markdown
参考 `WenxinProvider.java` 直接实现 `AiProvider` 接口的 `chat()` 和 `chatStream()` 方法。
```

改为：

```markdown
直接实现 `AiProvider` 接口的 `chat()` 和 `chatStream()` 方法。
```

- [ ] **Step 8: pom description 更新（L19）**

```xml
    <description>统一大语言模型网关 - 对接 OpenAI / DeepSeek / 通义千问 / 文心一言</description>
```

改为：

```xml
    <description>统一大语言模型网关 - 对接 OpenAI / DeepSeek / 通义千问</description>
```

- [ ] **Step 9: 全项目残留终检**

Run: `grep -ri "wenxin\|ernie\|文心" --exclude-dir=models --exclude-dir=target --exclude-dir=.git --exclude-dir=specs . | wc -l`
Expected: `0`（specs 目录为历史设计文档，按约定保留不动）

- [ ] **Step 10: 全量测试（与改动前基线对比）**

Run: `mvn test`
Expected: 与本次改动前基线一致（删除型改动不应引入新失败；`GatewayIntegrationTest` 的"无效 provider"用例应通过）

- [ ] **Step 11: Commit**

```bash
git add README.md pom.xml
git commit -m "chore(docs): 同步移除文心一言相关文档与描述"
```

---

## Self-Review 记录

- Spec 覆盖：设计文档 8 类改动全部有任务承接；补入设计未列的 `LlmApplication.java:10` 注释（设计文档改动清单同步补第 9 行）。
- 步骤粒度：删除任务每步为"精确编辑内容 + 验证命令 + 期望输出"，无 TBD。
- 类型一致性：不适用（纯删除，无新接口）。
- Review Focus：5 条失效模式已列，回归靠 Task 3 Step 10 全量测试。
- 比例：计划以精确位置与验证命令为主，无代码转写。
