# OpenCode OAuth 设备码授权 Provider 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 网关通过 RFC 8628 设备码流程获得独立 OAuth 凭据，走 zen 会员额度池（`inference/openai/v1`）调用模型，OAuth 失效自动回落 yml 静态 key。

**Architecture:** 三层新增——凭据文件存储、设备码协议客户端、状态机服务（缓存/刷新/双模式）；OpenCodeProvider 注入点改为"动态 token 优先、静态 key 兜底"；新增两个管理端点；上游 SSE 错误行翻译为友好中文。协议层（OpenAI 兼容）零新代码。

**Tech Stack:** Java 17 / Spring Boot / hutool HttpUtil / Jackson / JUnit 5 + JDK 内置 HttpServer 回放

**Spec:** docs/superpowers/specs/2026-12-08-opencode-oauth-provider-design.md

## 已取证协议常量（实现直接使用，实测于 2026-12-08）

- 端点：`POST https://opencode.ai/console/auth/device/code`，JSON body `{"client_id":"opencode-cli","supports_org_scope":true}`
- 响应字段（标准 RFC 8628 命名）：`device_code, user_code, verification_uri, verification_uri_complete, interval:5, expires_in:600`
- 轮询：`POST https://opencode.ai/console/auth/device/token`，`{"client_id":"opencode-cli","device_code":"...","grant_type":"urn:ietf:params:oauth:grant-type:device_code"}`
- 刷新：同端点，`{"client_id":"opencode-cli","grant_type":"refresh_token","refresh_token":"..."}`
- 推理端点：`https://opencode.ai/inference/openai/v1`
- 错误响应双风格：opencode `_tag`（`{"_tag":"DeviceAuthFailed",...}`）与 RFC 标准（`{"error":"authorization_pending"}`）均需兼容

## Global Constraints

- **禁止自动 git commit**（张玲明令：说提交再提交）；每任务以"验证通过"收尾，改动留工作区，全部完成后统一请示
- 凭据值（access/refresh token）绝不进日志、绝不进接口响应（status 接口只返回脱敏元数据）
- 不读写 opencode CLI 的任何存储（auth.json / opencode.db）；与 OpenChamber 零交互
- 单实例假设；凭据路径默认 `~/.vllm/opencode-oauth.json`，环境变量 `OPENCODE_OAUTH_FILE` 覆盖
- yml `vllm.providers.opencode.api-key` 保留作兜底，不删除
- 代码注释中文优先

## Review Focus

1. **refresh 轮换丢失**：刷新成功后服务端作废旧 refresh_token，若新凭据未立即落盘，下次启动用旧对陷入重授权循环 → Task 3 测试 `refreshPersistsImmediately`
2. **轮询超时死循环**：user 不授权时 expires_in=600s 到期必须停止轮询置 NEEDS_REAUTH，不得无限轮询 → Task 2 测试 `pollExpiredTokenTerminates`
3. **并发刷新单飞**：多个对话请求同时发现过期，只允许一次刷新调用，其余等缓存 → Task 3 测试 `concurrentRefreshSingleFlight`
4. **凭据泄露**：status 接口与日志出现 token 即失败 → Task 4 测试 `statusResponseContainsNoToken`
5. **未授权零阻塞**：OAuth 从未授权时，网关一切功能按静态 key 模式正常工作（含模型列表）→ Task 4 测试 `unauthorizedFallsBackToStaticKey`

---

### Task 1: 凭据存储 OpenCodeCredentialStore

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/opencode/OpenCodeCredentialStore.java`
- Test: `src/test/java/org/vtrade/llm/service/opencode/OpenCodeCredentialStoreTest.java`

**Interfaces:**
- Produces: `record OpenCodeCredentials(String accessToken, String refreshToken, long expiresAtEpochMs, String email, String workspace)`；`Optional<OpenCodeCredentials> load()`；`void save(OpenCodeCredentials c)`（原子写：同目录临时文件 + rename，POSIX 权限 600）；路径解析：`OPENCODE_OAUTH_FILE` 环境变量 > `~/.vllm/opencode-oauth.json`

- [ ] **Step 1: 写失败测试**——存取回环断言全字段；`OPENCODE_OAUTH_FILE` 指向临时目录后 load 返回 empty（新文件）→ save → load 相等；save 后断言文件权限为 rw-------（PosixFilePermissions）

- [ ] **Step 2: 运行确认失败** `mvn test -Dtest=OpenCodeCredentialStoreTest`，Expected: 编译失败（类不存在）

- [ ] **Step 3: 实现**——Jackson 序列化 record；`Files.move(..., ATOMIC_MOVE)`；`Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))`；损坏/不存在文件返回 empty 不抛异常

- [ ] **Step 4: 测试通过** 同 Step 2 命令，Expected: PASS

- [ ] **Step 5: 验证** `mvn -q compile` 通过；**不 commit（留工作区）**

### Task 2: 设备码协议客户端 OpenCodeDeviceFlow

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/opencode/OpenCodeDeviceFlow.java`
- Test: `src/test/java/org/vtrade/llm/service/opencode/OpenCodeDeviceFlowTest.java`

**Interfaces:**
- Produces:
  - `record DeviceCodeStart(String deviceCode, String userCode, String verificationUrl, int intervalSeconds, long expiresAtEpochMs)`
  - `record TokenResponse(String accessToken, String refreshToken, long expiresInSec)`
  - `DeviceCodeStart startAuthorization()` —— POST device/code，body 按已取证常量
  - `PollResult pollOnce(String deviceCode)` —— 返回枚举 `PENDING | SLOW_DOWN | EXPIRED | SUCCESS(TokenResponse) | FAILED(String msg)`；解析双兼容：优先 RFC `error` 字段（authorization_pending/slow_down/expired_token），其次 opencode `_tag` 风格
  - `Optional<TokenResponse> refreshToken(String refreshToken)` —— 失败返回 empty
  - 构造参数：`OpenCodeDeviceFlow(String consoleBaseUrl)`，默认 `https://opencode.ai/console`（测试注入本地 server 地址）

- [ ] **Step 1: 写失败测试**（JDK HttpServer 回放）——startAuthorization 断言请求体含 client_id=opencode-cli 与 supports_org_scope=true、响应五字段映射；pollOnce 五场景：`{"error":"authorization_pending"}` → PENDING、`{"error":"slow_down"}` → SLOW_DOWN、`{"error":"expired_token"}` → EXPIRED（Review Focus 2：轮询终止条件）、成功 token 响应 → SUCCESS 且字段映射、`{"_tag":"DeviceAuthFailed"}` → FAILED；refreshToken 成功/失败两场景

- [ ] **Step 2: 运行确认失败** `mvn test -Dtest=OpenCodeDeviceFlowTest`，Expected: 编译失败

- [ ] **Step 3: 实现**——hutool HttpUtil POST JSON；URL 拼接 `consoleBaseUrl + "/auth/device/code"` 与 `"/auth/device/token"`；verification_uri 为相对路径时基于 consoleBaseUrl 补全

- [ ] **Step 4: 测试通过** 同 Step 2，Expected: PASS

- [ ] **Step 5: 验证** `mvn -q compile`；**不 commit**

### Task 3: OpenCodeOAuthService 状态机与自动续期

**Files:**
- Create: `src/main/java/org/vtrade/llm/service/opencode/OpenCodeOAuthService.java`
- Test: `src/test/java/org/vtrade/llm/service/opencode/OpenCodeOAuthServiceTest.java`

**Interfaces:**
- Consumes: Task 1 的 `OpenCodeCredentialStore`、Task 2 的 `OpenCodeDeviceFlow`
- Produces:
  - 状态枚举 `OAuthState { NOT_AUTHORIZED, AUTHORIZING, AUTHORIZED, NEEDS_REAUTH }`
  - `@Service OpenCodeOAuthService(OpenCodeCredentialStore store, OpenCodeDeviceFlow flow)`
  - `synchronized DeviceCodeStart startAuthorization()` —— 仅 NOT_AUTHORIZED/NEEDS_REAUTH/AUTHORIZING 超时态可发起；发起后后台单线程按 interval 轮询，至 expiresAt 停止
  - `String getAccessToken()` —— AUTHORIZED 且未过期返回缓存；距过期 <5 分钟先刷新（synchronized 单飞）；刷新失败置 NEEDS_REAUTH 返回 null
  - `OAuthState status()`；启动时 `@PostConstruct` 恢复落盘凭据（未过期 → AUTHORIZED）
  - 轮询 SUCCESS：立即 `store.save()`（Review Focus 1），再更新内存

- [ ] **Step 1: 写失败测试**——本地 HttpServer 当 flow 的后端：授权完成 → save 被调且内存 AUTHORIZED；`getAccessToken()` 距过期 4 分钟 → 恰好一次刷新调用（server 计数断言单飞：并发 3 线程取 token，刷新端点只被调 1 次）；刷新失败 → 返回 null 且状态 NEEDS_REAUTH；重启恢复：构造新 service 实例（同 store 文件）→ 直接 AUTHORIZED；Review Focus 1：刷新成功后断言文件内容为新 refresh_token

- [ ] **Step 2: 运行确认失败** `mvn test -Dtest=OpenCodeOAuthServiceTest`，Expected: 编译失败

- [ ] **Step 3: 实现**——`ScheduledExecutorService` 单线程轮询；`synchronized` 保护刷新与状态迁移；凭据对象不可变，替换引用即更新

- [ ] **Step 4: 测试通过** 同 Step 2，Expected: PASS

- [ ] **Step 5: 验证** `mvn -q compile`；**不 commit**

### Task 4: Provider 接入 + 管理端点 + yml 通道切换

**Files:**
- Modify: `src/main/java/org/vtrade/llm/provider/opencode/OpenCodeProvider.java`（getApiKey 注入点）
- Create: `src/main/java/org/vtrade/llm/controller/OpenCodeAuthController.java`
- Modify: `src/main/resources/application.yml`（opencode base-url）
- Test: `src/test/java/org/vtrade/llm/provider/opencode/OpenCodeProviderDualModeTest.java`

**Interfaces:**
- Consumes: Task 3 的 `OpenCodeOAuthService.getAccessToken()/status()/startAuthorization()`
- Produces:
  - `POST /api/v1/providers/opencode/authorize` → `{"verification_url": "...", "user_code": "...", "expires_at": ...}`；已授权时返回 409 + 当前状态
  - `GET /api/v1/providers/opencode/authorize/status` → `{"state": "...", "email": "...", "expires_at": ..., "fallback": "static-key"|"oauth"}`——绝不包含 token 字段
  - `OpenCodeProvider.getApiKey()`：`Optional.ofNullable(oauthService.getAccessToken()).orElse(yml 静态 key)`；构造注入 `OpenCodeOAuthService`（保持 `@ConditionalOnProperty` 兼容：service 为 `ObjectProvider` 注入，缺 bean 时退化纯静态模式）

- [ ] **Step 1: 写失败测试**——OAuth 已授权（mock service 返回 token）→ 出站请求 Authorization 为 OAuth token（HttpServer 捕获）；service 返回 null → Authorization 为 yml 静态 key（Review Focus 5）；authorize 端点响应结构；status 端点断言 JSON 无 accessToken/refreshToken 键（Review Focus 4）

- [ ] **Step 2: 运行确认失败** `mvn test -Dtest=OpenCodeProviderDualModeTest`，Expected: 编译失败

- [ ] **Step 3: 实现**——provider 构造注入 service；controller 薄壳调 service；yml base-url 改 `https://opencode.ai/inference/openai/v1`

- [ ] **Step 4: 测试通过** 同 Step 2，Expected: PASS；另跑既有测试 `mvn test -Dtest=OpenCodeProviderHeadersTest` 确认不回归

- [ ] **Step 5: 验证** `mvn -q compile`；**不 commit**

### Task 5: 上游 SSE 错误行友好翻译

**Files:**
- Modify: `src/main/java/org/vtrade/llm/provider/OpenAiCompatibleProvider.java`（chatStream 非 data 行处理，约 L115-120；chat 同步路径 parseChatResponse 错误分支）
- Test: `src/test/java/org/vtrade/llm/provider/SseErrorTranslationTest.java`

**Interfaces:**
- Produces: 非 data 行若为 JSON 且含 `error` 对象 → 发射一条 ChatResponse 错误事件（`buildErrorResponse` 风格），message 为中文提示 + 原始 type；映射表：`permission_error` →「OpenCode Go 订阅不可用：{原始 message 摘要}」、`FreeUsageLimitError` →「免费额度已用完，需订阅或等待重置」、`api_key_expired` →「API key 已过期，请在 Console 重建」、`MissingSessionID` →「内部错误：缺少会话标识（请上报）」；未知错误保留原始 message 前缀「上游错误：」

- [ ] **Step 1: 写失败测试**——HttpServer 回放四种错误 SSE 响应 + 正常流中夹错误行场景；断言 Flux 发出错误事件且 message 含中文指引与原始 type；正常 data 行不受影响

- [ ] **Step 2: 运行确认失败** `mvn test -Dtest=SseErrorTranslationTest`，Expected: 编译或断言失败

- [ ] **Step 3: 实现**——`!line.startsWith("data:")` 分支内尝试 JSON 解析 `error` 字段，命中映射表发射错误事件并 break；DEBUG 日志保留

- [ ] **Step 4: 测试通过** 同 Step 2，Expected: PASS；`mvn test -Dtest='ModelDiscoveryServiceTest,ModelInfoBindingTest'` 不回归

- [ ] **Step 5: 验证** `mvn -q compile`；**不 commit**

### Task 6: 真实授权联调（需张玲参与）

**Files:** 无新代码（联调 + 按真实响应固化解析）

- [ ] **Step 1: 重启网关**，`curl -X POST localhost:8090/api/v1/providers/opencode/authorize` 取 verification_url
- [ ] **Step 2: 张玲浏览器打开网址、登录、授权**（zen 会员账号）
- [ ] **Step 3: GET status 确认 AUTHORIZED**；`curl localhost:8090/api/v1/models?provider=opencode` 确认 150 模型清单
- [ ] **Step 4: 前端选 opencode 模型真实对话**，确认走 OAuth token（网关日志 + 响应正常）；轮询响应若与计划假设不符，现场修正解析（设计已允许）
- [ ] **Step 5: 全量回归** `mvn test -Dtest='OpenCodeCredentialStoreTest,OpenCodeDeviceFlowTest,OpenCodeOAuthServiceTest,OpenCodeProviderDualModeTest,SseErrorTranslationTest,ModelDiscoveryServiceTest,ModelInfoBindingTest,ProviderHeadersHookTest'`
- [ ] **Step 6: 请示张玲是否提交**（明令：说提交再提交）
