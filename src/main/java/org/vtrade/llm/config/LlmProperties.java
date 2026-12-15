package org.vtrade.llm.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import org.vtrade.llm.model.AgentDefinition;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 网关配置属性
 * 对应 application.yml 中的 vllm.* 配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "vllm")
public class LlmProperties {

    /** 默认提供商 */
    private String defaultProvider = "openai";

    /** 默认模型 */
    private String defaultModel = "gpt-3.5-turbo";

    /** 会话记忆配置 */
    private SessionConfig session = new SessionConfig();

    /** 各提供商详细配置 */
    private Map<String, ProviderConfig> providers = new HashMap<>();

    /** RAG（检索增强生成）配置 */
    private RagConfig rag = new RagConfig();

    /** Agent（Function Calling）配置 */
    private AgentConfig agent = new AgentConfig();

    /** Multi-Agent（多 Agent 协作）配置 */
    private MultiAgentConfig multiAgent = new MultiAgentConfig();

    /** Token 计量配置 */
    private TokenMeterConfig tokenMeter = new TokenMeterConfig();

    /** 限流配置 */
    private RateLimitConfig rateLimit = new RateLimitConfig();

    /** 并发限流配置（按 provider 维度的信号量，控制同时在飞的 LLM 调用数） */
    private ConcurrencyConfig concurrency = new ConcurrencyConfig();

    /** 思考模式配置（qwen3 等思考模型） */
    private ThinkingConfig thinking = new ThinkingConfig();

    @Data
    public static class RagConfig {
        /** 默认 embedding 提供商 */
        private String defaultEmbeddingProvider = "qwen";

        /** 默认 embedding 模型（Qwen: text-embedding-v3, OpenAI: text-embedding-3-small） */
        private String defaultEmbeddingModel = "text-embedding-v3";

        /** 默认检索 TopK */
        private int defaultTopK = 5;

        /** 默认相似度阈值 */
        private double defaultMinSimilarity = 0.3;

        /**
         * 向量存储类型：memory | qdrant
         * <ul>
         *   <li>memory — 内存 HashMap（默认，重启丢失）</li>
         *   <li>qdrant — Qdrant 向量数据库（持久化，需 Docker 部署）</li>
         * </ul>
         */
        private String vectorStoreType = "memory";

        /** Qdrant 服务地址 */
        private String qdrantUrl = "http://localhost:6333";

        /**
         * 向量维度（必须与 Embedding 模型输出维度一致）
         * <ul>
         *   <li>Qwen text-embedding-v3: 1024</li>
         *   <li>OpenAI text-embedding-3-small: 1536</li>
         *   <li>OpenAI text-embedding-3-large: 3072</li>
         * </ul>
         */
        private int qdrantVectorSize = 1024;

        /** 每块最大字符数（~800 token，中文约 1.5 字符/token） */
        private int chunkSize = 1200;

        /** 相邻分块重叠字符数（~130 token） */
        private int chunkOverlap = 200;

        // ====== Rerank（重排）配置 ======

        /** 是否启用 Reranker 精排（需要本地部署 TEI 或兼容的 rerank 服务） */
        private boolean rerankEnabled = false;

        /** Rerank 服务地址（HuggingFace TEI 默认 /rerank 端点） */
        private String rerankUrl = "http://localhost:8080/rerank";

        /** 粗召候选池大小（向量检索阶段先取这么多，再交给 reranker 精排） */
        private int rerankCandidateK = 20;

        /** 精排后保留的最终数量（实际拼入 LLM context 的 chunk 数） */
        private int rerankFinalK = 5;

        /** Rerank 请求超时（毫秒），CPU 上 bge-reranker-v2-m3 处理 20 条约 1-3 秒 */
        private int rerankTimeoutMs = 10000;

        // ====== BM25 稀疏检索配置 ======

        /** 是否启用 BM25 稀疏检索（Lucene + HanLP） */
        private boolean bm25Enabled = true;

        /** Lucene 索引存储目录 */
        private String luceneIndexPath = "./data/lucene";

        /** RRF 融合参数 k（标准值 60，值越大对排名靠前项的权重越高） */
        private int hybridRrfK = 60;
    }

    @Data
    public static class SessionConfig {
        /** 是否启用会话记忆 */
        private boolean enabled = true;

        /** 最大历史消息数（FIFO 截断，防无限增长） */
        private int maxHistory = 20;

        /** 会话过期时间(分钟) */
        private int ttlMinutes = 120;

        /** 上下文最大 token 数（超过则从最旧消息开始截断，0=不限制） */
        private int maxContextTokens = 8000;

        /** 自动压缩触发阈值（估算 token 超过此值时，调 LLM 压缩早期对话，0=不自动压缩） */
        private int compressThreshold = 6000;

        /** 自动压缩后保留最近几条消息原文（始终保持近期上下文完整） */
        private int compressKeepRecent = 6;
    }

    @Data
    public static class ProviderConfig {
        private String apiKey;
        private String baseUrl;
        /** 默认模型ID（不传model参数时使用） */
        private String defaultModel;
        /** Ollama 上下文窗口（token 数），其他 provider 忽略 */
        private int numCtx = 32768;
        /** 模型列表（yml 列表形式，含 id/name/max-tokens/billing/free-until） */
        private List<ModelInfo> models = new ArrayList<>();
    }

    @Data
    public static class ModelInfo {
        /** 模型 ID */
        private String id;
        private String name;
        private int maxTokens;
        /** 计费类型: free | paid，缺省 paid */
        private String billing = "paid";
        /** 免费截止日期（ISO yyyy-MM-dd），过期视同 paid；空 = 长期免费 */
        private LocalDate freeUntil;
    }

    @Data
    public static class AgentConfig {
        /** 是否启用通用 Shell 工具（默认关闭，危险！） */
        private boolean shellEnabled = false;

        /** Shell 命令超时秒数 */
        private int shellTimeout = 30;

        /**
         * 严格模式（默认开启）：
         *   true  — 拦截 ; | & $ ` > < 等 shell 元字符，仅允许简单命令
         *   false — 仅白名单限制，允许管道、重定向、变量等完整 shell 能力
         * 关闭后 LLM 可写入文件、管道组合命令等（类似 Claude Code）
         */
        private boolean shellStrict = true;

        /** 允许执行的命令白名单（逗号分隔），只允许白名单中的命令前缀 */
        private String shellAllowed = "ls,cat,head,tail,grep,curl,wget,echo,date,whoami,pwd,python3,pip3,node,npm,git,find,wc,sort,uniq,diff,file,stat,du,df,free,top,ps,env,printenv,tee,sed,awk,mkdir,cp,mv,touch,tree,less";

        /** 工具调用最大循环次数 */
        private int maxIterations = 5;

        /** 文件工具允许写入的基目录（逗号分隔，路径必须以其中之一开头） */
        private String allowedBaseDirs = "";

        /** 文件浏览允许的基目录（逗号分隔，为空则允许所有可读目录） */
        private String fileBrowserBaseDirs = "";

        /** 单次工具结果最大字符数（发给 LLM 前），超过则截断。3000 字符 ≈ 1000-1500 token */
        private int maxToolResultChars = 3000;

        /** Agent 循环内上下文最大 token 估算值（超过则压缩早期 tool_result），0=不限 */
        private int maxContextTokens = 6000;

        /**
         * 流式优先（true=推荐前端走 /chat/agent/stream）。
         * 启用后：非流式接口在响应头加 X-Stream-Recommended: true，
         * 前端默认走流式以便随时中断，节省 completion token。
         */
        private boolean streamFirst = true;
    }

    @Data
    public static class MultiAgentConfig {
        /** 是否启用多 Agent 协作 */
        private boolean enabled = false;

        /** 编排者 System Prompt（定义编排者的角色和行为） */
        private String orchestratorSystemPrompt =
                "你是一个任务编排者（Orchestrator）。你的职责是分析用户的问题，" +
                "判断需要哪些专业子 Agent 来回答，然后将问题分配给对应的子 Agent。\n" +
                "每个子 Agent 是一个专业角色（如市场分析师、风控专家、文档写作助手等），" +
                "它们会各自使用专业工具完成分析后返回结论。\n" +
                "收到所有子 Agent 的分析结果后，你需要综合它们的观点，给出最终的完整回答。\n\n" +
                "注意：\n" +
                "1. 根据问题性质选择合适的子 Agent，不要不必要的调用\n" +
                "2. 为每个子 Agent 提供清晰、具体的子问题\n" +
                "3. 如果用户要求写入文件或保存报告，必须调用 documentWriter Agent，并传入完整内容\n" +
                "4. 综合时要标注哪些结论来自哪个子 Agent\n" +
                "5. 如果问题简单不需要多个专家，可以直接回答";

        /** 子 Agent 定义列表 */
        private List<AgentDefinition> agents = new ArrayList<>();
    }

    @Data
    public static class TokenMeterConfig {
        /** 是否启用 Token 计量 */
        private boolean enabled = true;

        /** 默认每个 model 的总额度（token） */
        private long defaultQuota = 1000000;

        /** 额度到期日（yyyy-MM-dd） */
        private String resetDate = "2026-09-01";

        /** 预警阈值（百分比，超过此值打印 warn 日志） */
        private int alertThreshold = 80;

        /** 只计量这些 provider（逗号分隔），调不通的不计避免噪音 */
        private String trackedProviders = "qwen,opencode";

        /**
         * 预算硬熔断阈值（已用 quota 百分比，达到则拒绝新请求返回 429）。
         * 0=不熔断（仅观测）；典型 95（alertThreshold=80 是 warn，hardStopThreshold=95 是 stop）。
         */
        private int hardStopThreshold = 95;
    }

    @Data
    public static class RateLimitConfig {
        /** 是否启用限流 */
        private boolean enabled = true;

        /** 时间窗口大小（秒），默认 60 秒 */
        private int windowSeconds = 60;

        /** 窗口内最大请求数 */
        private int maxRequests = 20;

        /** 限流路径前缀（匹配此前缀的请求才限流） */
        private String pathPrefix = "/api/v1/";

        /** 白名单路径（逗号分隔，Ant 模式），跳过限流 */
        private String ignorePaths = "/api/v1/usage,/api/v1/models,/api/v1/agent/tools,/api/v1/orchestrator/agents";

        /** 是否信任反向代理的 X-Forwarded-For / X-Real-IP 头（生产环境有 Nginx 时开启） */
        private boolean trustedProxy = false;
    }

    /**
     * 思考模式配置
     * <p>
     * qwen3/qwen3.5 等模型默认开启深度思考，会消耗大量 token 和时间。
     * 对于 RAG 问答等场景，关闭思考可大幅降低延迟。
     */
    @Data
    public static class ThinkingConfig {
        /**
         * 是否禁用思考模式（true=全局追加 /no_think）
         * 设为 false 则允许模型自由思考
         */
        private boolean disabled = true;

        /**
         * 需要禁用思考的模型关键词（模型名包含任一关键词即匹配）
         * 默认匹配 qwen3、qwen3.5
         */
        private String disabledModels = "qwen3,qwen3.5";
    }

    /**
     * 并发限流配置
     * <p>
     * LLM 调用单次耗时数秒到数十秒，按 QPS 限流意义不大，
     * 关键是限制同时在飞的并发数（线程/连接/token 烧速都正比于并发）。
     * 与 RateLimitConfig（按 IP 滑动窗口防滥用）互补。
     */
    @Data
    public static class ConcurrencyConfig {
        /** 是否启用并发信号量限流 */
        private boolean enabled = true;

        /** 每个 provider 最大并发数（建议 10-20，100 并发场景下排队等待而非打爆上游） */
        private int maxConcurrentPerProvider = 10;

        /**
         * 获取信号量超时秒数（0=立即拒绝，>0=排队等待）。
         * 设 0 适合成本敏感场景（快速失败）；设 >0 适合体验优先（限流时排队等空位）。
         */
        private int acquireTimeoutSeconds = 0;
    }
}
