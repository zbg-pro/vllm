
# VTrade LLM Gateway

统一大语言模型 AI 网关服务，对接多厂商大模型，提供统一的调用接口、流式返回和会话记忆能力。

## 支持的模型厂商

| 厂商 | 协议 | 模型 |
|------|------|------|
| **OpenAI** | OpenAI API | GPT-4o, GPT-4o-mini, GPT-3.5-turbo |
| **DeepSeek** | 兼容 OpenAI 协议 | DeepSeek Chat, DeepSeek Coder |
| **阿里云通义千问** | OpenAI 兼容模式 (DashScope) | Qwen Plus, Qwen Max, Qwen Turbo |

## 模块结构

```
vllm/
├── pom.xml                          # Spring Boot 2.7.18 + WebFlux 响应式
├── assembly.xml                     # Maven Assembly 打包配置 (tar.gz / lib / conf)
│
├── scripts/
│   ├── start.sh                     # 启动脚本
│   └── stop.sh                      # 停止脚本
│
├── src/main/java/org/vtrade/llm/
│   │
│   ├── LlmApplication.java          # Spring Boot 启动类 (默认端口: 8090)
│   │
│   ├── config/                      # 配置层
│   │   ├── LlmProperties.java       # 配置属性绑定 (application.yml -> vllm.* )
│   │   └── WebSocketConfig.java     # WebSocket 支持 (/ws/chat)
│   │
│   ├── model/                       # 统一数据模型
│   │   ├── ModelProvider.java       # 提供商枚举: OPENAI / DEEPSEEK / QWEN / OLLAMA / OPENCODE
│   │   ├── ChatMessage.java         # 聊天消息 (role + content, 含工厂方法)
│   │   ├── ChatRequest.java         # 统一请求 (provider/model/messages/stream/sessionId)
│   │   ├── ChatResponse.java        # 统一响应 (content/tokens/error/SSE chunks)
│   │   └── AiSession.java           # 会话记忆 (历史管理/截断/过期)
│   │
│   ├── provider/                    # 厂商适配层 (策略模式)
│   │   ├── AiProvider.java          # 统一接口: chat() + chatStream()
│   │   ├── OpenAiCompatibleProvider.java  # OpenAI 协议基类 (流式SSE解析 + 非流式)
│   │   ├── openai/OpenAiProvider.java          # OpenAI 官方 API
│   │   ├── deepseek/DeepSeekProvider.java      # DeepSeek (复用 OpenAI 协议基类)
│   │   └── qwen/QwenProvider.java              # 通义千问 (DashScope 兼容模式)
│   │
│   ├── service/                     # 业务服务层
│   │   ├── AiGatewayService.java    # 核心网关: 模型路由 / 统一调用 / 会话记忆集成
│   │   └── SessionMemoryService.java # 会话存储 (Redis 分布式 / 本地 ConcurrentHashMap 双模式)
│   │
│   ├── controller/                  # 接口层
│   │   ├── ChatController.java      # REST API 控制器 (支持 SSE 流式返回)
│   │   └── WebSocketChatController.java  # WebSocket 实时双向通信控制器
│   │
│   └── exception/
│       └── GlobalExceptionHandler.java  # 全局异常处理 (统一错误格式)
│
└── src/main/resources/
    └── application.yml              # 多厂商完整配置模板 (API Key / 模型列表 / Redis)
```

## 架构设计

```
客户端 (HTTP / WebSocket)
       │
       ▼
  ┌─────────────┐    REST(SSE)     ┌──────────────────┐
  │ ChatController│◄───────────────►│  AiGatewayService │  ← 核心网关
  │WSController  │                 │  (路由分发+会话集成)│
  └──────┬───────┘                 └────────┬─────────┘
         │                                   │
         │                           ┌───────▼────────┐
         │                           │SessionMemorySvc│  ← Redis / 本地缓存
         │                           └────────────────┘
         │
         ▼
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

### 分层职责

| 层次 | 职责 | 关键特性 |
|------|------|----------|
| **Controller** | REST + WebSocket 双通道 | SSE 流式推送 / WS 实时双向 |
| **AiGatewayService** | 核心网关 | 模型路由 / 统一调用入口 / 会话记忆自动加载与保存 |
| **SessionMemoryService** | 会话持久化 | Redis 分布式存储 / 本地 ConcurrentHashMap 降级 / TTL 过期 |
| **AiProvider** | 统一抽象接口 | `chat()` 非流式 + `chatStream()` Flux<SSE> |
| **OpenAiCompatibleProvider** | OpenAI 协议基类 | HTTP POST / SSE 流式解析 / 错误处理 / 复用于 OpenAI/DeepSeek/Qwen |

### 设计亮点

1. **策略模式**: 所有厂商通过 `AiProvider` 统一接口暴露，新增厂商只需实现此接口
2. **模板方法**: `OpenAiCompatibleProvider` 封装了 OpenAI 协议的通用逻辑（HTTP 构建 / SSE 解析 / 响应解析），DeepSeek/Qwen 直接继承即可零成本接入
3. **会话记忆**: 基于 sessionId 的多轮对话上下文管理，自动拼接 system prompt + 历史消息，支持最大长度截断
4. **双通道**: REST SSE (标准 HTTP 流) + WebSocket (全双工实时通信)
5. **条件装配**: 各 Provider 通过 `@ConditionalOnProperty` 按需加载，只配了 API Key 的厂商才会注册
6. **降级容错**: Redis 不可用时自动降级到本地内存缓存

## 配置说明

编辑 `src/main/resources/application.yml` 或通过环境变量配置：

```yaml
vllm:
  default-provider: openai        # 默认提供商
  default-model: gpt-3.5-turbo    # 默认模型
  session:
    enabled: true                 # 是否启用会话记忆
    max-history: 20               # 最大保留历史消息数
    ttl-minutes: 120              # 会话过期时间(分钟)

  providers:
    openai:
      api-key: ${OPENAI_API_KEY}  # 推荐: 通过环境变量传入
      base-url: https://api.openai.com

    deepseek:
      api-key: ${DEEPSEEK_API_KEY}
      base-url: https://api.deepseek.com

    qwen:
      api-key: ${QWEN_API_KEY}
      base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
```

## 快速开始

### 1. 打包

```bash
cd vllm
mvn clean package -DskipTests
# 输出: target/vllm-bin.tar.gz
```

### 2. 配置 API Key

方式一：环境变量（推荐）
```bash
export OPENAI_API_KEY=sk-your-openai-key
export DEEPSEEK_API_KEY=sk-your-deepseek-key
export QWEN_API_KEY=sk-your-qwen-key
```

方式二：直接修改 `application.yml` 中的 API Key

### 3. 启动服务

```bash
java -jar target/vllm.jar
# 或使用脚本:
bash scripts/start.sh 8090
```

启动成功日志：
```
========================================
  VTrade LLM Gateway Started!
  Supporting: OpenAI / DeepSeek / Qwen / Ollama / OpenCode
========================================
```

### 4. 停止服务

```bash
bash scripts/stop.sh
```

## API 接口文档

### 1. 非流式聊天

同步调用，等待完整回复后一次性返回。

```http
POST /api/v1/chat
Content-Type: application/json

{
  "systemPrompt": "你是一个有帮助的 AI 助手",
  "provider": "qwen",
    "model": "qwen-plus",
  "messages": [
    { "role": "user", "content": "帮我写一段查看java服务线程使用情况的shell脚本" }
  ],
  "temperature": 0.7,
  "maxTokens": 2048,
  "sessionId": "sess_abc123"        // 可选, 用于会话记忆
}
```

**响应示例：**
```json
{
  "id": "req_uuid_xxx",
  "model": "deepseek-chat",
  "provider": "deepseek",
  "content": "你好！我是 DeepSeek，一个由深度求索开发的大语言模型...",
  "message": { "role": "assistant", "content": "..." },
  "promptTokens": 25,
  "completionTokens": 128,
  "totalTokens": 153,
  "finishReason": "stop",
  "created": 1745971200000,
  "sessionId": "sess_abc123"
}
```

### 2. 流式聊天 (SSE)

通过 Server-Sent Events 流式逐块返回文本。

```http
POST /api/v1/chat/stream
Content-Type: application/json
Accept: text/event-stream

{
  "provider": "qwen",
  "model": "qwen-plus",
  "stream": true,
  "messages": [
    { "role": "user", "content": "写一首关于春天的诗" }
  ],
  "sessionId": "sess_def456"
}
```

**SSE 响应示例：**
```
data: {"id":"...","model":"qwen-plus","provider":"qwen","content":"春","finishReason":null,"chunks":[...]}

data: {"id":"...","model":"qwen-plus","provider":"qwen","content":"天","finishReason":null,"chunks":[...]}

data: {"id":"...","model":"qwen-plus","provider":"qwen","content":"来了","finishReason":null,"chunks":[...]}

...

data: {"model":"qwen-plus","provider":"qwen","content":"春天来了...完整内容","finishReason":"stop","totalTokens":200}
```

### 3. WebSocket 实时通信

连接地址：`ws://localhost:8090/ws/chat`

**发送消息 (Client → Server)：**
```json
{
  "provider": "openai",
  "model": "gpt-4o-mini",
  "stream": true,
  "messages": [{ "role": "user", "content": "你好" }]
}
```

**接收回复 (Server → Client)：** 与 REST 返回的 `ChatResponse` 格式一致，流式时逐条推送。

### 4. 会话管理

```bash
# 查询会话信息
GET /api/v1/session/sess_abc123

# 清除会话记忆
DELETE /api/v1/session/sess_abc123
```

### 5. 网关信息查询

```bash
# 查看已注册的提供商和可用模型
GET /api/v1/info

# 健康检查
GET /api/v1/health
```

## 使用 curl 测试

### 非流式测试 - DeepSeek

```bash
curl -X POST http://localhost:8090/api/v1/chat \
  -H "Content-Type: application/json" \
  -d '{
    "provider": "deepseek",
    "messages": [{"role": "user", "content": "你好，请用一句话介绍你自己"}]
  }'
```

### 流式测试 - 通义千问

```bash
curl -X POST http://localhost:8090/api/v1/chat/stream \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream" \
  -d '{
    "provider": "qwen",
    "stream": true,
    "messages": [{"role": "user", "content": "请详细介绍一下 Java 的并发编程"}]
  }'
```

### 会话记忆测试 - 多轮对话

```bash
# 第一轮: 建立会话
curl -X POST http://localhost:8090/api/v1/chat \
  -H "Content-Type: application/json" \
  -d '{
    "provider": "openai",
    "sessionId": "test-session-001",
    "systemPrompt": "你是一个Java技术专家",
    "messages": [{"role": "user", "content": "我的名字叫张三"}]
  }'

# 第二轮: 引用同一 sessionId, 模型会记住上一轮的对话
curl -X POST http://localhost:8090/api/v1/chat \
  -H "Content-Type: application/json" \
  -d '{
    "provider": "openai",
    "sessionId": "test-session-001",
    "messages": [{"role": "user", "content": "我叫什么名字？"}]
  }'

# 查看当前会话状态
curl http://localhost:8090/api/v1/session/test-session-001

# 清除会话
curl -X DELETE http://localhost:8090/api/v1/session/test-session-001
```

### 查看已注册的提供商

```bash
curl http://localhost:8090/api/v1/info | python3 -m json.tool
```

预期输出：
```json
{
  "gateway": "VTrade LLM Gateway",
  "version": "1.0.0",
  "defaultProvider": "openai",
  "defaultModel": "gpt-3.5-turbo",
  "sessionEnabled": true,
  "providers": { "...": "..." },
  "models": {
    "openai": [ { "id": "gpt-4o", "name": "GPT-4o", "maxTokens": 128000 }, ... ],
    "deepseek": [ ... ],
    "qwen": [ ... ]
  }
}
```

## 技术栈

| 技术 | 版本 | 用途 |
|------|------|------|
| Java | 11 | 开发语言 |
| Spring Boot | 2.7.18 | 应用框架 |
| Spring WebFlux | - | 响应式 HTTP + SSE 流式 |
| Hutool | 5.8.25 | HTTP 工具库 (OkHttp 同步调用) |
| Jackson | 2.15.3 | JSON 序列化/反序列化 |
| Lombok | 1.18.30 | 代码简化 |
| Reactive Redis | - | 会话记忆分布式存储 |
| Reactor | - | 响应式编程 (Flux/Mono) |

## 新增厂商接入指南

只需 3 步即可接入新的大模型厂商：

### Step 1: 创建 Provider 实现

如果新厂商兼容 OpenAI API 协议：

```java
@Component("newVendorProvider")
@ConditionalOnProperty(name = "vllm.providers.newvendor.api-key")
public class NewVendorProvider extends OpenAiCompatibleProvider {

    public NewVendorProvider(LlmProperties properties) {
        this.properties = properties;
    }

    @Override protected String getApiKey() {
        return properties.getProviders().get("newvendor").getApiKey();
    }

    @Override protected String getBaseUrl() {
        return "https://api.newvendor.com/v1";
    }

    @Override protected String getDefaultModel() {
        return "new-model-v1";
    }

    @Override public String getProviderCode() { return "newvendor"; }
}
```

如果不兼容 OpenAI 协议（如需独立 token 管理、不同请求格式）：

直接实现 `AiProvider` 接口的 `chat()` 和 `chatStream()` 方法。

### Step 2: 在 application.yml 中添加配置

```yaml
vllm:
  providers:
    newvendor:
      api-key: ${NEWVENDOR_API_KEY}
      base-url: https://api.newvendor.com
      models:
        new-model-v1:
          name: New Vendor Model V1
          maxTokens: 8000
```

### Step 3: (可选) 扩展 ModelProvider 枚举

在 `ModelProvider.java` 中添加新的枚举值。
>>>>>>> 545d5c2 (add:vllm init)
