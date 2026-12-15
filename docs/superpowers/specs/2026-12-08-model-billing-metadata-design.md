# 模型列表计费元数据与免费优先排序 — 短设计

日期：2026-12-08
状态：待批准
需求来源：张玲。对话模式选通义千问后模型列表很长，希望模型条目带计费信息（免费/收费、免费截止时间），免费的排前面；其他 Provider 同样适用。

## 意图

模型下拉列表中，免费模型可见、优先、可辨识；收费模型照常可用排在后面。计费政策厂商无公开 API（阿里云百炼/OpenAI/DeepSeek 均无），由人工在 yml 维护，政策变化手动更新。

## 已确认的决策

- 数据源：`application.yml` 人工维护（用户选定）。
- 维度：免费/收费标签 + 免费截止时间（用户选定；"额度说明"文字未选，不做）。
- 排序：免费（且在有效期内）在前，收费在后，各段内保持原顺序（稳定排序，不打乱厂商返回的自然序）。

## 方案

**yml（ModelInfo 加 2 个可选字段）**

```yaml
models:
  - id: qwen-turbo
    name: Qwen Turbo
    max-tokens: 131072
    billing: free            # free | paid，缺省 paid（向后兼容：旧配置零改动行为不变）
    free-until: 2026-12-31   # 可选 ISO 日期；billing=free 且已过期 → 按 paid 排序与展示
```

**对齐规则**：qwen/opencode 等 Provider 的模型列表是动态拉取的（如百炼 /v1/models 返回几十个）。动态返回的模型 id 与 yml `models` 条目按 id 对齐：对上的继承 billing；**对不上的默认 paid**，排免费段之后。

**后端**：`LlmProperties.ModelInfo` 加 `billing`（String，缺省 "paid"）与 `freeUntil`（LocalDate，可空）；`/api/v1/models` 响应从 `models: ["id",...]` 改为 `models: [{id, billing, freeUntil}]`，排序由后端完成（free 段在前）。chat-ui 是该接口唯一消费者，无外部兼容负担。

**前端**：`useModels.js` 的 `availableModels` 从字符串数组变为对象数组 `{id, billing, freeUntil}`；`FALLBACK_MODELS` 同步改对象结构（未标注计费的 fallback 模型默认 paid）；4 个消费视图（ProviderSelect / RagChatView / RagEvalView×3 / AgentChatView）的下拉模板改为 `:value="m.id"`，显示文本追加计费标注：免费显示 `[免费]`，带截止显示 `[限免至 M-d]`，过期/收费无标注。

## 改动清单

| # | 文件 | 动作 |
|---|------|------|
| 1 | `LlmProperties.java` ModelInfo | 加 billing/freeUntil 字段 |
| 2 | `ModelDiscoveryService.java` | 输出结构化模型（含计费）+ 稳定排序（免费在前，过期视同收费） |
| 3 | `ChatController.java` /models 端点 | 响应组装改为对象数组 |
| 4 | `application.yml` | 为当前免费模型补标注（qwen 等按你提供的实际情况填；你不说我就先只加结构不改语义，标注留给你填） |
| 5 | `chat-ui/src/composables/useModels.js` | 对象结构 + fallback 同步 |
| 6 | 4 个消费视图模板 | value 取 id、label 加计费标注 |

## 非目标

- 不做额度数字展示（用户未选该维度）。
- 不做计费 API 动态拉取（厂商无此能力）。
- 不改聊天请求链路（model 参数仍传模型 id，与现状一致）。

## 验证口径

- `mvn compile` 通过；`/models` 接口返回结构化数组且免费在前（可用 curl 对 qwen 现场验证）。
- 前端 `npm run build` 通过；静态产物同步到 `src/main/resources/static/`。
