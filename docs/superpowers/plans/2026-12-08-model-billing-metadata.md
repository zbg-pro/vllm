# 模型计费元数据与免费优先排序 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `/models` 接口返回结构化模型（id/billing/freeUntil），免费模型稳定排序在前，前端下拉显示计费标注。

**Architecture:** yml `ModelInfo` 加 `billing`（缺省 paid）与 `freeUntil`；`ModelDiscoveryService` 输出对象数组并稳定排序（free 且未过期在前，动态拉取的模型按 id 对齐 yml、对不上默认 paid）；前端 `availableModels` 改对象数组，5 处下拉 `:value="m.id"` 加标注。

**Tech Stack:** Java 17 / Spring Boot / Vue 3 / Vite

**Spec:** docs/superpowers/specs/2026-12-08-model-billing-metadata-design.md

## Global Constraints

- `FALLBACK_MODELS` 保持字符串结构，在 `useModels.js` 内 normalize 为对象（fallback 模型一律 billing=paid）。
- yml 不添加任何 billing 标注（语义不变，标注由用户自行填写）。
- 排序必须稳定：免费段/收费段内部保持原顺序。
- 每任务一个独立 commit，`feat(models): 中文描述` 风格；精确 add，禁用 `git add -A`（工作区有大量无关未跟踪文件）。

## Review Focus

- 过期 freeUntil 的模型：排序落入收费段且前端不显示"限免"标注——单测覆盖。
- 动态拉取模型 id 与 yml 大小写不一致（百炼返回有 `ZHIPU/GLM-5.4` 这类带前缀 id）→ 对不上即 paid，不做模糊匹配——单测覆盖。
- `store.model` 存的仍是 id 字符串，请求链路不受对象化影响——build 后人工核对模板 value。
- 旧配置（无 billing 字段）行为零变化：全部模型 paid、顺序不变——单测覆盖。

---

### Task 1: 后端计费元数据与排序

**Files:**
- Modify: `src/main/java/org/vtrade/llm/config/LlmProperties.java`（ModelInfo 加 2 字段）
- Modify: `src/main/java/org/vtrade/llm/service/ModelDiscoveryService.java`（新增 listModelInfos + 排序）
- Modify: `src/main/java/org/vtrade/llm/controller/ChatController.java:734-746`（响应改对象数组）
- Test: `src/test/java/org/vtrade/llm/service/ModelDiscoveryServiceTest.java`（新建）

**Interfaces:**
- Produces: `List<Map<String,Object>> listModelInfos(String provider)`，元素含 `id`(String)、`billing`("free"/"paid")、`freeUntil`(ISO 字符串或 null)；`ChatController.listModels` 响应 `models` 为该数组。

- [ ] **Step 1: 写失败测试**（直接构造 LlmProperties + 反射注入或包内构造；覆盖 4 例：free 在前/过期视同 paid/未对齐默认 paid/无 billing 字段顺序不变）

- [ ] **Step 2: 运行确认失败** `mvn test -Dtest=ModelDiscoveryServiceTest`，Expected: 编译失败（方法不存在）

- [ ] **Step 3: 实现**：ModelInfo 加字段；`listModelInfos` 实现（对齐+排序）；Controller 改调 `listModelInfos`

- [ ] **Step 4: 测试通过** `mvn test -Dtest=ModelDiscoveryServiceTest`，Expected: 全绿

- [ ] **Step 5: 编译 + 现场验证** `mvn -q compile`；`mvn spring-boot:run` 后 curl `/api/v1/models?provider=qwen` 确认结构化输出（或仅编译通过，运行验证由用户环境决定）

- [ ] **Step 6: Commit**（精确 add 4 个文件）

### Task 2: 前端结构化展示

**Files:**
- Modify: `chat-ui/src/composables/useModels.js`（对象化 + 导出 billingTag）
- Modify: `chat-ui/src/components/ProviderSelect.vue:45-46`（defaultModelLabel 取 .id；v-for 改 m.id + 标注）
- Modify: `chat-ui/src/views/RagChatView.vue:109`、`RagEvalView.vue:91,351,370`、`AgentChatView.vue:41`（v-for 改 m.id + 标注）

**Interfaces:**
- Consumes: Task 1 的响应结构 `{models:[{id,billing,freeUntil}]}`
- Produces: `billingTag(m)` → `" [免费]" | " [限免至M-D]" | ""`（过期/收费返回空）

- [ ] **Step 1: useModels.js 对象化**（fetch 成功直接用；fallback 字符串 map 成 `{id, billing:'paid'}`；defaultModelLabel 取 fb[0].id；导出 billingTag）
- [ ] **Step 2: 5 处模板改** `:key="m.id" :value="m.id"` + 文本 `{{ m.id }}{{ billingTag(m) }}`（各视图解构引入 billingTag）
- [ ] **Step 3: build 验证** `cd chat-ui && npm run build`，Expected: BUILD 成功
- [ ] **Step 4: 同步静态产物** 清 `src/main/resources/static/{assets,index.html}` 后拷贝 `chat-ui/dist/.`；grep 产物确认结构
- [ ] **Step 5: Commit**（精确 add）
