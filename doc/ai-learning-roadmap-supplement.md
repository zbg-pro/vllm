# AI 学习路线图 - 补充篇（2024-2025 前沿方向）

> 基于已完成阶段4.1（Transformer架构精读），跳过4.2-4.5，补充当前最流行前沿的实用方向。

---

## 🔥 当前最流行前沿的 AI 方向（2024-2025）

### 1. RAG（检索增强生成）+ 向量数据库

- 这是目前企业落地大模型最主流的方案
- 技术栈：LangChain / LlamaIndex + Milvus/Pinecone/Chroma
- 实用价值：让大模型基于你的私有数据回答问题，幻觉更少

### 2. Agent（智能体）开发

- 2024-2025年最火的方向，没有之一
- 框架：LangGraph、AutoGPT、CrewAI、MetaGPT
- 核心能力：让AI自主规划、调用工具、完成复杂任务
- 实际案例：AI编程助手、自动化工作流

### 3. Function Calling / Tool Use

- 让大模型调用外部API和工具
- OpenAI、Claude、Gemini都支持
- 这是构建Agent的基础能力

### 4. 多模态大模型

- GPT-4V、Claude 3、Gemini Pro Vision
- 能处理文本+图片+音频+视频
- 应用：图像理解、文档OCR、视频分析

### 5. 本地部署开源模型

- Ollama + Llama 3 / Qwen2 / Mistral
- vLLM 推理引擎
- 实用价值：数据隐私、成本控制、离线使用

### 6. Prompt Engineering 进阶

- Chain-of-Thought (CoT)
- Few-shot Learning
- ReAct 框架
- 这是和所有大模型交互的核心技能

---

## 📋 建议学习路径（实用导向）

```
当前已完成：阶段4.1（Transformer架构精读）
    ↓
┌─────────────────────────────────────────────────────┐
│  阶段5：大模型应用开发（最实用！）                       │
│                                                     │
│  5.1 Prompt Engineering 进阶                         │
│      - CoT、Few-shot、ReAct                         │
│                                                     │
│  5.2 RAG 实战                                        │
│      - 向量数据库 + LangChain                        │
│      - 构建企业知识库问答系统                          │
│                                                     │
│  5.3 Agent 开发                                      │
│      - LangGraph / Function Calling                 │
│      - 构建能调用工具的AI助手                         │
│                                                     │
│  5.4 本地模型部署                                     │
│      - Ollama + vLLM                                │
│      - 本地运行 Llama 3 / Qwen2                     │
│                                                     │
│  5.5 多模态应用                                       │
│      - 图像理解、文档解析                             │
└─────────────────────────────────────────────────────┘
```

---

## 💡 关键建议

### 关于阶段4.2-4.5（可以跳过，但建议了解概念）


| 主题                | 是否需要深入    | 说明                                 |
| ------------------- | --------------- | ------------------------------------ |
| 4.2 预训练          | ❌ 了解概念即可 | 知道什么是预训练、数据规模、算力需求 |
| 4.3 微调 (SFT/LoRA) | ⚠️ 可选       | 如果要用自己的数据定制模型才需要     |
| 4.4 RLHF/DPO        | ❌ 了解概念即可 | 知道模型对齐的基本原理               |
| 4.5 推理优化        | ⚠️ 可选       | vLLM已经帮你做了大部分工作           |

### 阶段5的内容才是真正有用的

优先级排序：

1. **RAG** — 90%的企业大模型项目都用这个
2. **Agent** — 2024-2025最热门方向
3. **本地部署** — 成本控制、数据安全
4. **Prompt Engineering** — 和所有大模型交互的核心技能
5. **多模态** — 未来趋势，按需学习

---

## 🛠️ 实战项目推荐

### 项目1：私有知识库问答系统（RAG）

- 技术栈：LangChain + Chroma/Milvus + OpenAI API
- 功能：上传文档 → 向量化存储 → 基于文档内容回答问题
- 难度：⭐⭐⭐
- 实用价值：⭐⭐⭐⭐⭐

### 项目2：智能Agent助手

- 技术栈：LangGraph + Function Calling
- 功能：能搜索网页、执行计算、写代码、调用API
- 难度：⭐⭐⭐⭐
- 实用价值：⭐⭐⭐⭐⭐

### 项目3：本地模型部署

- 技术栈：Ollama + Open WebUI
- 功能：本地运行 Llama 3 / Qwen2，完全离线可用
- 难度：⭐⭐
- 实用价值：⭐⭐⭐⭐

### 项目4：多模态文档解析

- 技术栈：GPT-4V / Claude 3 Vision
- 功能：上传图片/文档截图 → AI理解内容并提取信息
- 难度：⭐⭐⭐
- 实用价值：⭐⭐⭐⭐

---

## 📚 推荐学习资源

### 必读

- [LangChain 官方文档](https://python.langchain.com/)
- [LangGraph 教程](https://langchain-ai.github.io/langgraph/)
- [OpenAI Cookbook](https://cookbook.openai.com/)

### 推荐关注

- [Hugging Face](https://huggingface.co/) — 开源模型社区
- [Ollama](https://ollama.ai/) — 本地模型运行
- [vLLM](https://vllm.ai/) — 高性能推理引擎

---

> 📅 更新日期：2025年
>
> 💬 总结：跳过模型训练细节，聚焦应用开发，RAG + Agent 是当前最值得投入的方向。
