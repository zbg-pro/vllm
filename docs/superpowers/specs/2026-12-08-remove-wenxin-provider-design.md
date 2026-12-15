# 摘除 wenxinProvider（百度文心一言）— 短设计

日期：2026-12-08
状态：待批准
需求来源：张玲，"把项目中的 wenxinProvider 摘除掉"，目的为彻底废弃。

## 意图

文心一言 Provider 彻底废弃，不再保留任何代码、配置、前端入口和文档引用。
系统摘除后应能正常编译、现有测试全部通过，其余 Provider 行为不变。

## 目标 / 非目标

- 目标：wenxin 相关代码、配置、前端入口、README/pom 引用全部清除。
- 非目标：不做 Provider 抽象重构；不清理 Redis 运行时数据（`vllm:wenxin:token` 随代码删除自然失效）；不改历史设计文档。

## 现状与关联（分析结论）

- 装配方式：`WenxinProvider` 为 `@Component("wenxinProvider")` + `@ConditionalOnProperty(vllm.providers.wenxin.api-key)`。
  `AiGatewayService` 通过 `getBeansOfType(AiProvider.class)` 自动收集，删除组件后注册表自动收敛，网关代码零改动。
- 当前文心处于已装配状态（yml 默认值 `xxx` 使条件成立），摘除后 `/providers` 列表与前端下拉自动少一项。
- `ModelProvider.fromCode` 无任何调用方，删除枚举值零风险。
- `LlmProperties.ProviderConfig.secretKey` 仅文心读取，其余 Provider 的 yml 块无 secret-key 配置，删除安全。
- wenxin 包内仅 1 个文件（token 刷新、Redis 缓存、@Scheduled 均在该类内），无独立辅助类。
- 无 wenxin 专项测试；`GatewayIntegrationTest` 用通用 provider 参数，不点名 wenxin。
- pom 无 ERNIE/Baidu 第三方依赖，无需动 dependencies。

## 方案取舍

- 方案 A（选定）：彻底删除——类文件、枚举值、secretKey 字段、yml 块、前端两处、README 8 处、pom description。
  符合"彻底废弃"，一次性清干净，无残留死代码。
- 方案 B（排除）：配置下线保留代码——仅去掉 ysl/注册开关。用户已明确彻底废弃，此方案会留死代码，排除。
- 历史 spec 文档 `2026-07-21-sb3-migration-design.md` 保留不动（用户确认，历史留痕）。

## 改动清单

| # | 文件 | 动作 |
|---|------|------|
| 1 | `src/main/java/org/vtrade/llm/provider/wenxin/` | 整包删除（仅 WenxinProvider.java） |
| 2 | `src/main/java/org/vtrade/llm/model/ModelProvider.java:15` | 删 WENXIN 枚举值 |
| 3 | `src/main/java/org/vtrade/llm/config/LlmProperties.java:151` | 删 secretKey 字段及注释 |
| 4 | `src/main/resources/application.yml:258-273` | 删 wenxin 配置块 |
| 5 | `chat-ui/src/composables/useModels.js:17` | 删 wenxin 模型映射行 |
| 6 | `chat-ui/src/components/ProviderSelect.vue:33` | 删文心 option |
| 7 | `README.md` | 更新 8 处（架构图、Provider 表、配置示例、env、测试段、扩展指南） |
| 8 | `pom.xml:19` | description 去掉"文心一言" |
| 9 | `src/main/java/org/vtrade/llm/LlmApplication.java:10` | 类注释去掉"/ 文心一言"（计划编写时补充发现） |

## 留给实现者的说明

- 验证口径：`mvn compile` 通过 + `mvn test` 现有测试全绿 + 前端 grep 无 wenxin/ernie/文心残留（models 目录下分词器文件的误报除外）。
- 分支策略：在当前分支 `feat/hitl-agent-pause` 上直接提交（独立 commit，不混入 HITL 改动）。
