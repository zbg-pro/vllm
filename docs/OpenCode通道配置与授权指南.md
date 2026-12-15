# OpenCode 通道配置与授权指南

> 更新：2026-12-08 · 适用代码版本：feat/hitl-agent-pause 分支含 OpenCode OAuth 功能的提交
> 维护人：张玲（zhangling@bitv.com）

## 一、先分清你买的是哪条腿

opencode 有两个产品，**额度池完全独立**，网关都能用：

| | zen 会员（浏览器登录） | Go 订阅（API key） |
|---|---|---|
| 跟什么走 | 跟**账号**走 | 跟 **key** 走 |
| 怎么用 | 设备码授权一次，网关自动续期 | console 建 key 填配置即可 |
| 推理端点 | `https://opencode.ai/inference/openai/v1` | `https://opencode.ai/inference/go/openai/v1` |
| 模型量 | 端点实测 58 个（见第四章：这是"已开通"集合，可去 console 加开） | 48 个（CLI 取证） |
| 免费池 | 有（`-free` 后缀模型，独立限额，用完报错） | 有 |
| 凭据形态 | OAuth token（自动刷新，会轮换） | 静态 key（会过期，过期只能重建） |

**网关的鉴权优先级：OAuth token 有效 → 走 OAuth（zen 额度）；OAuth 无效/未授权 → 自动回落 yml 静态 key。**
切换全自动，不用改代码，不用重启。

```mermaid
flowchart TD
    A[对话请求] --> B{OAuth 状态?}
    B -->|AUTHORIZED| C[带 OAuth access_token<br/>走 zen 会员额度池]
    B -->|未授权/NEEDS_REAUTH/传输中失效| D[带 yml 静态 key<br/>走 Go 兜底]
    C --> E[临近过期5分钟自动刷新<br/>刷新成功自动落盘]
    E -->|refresh_token 被拒| F[status 变 NEEDS_REAUTH<br/>需重新授权]
    D -->|api_key_expired| G[前端收到中文提示<br/>去 Console 重建 key]
```

## 二、zen 会员：获取 token 并存起来（授权三步，全程约 1 分钟）

token 不需要你手动获取、手动保存——网关自己完成。你要做的只有"点一次授权"：

**前提**：网关运行含本功能的代码（2026-12-08 之后），机器能访问 `opencode.ai`。

### 第 1 步：发起授权

```bash
curl -X POST http://localhost:8090/api/v1/providers/opencode/authorize
```

返回（示例）：

```json
{
  "verification_url": "https://opencode.ai/console/device?user_code=WZTJ-RNCC&client_id=opencode-cli",
  "user_code": "WZTJ-RNCC",
  "expires_at": 1796720055765,
  "state": "AUTHORIZING"
}
```

### 第 2 步：浏览器授权（10 分钟内完成）

打开返回的 `verification_url`，登录你的 opencode 账号（买 zen 的那个），核对确认码，点授权。

### 第 3 步：核对状态

```bash
curl http://localhost:8090/api/v1/providers/opencode/authorize/status
```

看到 `"state":"AUTHORIZED"`、`"fallback":"oauth"` 即成功。**不用重启网关**，直接发对话即可。

授权成功后网关自动完成（你不用管）：

- token 落盘 `~/.vllm/opencode-oauth.json`（权限 600，仅属主可读写）
- access_token 有效期约 7 天，剩余不足 5 分钟时下次调用自动静默续期
- 刷新拿到的新 token 立即落盘（旧 refresh_token 即刻作废，服务端轮换机制）

### token 存储位置与运维

| 事项 | 说明 |
|---|---|
| 存储文件 | `~/.vllm/opencode-oauth.json`（内含 access/refresh token，**不要提交到 git、不要外发**） |
| 自定义路径 | 设环境变量 `OPENCODE_OAUTH_FILE`（如 k8s 挂卷场景） |
| 备份恢复 | 拷贝此文件到新机器同路径即可，无需重新扫码 |
| 重新授权 | 状态变 `NEEDS_REAUTH` 时，重复上面三步即可 |

## 三、Go 订阅：配置 key 的正确姿势

**结论先说：换 key 就行，但有一个点要注意——端点要跟 key 匹配。**

### 步骤

1. 在 [opencode console](https://opencode.ai/console) 订阅/恢复 Go，然后在 console 新建一个 API key（`oc_sk_...` 开头）
   - 官方明确：**旧 key 过期后重新登录也不会续**，必须重建
2. 配置 key（两种方式任选）：

   方式 A：环境变量（推荐，key 不进代码库）
   ```bash
   export OPENCODE_API_KEY=oc_sk_你的新key
   ```

   方式 B：改 `src/main/resources/application.yml` 的 `vllm.providers.opencode.api-key` 默认值

3. 核对端点（`vllm.providers.opencode.base-url`）：

| 你的场景 | base-url 应该是 |
|---|---|
| 只有 zen 会员（**当前默认**） | `https://opencode.ai/inference/openai/v1` **不用改** |
| 只有 Go 订阅 | 建议改为 `https://opencode.ai/inference/go/openai/v1`（Go 专属通道，CLI 取证） |
| 两个都买了 | 保持 zen 端点；OAuth 优先消耗 zen 额度，Go key 兜底（见下方已知限制） |

### "什么也不用改吗？"的准确回答

- **key 本身**：是的，换上就行，代码零改动
- **端点**：当前 yml 默认指向 zen 通道。Go key 走 Go 专属端点（`inference/go/openai/v1`）是 CLI 里取证的既定事实；Go key 是否被 zen 通道接受**未实测**（今天只验证了 zen 账号 OAuth）。恢复订阅后先直接试，若对话报订阅类错误，把 base-url 切到 Go 端点即可（一行 yml + 重启）
- **已验证**：OAuth（zen）+ `inference/openai/v1` + `deepseek-v4.1-flash` 真实返回成功（2026-12-08）

### 已知限制（当前版本）

1. **base-url 是 provider 级全局配置**：OAuth（zen）与静态 key（Go）共用同一端点。双订阅且两端点不一致的需求，需要代码增加"按模式分端点"，当前未做
2. 设备码流程不返回邮箱：status 接口 email 字段为空属正常
3. 换账号重新授权后，旧邮箱会保留显示（凭据本身已切换，不影响调用）

## 四、模型清单为什么和 OpenChamber 不一致（2026-12-08 实测取证）

**先回答最常见误解：不一致与用哪把 key 无关。** 实测同一端点下，OAuth token 与 Go API key 拉到的 `/models` 清单**完全一致**（58 个）。网关只要 status 显示 `fallback:oauth`，调用就走 zen 会员额度，不需要任何"切换"。

### 清单的三层结构

```mermaid
flowchart TD
    C[opencode console 的模型访问开关<br/>workspace 级，默认只开一部分] -->|已开通的| E[推理端点 /models<br/>当前 58 个]
    E -->|网关实时拉取·无缓存| G[vllm 模型下拉<br/>58 个，开一个多一个]
    D[models.dev 平台目录<br/>150 个，OpenChamber 下拉来源] -.目录全集含未开通.-> C
```

| 层 | 数量 | 是什么 |
|---|---|---|
| console 开关（每 workspace） | 你定的 | 每个模型的 access 开关，默认只开一部分 |
| 推理端点 `/models` | 实测 58 | **当前已开通**的可调模型（网关下拉来源，实时无缓存） |
| models.dev 目录 | 150 | 平台全集（OpenChamber 下拉来源），含大量默认未开通的 |

### 差异的两个方向

- **OpenChamber 有、网关没有（118 个）**：claude/gpt/gemini 全系等。实测调用返回 `permission_error: "Model access is disabled. Change model access at https://opencode.ai/console/<workspace>/models"` —— 不是不存在，是**你的 workspace 没开访问**
- **网关有、目录没有（26 个）**：bge-m3、embed/image/transcribe 类。上游新上的托管模型，目录滞后，与对话无关

### 想在网关里用 claude/gpt/gemini？两步

1. 浏览器打开 `https://opencode.ai/console/wrk_01KRMQVTXYGY5WHMRA74GZJ3DQ/models`（换成你自己的 workspace 地址，报错信息里会给），把想要的模型 access 打开（消耗 zen 会员额度，注意按需开通）
2. 无需重启网关：模型发现是实时拉取，前端刷新下拉即可看到新模型

### 反过来，网关下拉想干净一点

58 个里混着 embed/image 类非对话模型。前端按 `billing` 字段或模型名过滤即可（数据里都有），无需改后端。

## 五、排障速查

| 现象 | 原因 | 处理 |
|---|---|---|
| 模型清单里没有某个 OpenChamber 有的模型（claude/gpt 等） | workspace 未开通该模型访问（见第四章） | 去 console models 页开启，刷新即见 |
| 前端提示「免费额度已用完」 | 用了 `-free` 后缀模型（平台免费池，人人有份独立限额） | 换非 `-free` 模型（走你的会员额度） |
| 前端提示「OpenCode Go 订阅不可用」 | 静态 key 的 Go 订阅停了 | 去 console 恢复订阅，或重新授权走 OAuth |
| 前端提示「API key 已过期」 | 静态 key 到期（官方不续） | console 重建 key，更新配置 |
| status 一直 NEEDS_REAUTH | refresh_token 被服务端拒绝（长期未用/被吊销） | 重新走第二节的三步授权 |
| authorize 返回 409 | 已在授权中或已授权 | 先看 status；确需重授权等 10 分钟码过期后再发 |
| 验证网址 404 / 打不开 | 2026-12-08 之前的旧代码有 URL 拼接 bug（`console/console` 重复） | 升级到含当日修复的代码 |
| 模型清单拉不到 / 数量异常 | 上游或网络问题 | 看网关日志 `[OpenCodeOAuth]` / `[opencode]` 前缀行 |

## 六、本次实现涉及的代码与测试（2026-12-08）

- `service/opencode/OpenCodeCredentialStore`：凭据落盘（原子写、600 权限）
- `service/opencode/OpenCodeDeviceFlow`：RFC 8628 协议客户端（真实响应混合风格兼容）
- `service/opencode/OpenCodeOAuthService`：状态机 + 自动续期 + 并发单飞
- `controller/OpenCodeAuthController`：`POST /authorize`、`GET /authorize/status`（响应绝不含 token）
- `provider/opencode/OpenCodeProvider`：OAuth 优先、静态 key 兜底
- `provider/OpenAiCompatibleProvider`：上游错误行翻译为中文事件（含 finishReason=error 契约）
- 测试 10 个类 50 用例全绿；协议常量（client_id=opencode-cli、端点、interval=5、expires_in=600）均真实取证
