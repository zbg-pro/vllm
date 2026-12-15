# OpenCode OAuth 设备码授权 Provider 设计

日期：2026-12-08
状态：待批准

## 意图与背景

用户付费购买的是 OpenCode **zen 会员**（浏览器 OAuth 登录态，OpenChamber 正在使用该额度）。网关当前配置的 Go 产品 API key 因订阅停摆 + 免费额度耗尽无法调用。本设计让网关通过 OAuth 设备码流程（RFC 8628）获得**属于网关自己的凭据**，使用 zen 会员的额度池调用模型，与 OpenChamber 的登录互不干扰；现有 Go 静态 key 配置保留作兜底。

## 目标

1. 网关提供管理接口发起设备码授权：返回验证网址 + user_code，用户浏览器授权后网关后台轮询自动完成，凭据落盘。
2. 凭据存储于 `~/.vllm/opencode-oauth.json`（access_token / refresh_token / expiry / 账号信息），文件权限 600。
3. access_token 自动续期：调用时取内存缓存，过期前 5 分钟用 refresh_token 静默刷新。
4. 刷新失败（refresh_token 失效/被吊销）时标记"需重新授权"，对话链路返回明确中文提示（不裸抛异常）。
5. 双模式兜底：OAuth 未授权或失效时自动回落 yml 静态 key（`opencode.api-key`），日志提示当前模式。
6. opencode 通道切换到 CLI 同款端点 `https://opencode.ai/inference/openai/v1`（zen 主产品）。

## 非目标

- 不改动 OpenChamber、opencode CLI 及其任何存储。
- 不做通用 OAuth 扩展框架（仅 opencode provider 使用）。
- 不支持多账号/多 workspace 凭据。

## 反目标（出现即失败）

- 凭据明文出现在日志或接口响应中。
- 读取/写入 opencode CLI 的凭据文件（auth.json / opencode.db）。
- 刷新失败后无限重试刷爆服务端。

## 约束（已现场取证）

- 设备码端点（RFC 8628，已实测存在）：
  - `POST https://opencode.ai/console/auth/device/code`，JSON body：`{client_id, scope}`（缺 client_id 返回 `{"_tag":"DeviceAuthFailed","message":"client_id is required"}`）；CLI 请求体含 `scope: "read:user"`（CLI 二进制提取）。
  - `POST https://opencode.ai/console/auth/device/token`：轮询端点，标准 grant_type=urn:ietf:params:oauth:grant-type:device_code + device_code；轮询间隔遵循响应 interval，处理 slow_down / expired_token / authorization_pending。
- 刷新：`grant_type=refresh_token + refresh_token + client_id`（CLI 二进制证据）。
- client_id 获取途径：sst/opencode 开源源码（实现时确认；若不可得，运行时抓 `opencode auth login` 请求包获取）。
- 推理端点：`https://opencode.ai/inference/openai/v1`，请求需带 `x-opencode-session` 头（已实现）。
- 静态兜底：yml `vllm.providers.opencode.api-key` 保留不动。

## 方案对比（已与用户确认选 A）

- **A. 网关自建设备码 OAuth（选定）**：凭据闭环在网关，标准协议，独立授权不干扰 CLI。代价：凭据管理模块 + 首次人工授权。
- C. 网关转发 opencode serve：引入 CLI 常驻进程依赖与协议适配，改动更大，放弃。
- B. 复用 CLI 凭据文件：已被取证排除——CLI 的 Default 通道凭据不落盘（auth.json / opencode.db / storage / 环境变量均无），auth.json 中的 opencode-go key 已过期。

## 已定决策（用户确认）

- 路线 A；触发方式为管理接口手动发起；双模式兜底保留静态 key；存储路径 `~/.vllm/opencode-oauth.json`；通道切 `inference/openai/v1`。

## Builder 审查裁定（2026-12-08）

1. **模型 ID 兼容性（已答）**：zen 主通道（models.dev 的 `opencode` provider，150 模型）包含现有 yml 全部模型 ID（`deepseek-v4-pro`、`deepseek-v4.1-flash`、`deepseek-v4-flash` 均在），default-model 无需改；动态发现走 `/models` 会拉到完整清单，静态兜底列表无需重写。
2. **刷新失败的错误路径（裁定）**：刷新失败 → 静默回落静态 key（服务不中断），中文提示出现在日志与 status 接口；静态 key 也失败时，把上游真实错误翻译成友好中文提示返回前端（如"OpenCode Go 订阅已停/免费额度已用完"），不裸抛异常。
3. **部署形态与持久化（已确认）**：张玲确认网关为**单实例本机/内网部署**；凭据文件路径支持环境变量 `OPENCODE_OAUTH_FILE` 覆盖（k8s 挂卷场景可用）；多副本场景明确不支持（refresh token 轮换会互踢），文档明示。
4. **管理端点访问控制（裁定）**：与现有 controller 同级（限流，无独立鉴权），前提假设为"网关仅本机/内网使用，不暴露公网"；该假设写入文档，若未来公网化需补鉴权。
5. **轮询响应字段格式（设计弹性化）**：解析器同时兼容两种风格——opencode 的 `_tag` 风格（`{"_tag":"DeviceAuthFailed"}`）与 RFC 8628 标准错误码（`error=authorization_pending/slow_down/expired_token`）；首次真实授权时核对响应原文并固化解析。

## 交给实现者的部分

- TokenManager 的类结构与注入方式（建议独立组件，OpenCodeProvider 构造时依赖）。
- authorize 接口的并发防护（重复发起授权的互斥）。
- 测试策略：本地 HttpServer 回放 device flow 全流程（发起 → pending → 完成 → 刷新 → 过期重授权），不复用真实服务端。
- 凭据文件的原子写入（临时文件 + rename）。
- 现有 `providerHeaders` 钩子保留，`x-opencode-session` 继续透传网关 sessionId。

## 涉及文件（预估）

- 新增：`service/OpenCodeOAuthService.java`（或 token 包）——设备码流程 + 刷新 + 凭据读写
- 修改：`provider/opencode/OpenCodeProvider.java`——token 获取优先 OAuth、回落静态 key
- 修改：`controller/`——authorize / authorize/status 两个管理端点
- 修改：`application.yml`——opencode base-url 切 `https://opencode.ai/inference/openai/v1`（api-key 保留）
- 测试：device flow 回放、刷新、失效回落、双模式切换
