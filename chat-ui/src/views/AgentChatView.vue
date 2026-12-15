<template>
  <div class="flex h-full">
    <!-- 侧边栏 -->
    <aside class="w-72 bg-gray-900 flex flex-col border-r border-gray-800 shrink-0">
      <div class="p-4 border-b border-gray-800">
        <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
          <span>🤖</span> Agent
        </h1>
      </div>

      <!-- Agent 模式切换（紧凑一行） -->
      <div class="p-3 border-b border-gray-800">
        <div>
          <label class="block text-xs text-gray-500 mb-1">Agent 模式</label>
          <div class="flex rounded-lg overflow-hidden border border-gray-700">
            <button
              @click="agentMode = 'single'"
              :class="['flex-1 px-3 py-1.5 text-xs font-medium transition', agentMode === 'single' ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
            >🤖 单 Agent</button>
            <button
              @click="switchToOrchestrator"
              :class="['flex-1 px-3 py-1.5 text-xs font-medium transition', agentMode === 'orchestrator' ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
            >👥 多 Agent</button>
          </div>
          <p v-if="agentMode === 'orchestrator' && !agentsEnabled" class="text-xs text-amber-500 mt-1">多 Agent 未启用，将回退到单 Agent</p>
        </div>

      </div>

      <!-- 会话列表 -->
      <div class="flex-1 min-h-0 overflow-y-auto px-3 py-2">
        <div class="flex items-center justify-between px-3 py-1">
          <p class="text-xs text-gray-600">对话历史</p>
          <button @click="newSession" class="text-xs text-emerald-500 hover:text-emerald-400">+ 新建</button>
        </div>
        <div
          v-for="s in sessions"
          :key="s.id"
          @click="currentSessionId = s.id"
          class="group flex items-center gap-2 px-3 py-2 rounded-lg cursor-pointer text-sm transition"
          :class="s.id === currentSessionId ? 'bg-gray-800 text-white' : 'text-gray-400 hover:bg-gray-800/50 hover:text-gray-200'"
        >
          <span class="truncate flex-1">{{ s.title }}</span>
          <span v-if="sessionTokenTotal(s)" class="text-xs text-gray-700 shrink-0">{{ sessionTokenTotal(s) }} tok</span>
          <button
            v-if="sessions.length > 1"
            @click.stop="deleteSession(s.id)"
            class="opacity-0 group-hover:opacity-100 text-gray-500 hover:text-red-400 transition"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M6 18L18 6M6 6l12 12" />
            </svg>
          </button>
        </div>
      </div>

      <!-- Token 用量面板 -->
      <div class="border-t border-gray-800 p-3 space-y-2">
        <div class="flex items-center justify-between">
          <button @click="toggleUsagePanel" class="text-xs text-gray-500 hover:text-gray-300 flex items-center gap-1">
            <span>📊 Token 用量</span>
            <span class="text-gray-700">{{ usagePanelOpen ? '▼' : '▶' }}</span>
          </button>
          <button @click="fetchUsage" class="text-xs text-gray-600 hover:text-gray-400" title="刷新">🔄</button>
        </div>

        <div v-if="usagePanelOpen" class="space-y-2">
          <div v-if="usageLoading" class="text-xs text-gray-600">加载中...</div>

          <div v-else-if="!usageData?.providers" class="text-xs text-gray-600">
            {{ usageData?.redisAvailable === false ? '⚠️ Redis 不可用' : '暂无数据' }}
          </div>

          <template v-else>
            <div class="text-xs text-gray-500 flex justify-between">
              <span>到期日: <span class="text-amber-400">{{ usageData.resetDate }}</span></span>
            </div>

            <div v-for="(pData, provider) in usageData.providers" :key="provider" class="space-y-1">
              <div v-for="(mData, modelName) in pData.models" :key="modelName"
                class="bg-gray-800/50 rounded-lg p-2 space-y-1">
                <!-- 进度条 -->
                <div class="flex items-center justify-between text-xs">
                  <span class="text-gray-400 truncate flex-1">{{ modelName }}</span>
                  <span :class="mData.percent > 80 ? 'text-red-400' : mData.percent > 50 ? 'text-amber-400' : 'text-emerald-400'">
                    {{ mData.percent }}%
                  </span>
                </div>
                <div class="w-full bg-gray-700 rounded-full h-1.5 overflow-hidden">
                  <div
                    :class="['h-full rounded-full transition-all', mData.percent > 80 ? 'bg-red-500' : mData.percent > 50 ? 'bg-amber-500' : 'bg-emerald-500']"
                    :style="{ width: Math.min(mData.percent, 100) + '%' }"
                  ></div>
                </div>
                <!-- 数据明细 -->
                <div class="flex items-center justify-between text-xs text-gray-600">
                  <span>{{ formatTokenNum(mData.used) }} / {{ formatTokenNum(mData.quota) }}</span>
                  <div class="flex items-center gap-1">
                    <button @click="openQuotaEditor(provider, modelName, mData.quota)" class="text-gray-600 hover:text-blue-400" title="调整额度">✏️</button>
                    <button @click="resetUsage(provider, modelName)" class="text-gray-600 hover:text-amber-400" title="重置用量">↻</button>
                  </div>
                </div>
              </div>
            </div>
          </template>
        </div>
      </div>
      <!-- 设置：底部抽屉（模型 / 流式 / 工具） -->
      <details class="sidebar-settings">
        <summary>⚙ Agent 设置</summary>
        <div class="sidebar-settings-panel space-y-3">

        <div>
          <label class="block text-xs text-gray-500 mb-1">提供商</label>
          <select
            v-model="chatStore.provider"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="qwen">通义千问</option>
            <option value="ollama">ollama-local</option>
            <option value="deepseek">DeepSeek</option>
            <option value="openai">OpenAI</option>
            <option value="opencode">OpenCode Go</option>
          </select>
        </div>

        <div>
          <label class="block text-xs text-gray-500 mb-1">模型</label>
          <select
            v-model="chatStore.model"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="">默认 ({{ agentDefaultModelLabel }})</option>
            <option v-if="agentModelsLoading" value="" disabled>加载中...</option>
            <option v-for="m in agentAvailableModels" :key="m.id" :value="m.id">{{ modelLabel(m) }}{{ billingTag(m) }}</option>
          </select>
          <p v-if="agentModelsError" class="text-xs text-amber-400 mt-1">
            {{ agentModelsError }}（使用默认列表）
          </p>
        </div>

        <!-- 流式输出开关 -->
        <div class="flex items-center justify-between">
          <div>
            <label class="block text-xs text-gray-500">流式输出 (SSE)</label>
            <p class="text-xs text-gray-700 mt-0.5">{{ streamMode ? '逐 token 实时显示' : '等待完整结果' }}</p>
          </div>
          <button
            @click="streamMode = !streamMode"
            :class="['relative inline-flex h-6 w-11 items-center rounded-full transition shrink-0', streamMode ? 'bg-emerald-600' : 'bg-gray-700']"
          >
            <span :class="['inline-block h-4 w-4 transform rounded-full bg-white transition', streamMode ? 'translate-x-6' : 'translate-x-1']" />
          </button>
        </div>

        <!-- 单 Agent 模式：可用工具列表 -->
        <div v-if="agentMode === 'single'">
          <p class="text-xs text-gray-500 mb-1">可用工具 ({{ tools.length }})</p>
          <div class="space-y-1 max-h-48 overflow-y-auto pr-1">
            <div v-if="toolsLoading" class="text-xs text-gray-600">加载中...</div>
            <div v-else-if="tools.length === 0" class="text-xs text-gray-600">无可用工具</div>
            <div v-for="tool in tools" :key="tool.function.name"
              class="flex items-start gap-2 text-xs text-gray-400 bg-gray-800/50 rounded px-2 py-1.5 overflow-hidden"
              :title="tool.function.description">
              <span class="shrink-0 mt-0.5">{{ toolIcon(tool.function.name) }}</span>
              <div class="min-w-0">
                <div class="text-gray-300 font-medium">{{ tool.function.name }}</div>
                <div class="text-gray-600 leading-relaxed line-clamp-2">{{ tool.function.description }}</div>
              </div>
            </div>
          </div>
        </div>

        <!-- 多 Agent 模式：子 Agent 列表 -->
        <div v-else>
          <p class="text-xs text-gray-500 mb-1">子 Agent（专家）({{ subAgents.length }})</p>
          <div class="space-y-1 max-h-48 overflow-y-auto pr-1">
            <div v-if="agentsLoading" class="text-xs text-gray-600">加载中...</div>
            <div v-else-if="subAgents.length === 0" class="text-xs text-gray-600">无可用 Agent</div>
            <div v-for="agent in subAgents" :key="agent.name"
              class="flex items-start gap-2 text-xs text-gray-400 bg-gray-800/50 rounded px-2 py-1.5 overflow-hidden"
              :title="agent.description">
              <span class="shrink-0 mt-0.5">{{ agentIcon(agent.name) }}</span>
              <div class="min-w-0">
                <div class="text-gray-300 font-medium">{{ agent.name }}</div>
                <div class="text-gray-600 leading-relaxed line-clamp-2">{{ agent.description }}</div>
                <div v-if="agent.allowedTools?.length" class="text-gray-700 mt-0.5">
                  工具: {{ agent.allowedTools.join(', ') }}
                </div>
              </div>
            </div>
          </div>
        </div>
              </div>
      </details>

    </aside>

    <!-- 聊天主区域 -->
    <main class="flex-1 flex flex-col min-w-0">
      <!-- 消息列表 -->
      <div ref="messagesContainer" class="flex-1 min-h-0 overflow-y-auto p-4 space-y-4">
        <div v-if="currentMessages.length === 0 && !loading" class="flex items-center justify-center h-full">
          <div class="text-center text-gray-600 max-w-lg">
            <div class="text-5xl mb-4">{{ agentMode === 'orchestrator' ? '👥' : '🤖' }}</div>
            <p class="text-xl font-medium text-gray-400">{{ agentMode === 'orchestrator' ? 'Multi-Agent 编排模式' : 'AI Agent 模式' }}</p>
            <p v-if="agentMode === 'single'" class="text-sm mt-3 leading-relaxed">
              Agent 会<strong class="text-emerald-400">自动判断是否需要调用工具</strong>来回答你的问题。
              <br/>你不需要指定用什么工具，只需用自然语言提问即可。
            </p>
            <p v-else class="text-sm mt-3 leading-relaxed">
              编排者（Orchestrator）会<strong class="text-emerald-400">分析你的问题，分配给专业子 Agent</strong>，
              <br/>各子 Agent 独立调用工具分析后，编排者综合所有结论给出回答。
            </p>
            <!-- 示例提问 -->
            <div class="mt-5 space-y-2 text-left">
              <p class="text-xs text-gray-500 text-center mb-2">试试这些问题：</p>
              <div class="grid gap-2">
                <button v-if="agentMode === 'single'" @click="useExample('BTC 现在多少钱？')" class="text-left text-sm text-gray-400 bg-gray-800/60 hover:bg-gray-700/60 rounded-lg px-3 py-2 transition border border-gray-700/50">
                  <span class="text-emerald-400">💰</span> BTC 现在多少钱？
                </button>
                <button v-if="agentMode === 'single'" @click="useExample('ETH 和 BTC 今天哪个涨得多？')" class="text-left text-sm text-gray-400 bg-gray-800/60 hover:bg-gray-700/60 rounded-lg px-3 py-2 transition border border-gray-700/50">
                  <span class="text-emerald-400">📊</span> ETH 和 BTC 今天哪个涨得多？
                </button>
                <button v-if="agentMode === 'single'" @click="useExample('帮我查一下最新的加密货币新闻')" class="text-left text-sm text-gray-400 bg-gray-800/60 hover:bg-gray-700/60 rounded-lg px-3 py-2 transition border border-gray-700/50">
                  <span class="text-emerald-400">📰</span> 帮我查一下最新的加密货币新闻
                </button>
                <button v-if="agentMode === 'orchestrator'" @click="useExample('分析 BTC 市场并给出交易建议')" class="text-left text-sm text-gray-400 bg-gray-800/60 hover:bg-gray-700/60 rounded-lg px-3 py-2 transition border border-gray-700/50">
                  <span class="text-emerald-400">📊</span> 分析 BTC 市场并给出交易建议
                </button>
                <button v-if="agentMode === 'orchestrator'" @click="useExample('ETH 和 SOL 哪个更值得投资？从行情和风险两个角度分析')" class="text-left text-sm text-gray-400 bg-gray-800/60 hover:bg-gray-700/60 rounded-lg px-3 py-2 transition border border-gray-700/50">
                  <span class="text-emerald-400">⚖️</span> ETH 和 SOL 哪个更值得投资？从行情和风险两个角度分析
                </button>
              </div>
            </div>
            <!-- 模式切换提示 -->
            <div class="mt-6 flex items-center justify-center gap-4 text-xs text-gray-600">
              <router-link to="/" class="hover:text-gray-400 transition">💬 普通聊天</router-link>
              <span class="text-gray-700">|</span>
              <span class="text-emerald-500">🤖 Agent 模式（当前）</span>
              <span class="text-gray-700">|</span>
              <router-link to="/rag" class="hover:text-gray-400 transition">📚 知识库问答</router-link>
            </div>
          </div>
        </div>

        <template v-for="(msg, i) in currentMessages" :key="i">
          <!-- 压缩分界线 -->
          <div v-if="session_compressedDividerAt(currentSession, i)" class="flex items-center gap-2 my-2 text-xs text-gray-600">
            <div class="flex-1 border-t border-gray-700/50"></div>
            <span>📦 以上对话已压缩为摘要，后续对话使用摘要</span>
            <div class="flex-1 border-t border-gray-700/50"></div>
          </div>
          <!-- 用户消息 -->
          <div v-if="msg.role === 'user'" class="flex justify-end group">
            <div class="max-w-[80%]">
              <div class="bg-emerald-600/20 border border-emerald-600/30 rounded-2xl rounded-br-md px-4 py-3">
                <p class="text-sm text-gray-200 whitespace-pre-wrap">{{ msg.content }}</p>
              </div>
              <div class="flex items-center justify-end gap-2 mt-0.5 mr-1">
                <span v-if="msg.time" class="text-xs text-gray-700">{{ msg.time }}</span>
                <button @click="removeMessage(i)" class="text-xs text-gray-700 hover:text-red-400 transition opacity-100 md:opacity-0 md:group-hover:opacity-100">删除</button>
              </div>
            </div>
          </div>

          <!-- AI 消息 -->
          <div v-else-if="msg.role === 'assistant'" class="flex gap-3 group">
            <div class="w-8 h-8 bg-gray-800 rounded-lg flex items-center justify-center shrink-0 mt-1">
              <span class="text-sm">🤖</span>
            </div>
            <div class="max-w-[80%]">
              <div class="bg-gray-800/80 rounded-2xl rounded-bl-md px-4 py-3">
              <!-- 工具/Agent 调用过程展示 -->
              <ToolStepList :steps="msg.toolSteps || []" />
              <!-- AI 回答内容 -->
              <div v-if="msg.content" class="text-sm text-gray-200 leading-relaxed overflow-hidden">
                <div class="prose-agent" v-html="renderMarkdown(msg.content)"></div>
              </div>
              <!-- 等待中的实时执行日志 -->
              <div v-else-if="loading && i === currentMessages.length - 1" class="text-sm text-gray-500 space-y-1">
                <div class="flex items-center gap-2">
                  <svg class="w-4 h-4 animate-spin shrink-0" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                    <circle cx="12" cy="12" r="10" stroke="currentColor" stroke-width="3" class="opacity-25" />
                    <path d="M4 12a8 8 0 018-8" stroke="currentColor" stroke-width="3" class="opacity-75" />
                  </svg>
                  <span class="animate-pulse">{{ pendingLogs.length > 0 ? pendingLogs[pendingLogs.length - 1] : '思考中...' }}</span>
                </div>
                <!-- 执行日志列表 -->
                <div v-if="pendingLogs.length > 0" class="mt-2 space-y-0.5 text-xs font-mono bg-gray-900/60 rounded-lg p-2 border border-gray-700/50">
                  <div v-for="(log, li) in pendingLogs" :key="li" class="flex items-start gap-2" :class="log.includes('✅') ? 'text-emerald-400' : log.includes('❌') ? 'text-red-400' : 'text-gray-500'">
                    <span class="text-gray-700 shrink-0">{{ formatTime(logTimestamps[li]) }}</span>
                    <span>{{ log }}</span>
                  </div>
                </div>
              </div>
              <!-- 消息元信息栏：时间 + Token + 耗时 + 操作按钮 -->
              <div class="flex items-center gap-3 mt-1 ml-1 text-xs text-gray-700">
                <span v-if="msg.time">{{ msg.time }}</span>
                <template v-if="msg.promptTokens">
                  <span class="text-gray-600">·</span>
                  <span class="text-blue-600/70" title="输入/输出 Token">{{ msg.promptTokens }} → {{ msg.completionTokens }} tokens</span>
                </template>
                <span v-if="msg.elapsed" class="text-gray-600">·</span>
                <span v-if="msg.elapsed" class="text-gray-600">{{ msg.elapsed }}s</span>
                <!-- 操作按钮（hover 显示） -->
                <div class="flex items-center gap-1 ml-auto opacity-100 md:opacity-0 md:group-hover:opacity-100 transition">
                  <button v-if="msg.content && !msg.isSystem" @click="copyMessage(msg)" class="text-gray-600 hover:text-gray-300 px-1" :title="msg._copied ? '已复制' : '复制'">
                    <span v-if="msg._copied">✅</span>
                    <svg v-else class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24"><path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M8 16H6a2 2 0 01-2-2V6a2 2 0 012-2h8a2 2 0 012 2v2m-6 12h8a2 2 0 002-2v-8a2 2 0 00-2-2h-8a2 2 0 00-2 2v8a2 2 0 002 2z" /></svg>
                  </button>
                  <button v-if="msg.content && !msg.isSystem" @click="regenerateMessage(i)" class="text-gray-600 hover:text-gray-300 px-1" title="重新生成">
                    <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24"><path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" /></svg>
                  </button>
                  <button v-if="!msg.isSystem" @click="removeMessage(i)" class="text-gray-600 hover:text-red-400 px-1" title="删除这条消息">
                    <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24"><path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" /></svg>
                  </button>
                </div>
              </div>
              </div>
            </div>
          </div>
        </template>
      </div>

      <!-- HITL: 人类问题卡片 -->
      <div v-if="pendingHumanQuestion" class="border-t border-gray-800 bg-gray-900/80 backdrop-blur p-4">
        <div class="max-w-3xl mx-auto">
          <div class="bg-amber-900/30 border border-amber-600/50 rounded-xl p-4 space-y-3">
            <div class="flex items-center gap-2 text-amber-400 font-medium">
              <span class="text-lg">🤔</span>
              <span>Agent 需要您的确认</span>
            </div>
            
            <div class="text-white text-sm">
              {{ pendingHumanQuestion.question }}
            </div>

            <!-- 推荐选项 -->
            <div v-if="pendingHumanQuestion.recommendation" class="text-xs text-amber-300">
              💡 推荐: {{ pendingHumanQuestion.recommendation }}
              <span v-if="pendingHumanQuestion.recommendationReason" class="text-gray-400">
                - {{ pendingHumanQuestion.recommendationReason }}
              </span>
            </div>

            <!-- 选项按钮 -->
            <div v-if="pendingHumanQuestion.options && pendingHumanQuestion.options.length > 0" 
                 class="flex flex-wrap gap-2">
              <button
                v-for="(option, idx) in pendingHumanQuestion.options"
                :key="idx"
                @click="selectOption(option)"
                class="px-3 py-1.5 text-sm rounded-lg transition-colors"
                :class="option === pendingHumanQuestion.recommendation 
                  ? 'bg-amber-600 hover:bg-amber-500 text-white' 
                  : 'bg-gray-700 hover:bg-gray-600 text-gray-200'"
              >
                {{ option }}
              </button>
            </div>

            <!-- 自由输入 -->
            <div class="flex gap-2">
              <input
                v-model="humanAnswer"
                type="text"
                placeholder="或输入您的回答..."
                class="flex-1 bg-gray-800 border border-gray-600 rounded-lg px-3 py-2 text-sm text-white placeholder-gray-500 focus:outline-none focus:border-amber-500"
                @keyup.enter="submitHumanAnswer"
              />
              <button
                @click="submitHumanAnswer"
                :disabled="!humanAnswer.trim()"
                class="px-4 py-2 bg-amber-600 hover:bg-amber-500 disabled:bg-gray-600 disabled:cursor-not-allowed text-white text-sm font-medium rounded-lg transition-colors"
              >
                确认
              </button>
            </div>
          </div>
        </div>
      </div>

      <!-- 输入区域 -->
      <div class="border-t border-gray-800 bg-gray-900/80 backdrop-blur p-4">
        <div class="max-w-3xl mx-auto">
          <!-- 压缩状态提示 -->
          <div v-if="compressing" class="mb-2 text-xs text-amber-400 flex items-center gap-2">
            <svg class="w-4 h-4 animate-spin" fill="none" stroke="currentColor" viewBox="0 0 24 24">
              <circle cx="12" cy="12" r="10" stroke="currentColor" stroke-width="3" class="opacity-25" />
              <path d="M4 12a8 8 0 018-8" stroke="currentColor" stroke-width="3" class="opacity-75" />
            </svg>
            正在压缩对话上下文...
          </div>
          <div class="flex gap-3 items-end relative">
          <!-- @ 文件下拉 -->
          <div v-if="filePicker.show" class="absolute bottom-full mb-2 left-0 w-96 max-h-64 overflow-y-auto bg-gray-800 border border-gray-700 rounded-xl shadow-2xl z-50">
            <div class="sticky top-0 bg-gray-800 border-b border-gray-700 px-3 py-2 text-xs text-gray-500 flex items-center justify-between">
              <span>📁 {{ filePicker.currentPath || '文件浏览' }}</span>
              <span class="text-gray-600">↑↓ 选择 · Enter 确认 · Esc 关闭</span>
            </div>
            <div v-if="filePicker.loading" class="px-3 py-4 text-xs text-gray-500 text-center">加载中...</div>
            <div v-else>
              <button
                v-for="(f, fi) in filePicker.files"
                :key="fi"
                @click="selectFile(f)"
                @mouseenter="filePicker.selectedIdx = fi"
                :class="['w-full flex items-center gap-2 px-3 py-2 text-sm text-left transition', fi === filePicker.selectedIdx ? 'bg-emerald-600/30 text-white' : 'text-gray-400 hover:bg-gray-700/50']"
              >
                <span>{{ f.isDir ? '📁' : fileIcon(f.ext) }}</span>
                <span class="flex-1 truncate">{{ f.name }}</span>
                <span v-if="f.size" class="text-xs text-gray-600">{{ formatSize(f.size) }}</span>
              </button>
              <div v-if="filePicker.files.length === 0 && !filePicker.loading" class="px-3 py-4 text-xs text-gray-600 text-center">无文件</div>
            </div>
          </div>

          <!-- / 命令下拉 -->
          <div v-if="cmdPicker.show" class="absolute bottom-full mb-2 left-0 w-80 max-h-64 overflow-y-auto bg-gray-800 border border-gray-700 rounded-xl shadow-2xl z-50">
            <div class="sticky top-0 bg-gray-800 border-b border-gray-700 px-3 py-2 text-xs text-gray-500">
              ⚡ 斜杠命令 · ↑↓ 选择 · Enter 确认
            </div>
            <button
              v-for="(cmd, ci) in cmdPicker.filtered"
              :key="ci"
              @click="executeSlashCommand(cmd)"
              @mouseenter="cmdPicker.selectedIdx = ci"
              :class="['w-full flex items-center gap-3 px-3 py-2.5 text-sm text-left transition', ci === cmdPicker.selectedIdx ? 'bg-emerald-600/30 text-white' : 'text-gray-400 hover:bg-gray-700/50']"
            >
              <span class="text-lg">{{ cmd.icon }}</span>
              <div class="flex-1 min-w-0">
                <div class="text-gray-300 font-medium">/{{ cmd.name }}</div>
                <div class="text-xs text-gray-600 truncate">{{ cmd.desc }}</div>
              </div>
            </button>
          </div>

          <textarea
            ref="inputRef"
            v-model="input"
            @keydown.enter="onEnter"
            @keydown.up.prevent="pickerUp"
            @keydown.down.prevent="pickerDown"
            @keydown.esc="closePickers"
            @input="onInput"
            rows="1"
            :placeholder="agentMode === 'orchestrator' ? '输入问题，编排者会分配给专业子 Agent...' : '输入问题让 Agent 自主调用工具...'"
            :disabled="loading"
            class="flex-1 bg-gray-800 border border-gray-700 rounded-xl px-4 py-3 text-sm resize-none focus:outline-none focus:border-emerald-500 placeholder-gray-600 max-h-60 overflow-y-auto leading-relaxed"
          ></textarea>
          <button
            @click="onSend"
            :disabled="loading || !input.trim()"
            class="p-3 rounded-xl transition shrink-0 bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500"
          >
            <svg class="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M12 19l9 2-9-18-9 18 9-2zm0 0v-8" />
            </svg>
          </button>
          </div>
          <!-- 快捷键提示栏 -->
          <div class="flex items-center justify-center gap-4 mt-2 text-xs text-gray-600">
            <span class="flex items-center gap-1">
              <kbd class="px-1.5 py-0.5 bg-gray-800 border border-gray-700 rounded text-gray-500">@</kbd>
              <span>选择文件</span>
            </span>
            <span class="text-gray-700">·</span>
            <span class="flex items-center gap-1">
              <kbd class="px-1.5 py-0.5 bg-gray-800 border border-gray-700 rounded text-gray-500">/</kbd>
              <span>斜杠命令 <span class="text-gray-700">(clear / compress / tools...)</span></span>
            </span>
            <span class="text-gray-700">·</span>
            <span class="flex items-center gap-1">
              <kbd class="px-1.5 py-0.5 bg-gray-800 border border-gray-700 rounded text-gray-500">↑↓</kbd>
              <span>导航</span>
            </span>
            <span class="text-gray-700">·</span>
            <span class="flex items-center gap-1">
              <kbd class="px-1.5 py-0.5 bg-gray-800 border border-gray-700 rounded text-gray-500">Enter</kbd>
              <span>发送</span>
            </span>
          </div>
        </div>
      </div>
    </main>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, nextTick, watch } from 'vue'
import { useChatStore } from '../stores/chat'
import { useMarkdown } from '../composables/useMarkdown'
import { useModels, FALLBACK_MODELS, billingTag, modelLabel } from '../composables/useModels'
import ToolStepList from '../components/ToolStepList.vue'

const chatStore = useChatStore()
const { renderMarkdown } = useMarkdown()

// 模型动态拉取
const { availableModels: agentAvailableModels, modelsLoading: agentModelsLoading, modelsError: agentModelsError } =
  useModels(computed(() => chatStore.provider))
const agentDefaultModelLabel = computed(() => {
  const fb = FALLBACK_MODELS[chatStore.provider]
  return fb && fb.length ? fb[0] : '自动选择'
})

const API_BASE = '/api/v1'
const STORAGE_KEY = 'vllm-agent-chat-state'

const input = ref('')
const inputRef = ref(null)
const messagesContainer = ref(null)
const loading = ref(false)
const compressing = ref(false)
const tools = ref([])
const toolsLoading = ref(true)
const agentMode = ref('single')
const subAgents = ref([])
const agentsLoading = ref(true)
const agentsEnabled = ref(false)
const pendingLogs = ref([])
const logTimestamps = ref([])
const streamMode = ref(true)

// HITL 状态
const pendingHumanQuestion = ref(null)
const humanAnswer = ref('')
const humanSessionId = ref('')

// ---- Token 用量面板 ----
const usageData = ref(null)
const usageLoading = ref(false)
const usagePanelOpen = ref(false)

async function fetchUsage() {
  usageLoading.value = true
  try {
    const resp = await fetch(`${API_BASE}/usage`)
    usageData.value = await resp.json()
  } catch (e) {
    console.warn('[Agent] Failed to load usage:', e)
  } finally {
    usageLoading.value = false
  }
}

function toggleUsagePanel() {
  usagePanelOpen.value = !usagePanelOpen.value
  if (usagePanelOpen.value && !usageData.value) {
    fetchUsage()
  }
}

function formatTokenNum(n) {
  if (!n || n === 0) return '0'
  if (n >= 10000) return (n / 10000).toFixed(1) + '万'
  return n.toLocaleString()
}

async function updateQuota(provider, model, quota) {
  try {
    const resp = await fetch(`${API_BASE}/usage/quota`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ provider, model, quota }),
    })
    const data = await resp.json()
    if (data.error) {
      appendSystemMessage(`❌ 额度更新失败: ${data.error}`)
    } else {
      appendSystemMessage(`✅ ${provider}/${model} 额度已更新为 ${formatTokenNum(quota)}`)
      fetchUsage()
    }
  } catch (e) {
    appendSystemMessage(`❌ 额度更新失败: ${e.message}`)
  }
}

async function resetUsage(provider, model) {
  if (!confirm(`确认重置 ${provider}/${model} 的已用 token 为 0？\n（额度保持不变）`)) return
  try {
    const resp = await fetch(`${API_BASE}/usage/reset`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ provider, model }),
    })
    const data = await resp.json()
    if (data.error) {
      appendSystemMessage(`❌ 重置失败: ${data.error}`)
    } else {
      appendSystemMessage(`✅ ${provider}/${model} 用量已重置`)
      fetchUsage()
    }
  } catch (e) {
    appendSystemMessage(`❌ 重置失败: ${e.message}`)
  }
}

function openQuotaEditor(provider, model, currentQuota) {
  const input = prompt(`调整 ${provider}/${model} 的总额度（token）:`, currentQuota)
  if (input === null) return
  const quota = parseInt(input)
  if (isNaN(quota) || quota < 0) {
    appendSystemMessage('❌ 额度必须是正整数')
    return
  }
  updateQuota(provider, model, quota)
}

function addLog(msg) {
  pendingLogs.value.push(msg)
  logTimestamps.value.push(Date.now())
  scrollToBottom()
}

function clearLogs() {
  pendingLogs.value = []
  logTimestamps.value = []
}

function formatTime(ts) {
  const d = new Date(ts)
  const mo = String(d.getMonth() + 1).padStart(2, '0')
  const da = String(d.getDate()).padStart(2, '0')
  const hh = String(d.getHours()).padStart(2, '0')
  const mi = String(d.getMinutes()).padStart(2, '0')
  const ss = String(d.getSeconds()).padStart(2, '0')
  return `${mo}-${da} ${hh}:${mi}:${ss}`
}

function nowTime() {
  return formatTime(Date.now())
}

// ---- @ 文件选择器 ----
const filePicker = reactive({
  show: false,
  files: [],
  currentPath: '',
  selectedIdx: 0,
  loading: false,
})

// ---- / 斜杠命令 ----
const slashCommands = [
  { name: 'clear',   icon: '🧹', desc: '清空当前会话消息', action: clearMessages },
  { name: 'compress', icon: '📦', desc: '压缩对话上下文（节省 token）', action: compressContext },
  { name: 'tools',   icon: '🔧', desc: '查看可用工具列表', action: showToolsInfo },
  { name: 'agents',  icon: '👥', desc: '查看子 Agent 列表', action: showAgentsInfo },
  { name: 'mode',    icon: '🔀', desc: '切换 Agent 模式（单/多）', action: switchMode },
  { name: 'new',     icon: '✨', desc: '新建会话', action: newSession },
  { name: 'help',    icon: '💡', desc: '查看帮助信息', action: showHelp },
  { name: 'provider', icon: '🔌', desc: '切换提供商（qwen/deepseek/openai）', action: switchProvider },
]

const cmdPicker = reactive({
  show: false,
  filtered: [],
  selectedIdx: 0,
})

// 从 localStorage 恢复
function loadState() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    return raw ? JSON.parse(raw) : null
  } catch { return null }
}

function saveState() {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify({
      sessions: sessions,
      currentSessionId: currentSessionId.value,
    }))
  } catch (e) {
    console.warn('[Agent] localStorage save failed:', e)
  }
}

const saved = loadState()
const sessions = reactive(saved?.sessions || [{ id: 'agent_default', title: 'Agent 新对话', messages: [] }])
const currentSessionId = ref(saved?.currentSessionId || 'agent_default')

const currentSession = computed(() => sessions.find(s => s.id === currentSessionId.value))
const currentMessages = computed(() => currentSession.value?.messages || [])

// 状态变化自动持久化
watch([sessions, currentSessionId], saveState, { deep: true })

onMounted(() => {
  fetchTools()
  fetchAgents()
  inputRef.value?.focus()
})

async function fetchAgents() {
  try {
    const resp = await fetch(`${API_BASE}/orchestrator/agents`)
    const data = await resp.json()
    subAgents.value = data.agents || []
    agentsEnabled.value = data.enabled || false
  } catch (e) {
    console.warn('[Agent] Failed to load agents:', e)
  } finally {
    agentsLoading.value = false
  }
}

async function fetchTools() {
  try {
    const resp = await fetch(`${API_BASE}/agent/tools`)
    const data = await resp.json()
    tools.value = data.tools || []
  } catch (e) {
    console.warn('[Agent] Failed to load tools:', e)
  } finally {
    toolsLoading.value = false
  }
}

function newSession() {
  const id = 'agent_' + Date.now()
  sessions.unshift({ id, title: 'Agent 新对话', messages: [] })
  currentSessionId.value = id
}

function deleteSession(id) {
  if (sessions.length <= 1) return
  const idx = sessions.findIndex(s => s.id === id)
  if (idx === -1) return
  sessions.splice(idx, 1)
  if (currentSessionId.value === id) {
    currentSessionId.value = sessions[0].id
  }
}

function useExample(text) {
  input.value = text
  onSend()
}

function onEnter(e) {
  // 下拉打开时 Enter = 选择当前项
  if (filePicker.show) {
    e.preventDefault()
    const f = filePicker.files[filePicker.selectedIdx]
    if (f) selectFile(f)
    return
  }
  if (cmdPicker.show) {
    e.preventDefault()
    const cmd = cmdPicker.filtered[cmdPicker.selectedIdx]
    if (cmd) executeSlashCommand(cmd)
    return
  }
  // 正常发送
  onSend(e)
}

function onSend(e) {
  if (e?.isComposing) return
  // 下拉打开时 Enter 是选择，不是发送
  if (filePicker.show || cmdPicker.show) return
  const text = input.value.trim()
  if (!text || loading.value) return
  input.value = ''
  closePickers()
  sendMessage(text)
}

// ---- 输入框自适应高度：内容增多时自动增高，最高 240px，超出后内部滚动 ----
function autoResize() {
  const el = inputRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 240) + 'px'
}

// 监听输入内容变化，DOM 更新后再调整高度（兼容中文输入法等场景）
watch(input, () => nextTick(autoResize))

// ---- 输入检测：@ 和 / 触发 ----
function onInput() {
  const text = input.value
  const cursorPos = inputRef.value?.selectionStart ?? text.length
  const before = text.substring(0, cursorPos)

  // 检测 @ 触发（前面是空格或行首）
  const atMatch = before.match(/(?:^|\s)@([^\s]*)$/)
  if (atMatch) {
    if (!filePicker.show) openFilePicker()
    return
  }

  // 检测 / 触发（在行首或空格后）
  const slashMatch = before.match(/(?:^|\s)\/([^\s]*)$/)
  if (slashMatch) {
    openCmdPicker(slashMatch[1])
    return
  }

  // 关闭下拉
  closePickers()
}

// ---- 文件选择器 ----
async function openFilePicker() {
  filePicker.show = true
  filePicker.selectedIdx = 0
  if (!filePicker.currentPath) {
    filePicker.currentPath = '.'
  }
  await loadFiles(filePicker.currentPath)
}

async function loadFiles(path) {
  filePicker.loading = true
  filePicker.currentPath = path
  try {
    const resp = await fetch(`${API_BASE}/agent/files?path=${encodeURIComponent(path)}`)
    const data = await resp.json()
    filePicker.files = data.files || []
    filePicker.selectedIdx = 0
  } catch (e) {
    console.warn('[Agent] Load files failed:', e)
    filePicker.files = []
  } finally {
    filePicker.loading = false
  }
}

function selectFile(f) {
  if (f.isDir) {
    // 目录 → 进入子目录
    loadFiles(f.path)
  } else {
    // 文件 → 插入路径到输入框
    const text = input.value
    const cursorPos = inputRef.value?.selectionStart ?? text.length
    const before = text.substring(0, cursorPos)
    const after = text.substring(cursorPos)
    // 替换 @ 触发部分为文件路径
    const newBefore = before.replace(/(@)[^\s@]*$/, `$1${f.path}`)
    input.value = newBefore + ' ' + after
    filePicker.show = false
    nextTick(() => inputRef.value?.focus())
  }
}

// ---- 斜杠命令 ----
function openCmdPicker(query) {
  cmdPicker.show = true
  cmdPicker.filtered = slashCommands.filter(c =>
    !query || c.name.startsWith(query.replace('/', ''))
  )
  cmdPicker.selectedIdx = 0
}

function executeSlashCommand(cmd) {
  // 清除输入框中的 / 触发文本
  const text = input.value
  input.value = text.replace(/\/[^\s]*$/, '').trimEnd()
  cmdPicker.show = false
  filePicker.show = false
  cmd?.action?.()
}

// ---- 斜杠命令实现 ----
function clearMessages() {
  const session = currentSession.value
  if (session) {
    session.messages = []
    session.title = 'Agent 新对话'
    saveState()
  }
}

async function compressContext() {
  const session = currentSession.value
  if (!session || session.messages.length < 3) {
    appendSystemMessage('对话太短，无需压缩（至少需要 3 条消息）')
    return
  }

  compressing.value = true
  try {
    const historyMessages = session.messages
      .filter(msg => msg.role === 'user' || (msg.role === 'assistant' && msg.content && !msg.isSystem))
      .map(msg => ({ role: msg.role, content: msg.content }))

    const resp = await fetch(`${API_BASE}/chat/compress`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        provider: chatStore.provider || 'qwen',
        model: chatStore.model || undefined,
        messages: historyMessages,
      }),
    })
    const data = await resp.json()

    if (data.error) {
      appendSystemMessage(`❌ 压缩失败: ${data.error.message || JSON.stringify(data.error)}`)
    } else {
      const summary = data.content || '(压缩结果为空)'
      // 非破坏式：消息全部保留，只记录摘要和压缩边界
      session.compressedSummary = summary
      session.compressedUpTo = session.messages.filter(m =>
        m.role === 'user' || (m.role === 'assistant' && m.content && !m.isSystem)
      ).length
      saveState()
      appendSystemMessage(`✅ 对话已压缩 (${historyMessages.length} 条 → 摘要)，历史消息仍可见，后续对话将使用摘要+最近消息`)
    }
  } catch (e) {
    appendSystemMessage(`❌ 压缩失败: ${e.message}`)
  } finally {
    compressing.value = false
  }
}

function showToolsInfo() {
  const toolList = tools.value.map(t => `• **${t.function.name}** — ${t.function.description}`).join('\n')
  appendSystemMessage(`当前可用工具 (${tools.value.length})：\n\n${toolList}`)
}

function showAgentsInfo() {
  if (subAgents.value.length === 0) {
    appendSystemMessage('⚠️ 未配置任何子 Agent。请在 application.yml 中配置 vllm.multi-agent.agents')
    return
  }
  const lines = subAgents.value.map(a => {
    const tools = a.allowedTools?.length ? a.allowedTools.join(', ') : '无'
    return `• **${a.name}** — ${a.description}\n  工具: ${tools}`
  }).join('\n\n')
  appendSystemMessage(`已配置子 Agent (${subAgents.value.length})，启用状态: ${agentsEnabled.value ? '✅' : '❌'}：\n\n${lines}`)
}

function switchMode() {
  if (agentMode.value === 'single') {
    switchToOrchestrator()
    appendSystemMessage('🔀 已切换到 **多 Agent 编排模式**（Orchestrator-Worker）')
  } else {
    agentMode.value = 'single'
    appendSystemMessage('🔀 已切换到 **单 Agent 模式**')
  }
}

function showHelp() {
  appendSystemMessage([
    '🤖 **Agent 模式帮助**',
    '',
    `**当前模式：** ${agentMode.value === 'orchestrator' ? '👥 多 Agent 编排' : '🤖 单 Agent'}`,
    '',
    '**交互方式：**',
    '• 直接输入问题，Agent 自主决定是否调用工具',
    '• 输入 `@` 浏览并选择本地文件路径',
    '• 输入 `/` 打开命令面板',
    '',
    '**可用命令：**',
    '• `/clear` — 清空当前会话',
    '• `/compress` — 压缩对话上下文',
    '• `/tools` — 查看可用工具',
    '• `/agents` — 查看子 Agent 列表',
    '• `/mode` — 切换单/多 Agent 模式',
    '• `/new` — 新建会话',
    '• `/provider` — 切换 AI 提供商',
    '• `/help` — 显示本帮助',
    '',
    '**Agent 模式区别：**',
    '• **单 Agent**：一个 LLM 直接调用所有工具，适合简单问题',
    '• **多 Agent**：编排者分配子问题给专业子 Agent，各自独立分析后综合回答',
  ].join('\n'))
}

function switchProvider() {
  const providers = ['qwen', 'deepseek', 'openai', 'opencode']
  const current = chatStore.provider || 'qwen'
  const idx = providers.indexOf(current)
  const next = providers[(idx + 1) % providers.length]
  chatStore.provider = next
  appendSystemMessage(`🔌 提供商已切换为: **${next}**`)
}

function appendSystemMessage(text) {
  const session = currentSession.value
  if (!session) return
  session.messages.push({ role: 'assistant', content: text, toolSteps: [], isSystem: true })
  scrollToBottom()
}

// ---- 键盘导航 ----
function pickerUp() {
  if (filePicker.show && filePicker.files.length > 0) {
    filePicker.selectedIdx = (filePicker.selectedIdx - 1 + filePicker.files.length) % filePicker.files.length
  } else if (cmdPicker.show && cmdPicker.filtered.length > 0) {
    cmdPicker.selectedIdx = (cmdPicker.selectedIdx - 1 + cmdPicker.filtered.length) % cmdPicker.filtered.length
  }
}

function pickerDown() {
  if (filePicker.show && filePicker.files.length > 0) {
    filePicker.selectedIdx = (filePicker.selectedIdx + 1) % filePicker.files.length
  } else if (cmdPicker.show && cmdPicker.filtered.length > 0) {
    cmdPicker.selectedIdx = (cmdPicker.selectedIdx + 1) % cmdPicker.filtered.length
  }
}

function closePickers() {
  filePicker.show = false
  cmdPicker.show = false
}

// ---- 文件图标 ----
function fileIcon(ext) {
  const icons = {
    java: '☕', js: '📜', ts: '📘', vue: '💚', py: '🐍',
    json: '📋', xml: '📎', yml: '⚙️', yaml: '⚙️',
    md: '📝', txt: '📄', sh: '🔩', sql: '🗄️',
    html: '🌐', css: '🎨', png: '🖼️', jpg: '🖼️', jpeg: '🖼️',
    gif: '🖼️', pdf: '📕', zip: '📦', gz: '📦', tar: '📦',
  }
  return icons[ext] || '📄'
}

function formatSize(bytes) {
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / 1024 / 1024).toFixed(1) + ' MB'
}

function copyMessage(msg) {
  navigator.clipboard.writeText(msg.content || '').then(() => {
    msg._copied = true
    setTimeout(() => { msg._copied = false }, 1500)
  })
}

function removeMessage(msgIdx) {
  if (loading.value) return
  if (!confirm('删除这条消息？')) return
  const session = currentSession.value
  if (!session) return
  session.messages.splice(msgIdx, 1)
  saveState()
}

async function regenerateMessage(msgIdx) {
  const session = currentSession.value
  if (!session) return
  // 找到上一条 user 消息
  let userText = ''
  for (let i = msgIdx - 1; i >= 0; i--) {
    if (session.messages[i].role === 'user') {
      userText = session.messages[i].content
      // 删除这条 user 消息（sendMessage 会重新加）
      session.messages.splice(i, 1)
      break
    }
  }
  if (!userText) return
  // 删除当前 AI 回答
  session.messages.splice(msgIdx > 0 ? msgIdx - 1 : msgIdx, 1)
  // 重新发送
  if (userText) sendMessage(userText)
}

async function sendMessage(text) {
  const session = currentSession.value
  session.messages.push({ role: 'user', content: text, time: nowTime() })
  if (session.title === 'Agent 新对话') {
    session.title = text.slice(0, 20) + (text.length > 20 ? '...' : '')
  }

  const aiIdx = session.messages.length
  session.messages.push(reactive({ role: 'assistant', content: '', toolSteps: [], time: '' }))

  loading.value = true
  clearLogs()
  const mode = agentMode.value
  const startTime = Date.now()
  addLog(`📤 请求已发送 (${mode === 'orchestrator' ? '多 Agent 编排' : '单 Agent'} · ${chatStore.provider || 'qwen'})`)

  // 定时日志：让用户知道还在处理
  const hints = mode === 'orchestrator'
    ? [
        '🤔 编排者正在分析问题，决定调用哪些子 Agent...',
        '⏳ 子 Agent 正在独立执行（每个子 Agent 有自己的 ReAct 循环）...',
        '⏳ 子 Agent 调用工具中（行情查询、知识库检索等）...',
        '⏳ 等待子 Agent 返回分析结果...',
        '⏳ 编排者正在综合所有子 Agent 的结论...',
      ]
    : [
        '🤔 Agent 正在分析问题...',
        '⏳ Agent 判断是否需要调用工具...',
        '⏳ 正在执行工具调用...',
      ]
  let hintIdx = 0
  const hintTimer = setInterval(() => {
    const elapsed = Math.round((Date.now() - startTime) / 1000)
    if (hintIdx < hints.length && elapsed > hintIdx * 8) {
      addLog(`${hints[hintIdx]} (${elapsed}s)`)
      hintIdx++
    } else if (elapsed > hints.length * 8 && elapsed % 15 === 0) {
      addLog(`⏳ 仍在处理中... (${elapsed}s)`)
    }
  }, 1000)

  scrollToBottom()

  try {
    // 构建多轮对话上下文：只传 user 和 assistant 的文本消息，排除 tool 内部消息
    // 按 token 预算保留（前端用字符数近似：~2 字符/token 混合估算）
    const MAX_CONTEXT_CHARS = 6000  // ≈ 2000-3000 token
    const allMessages = session.messages
      .filter(msg => {
        if (msg.role === 'user') return true
        if (msg.role === 'assistant' && msg.content && !msg.isSystem) return true
        return false
      })

    // 如果有压缩摘要，用 [摘要 + 压缩点之后的消息]；否则从最新往前按预算保留
    let historyMessages
    if (session.compressedSummary) {
      const afterCompress = allMessages.slice(session.compressedUpTo || 0)
      historyMessages = [
        { role: 'user', content: '（之前对话的摘要）' + session.compressedSummary },
        ...afterCompress.map(msg => ({ role: msg.role, content: msg.content })),
      ]
      // 如果仍然超预算，从前面截
      let totalChars = historyMessages.reduce((s, m) => s + (m.content?.length || 0), 0)
      while (historyMessages.length > 2 && totalChars > MAX_CONTEXT_CHARS) {
        const removed = historyMessages.shift()
        totalChars -= (removed.content?.length || 0)
      }
    } else {
      historyMessages = []
      let totalChars = 0
      for (let i = allMessages.length - 1; i >= 0; i--) {
        const msg = allMessages[i]
        const chars = (msg.content?.length || 0) + 10
        if (totalChars + chars > MAX_CONTEXT_CHARS && historyMessages.length >= 2) break
        totalChars += chars
        historyMessages.unshift({ role: msg.role, content: msg.content })
      }
    }

    // 流式模式走 EventSource（仅单 Agent），非流式走 fetch
    if (streamMode.value && agentMode.value === 'single') {
      await sendStream(historyMessages, session, aiIdx, startTime, hintTimer)
      return
    }

    const endpoint = agentMode.value === 'orchestrator' ? '/chat/orchestrator' : '/chat/agent'
    // 多 Agent 模式涉及多个子 Agent 串行调用，超时设为 5 分钟
    const controller = new AbortController()
    const timeoutId = setTimeout(() => controller.abort(),
      agentMode.value === 'orchestrator' ? 300000 : 120000)
    const resp = await fetch(`${API_BASE}${endpoint}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        provider: chatStore.provider || 'qwen',
        model: chatStore.model || undefined,
        messages: historyMessages,
        systemPrompt: agentMode.value === 'orchestrator' ? undefined : [
          '你是一个智能助手，可以使用工具获取实时信息和操作文件。',
          '重要规则：',
          '1. 当用户要求写入文件、导出报告、保存内容时，你必须调用 writeFile 或 generatePdf 工具，绝对不能假装已写入',
          '2. 当用户要求查询行情、新闻、知识库时，你必须调用对应工具获取实时数据',
          '3. 如果没有实际调用工具，绝对不能声称已经完成了该操作',
          '4. 工具调用的 path 参数必须是绝对路径（如 /Users/xxx/report.md），禁止使用 ~',
        ].join('\n'),
      }),
      signal: controller.signal,
    })
    clearTimeout(timeoutId)
    clearInterval(hintTimer)

    const elapsed = Math.round((Date.now() - startTime) / 1000)
    const data = await resp.json()

    if (data.error) {
      addLog(`❌ 请求失败 (${elapsed}s)`)
      session.messages[aiIdx].content = `❌ ${data.error.message || JSON.stringify(data.error)}`
      session.messages[aiIdx].time = nowTime()
    } else {
      // 打印每一步工具调用日志
      if (data.toolSteps?.length) {
        for (const step of data.toolSteps) {
          const name = step.agent || step.tool || '?'
          const detail = step.agent
            ? step.question?.substring(0, 60) || ''
            : formatArgs(step.arguments)
          const result = step.result?.substring(0, 80) || ''
          addLog(`✅ ${name}${detail ? '(' + detail + ')' : ''} → ${result} (${elapsed}s)`)
        }
      }
      addLog(`✅ 完成，耗时 ${elapsed}s`)
      session.messages[aiIdx].content = data.content || '(无回答)'
      session.messages[aiIdx].time = nowTime()
      session.messages[aiIdx].elapsed = elapsed
      session.messages[aiIdx].promptTokens = data.promptTokens || 0
      session.messages[aiIdx].completionTokens = data.completionTokens || 0
      if (data.toolSteps) {
        session.messages[aiIdx].toolSteps = data.toolSteps
      }

      // HITL: 检查是否需要人类确认
      console.log('[HITL Debug] data.finishReason:', data.finishReason)
      console.log('[HITL Debug] data.humanQuestion:', data.humanQuestion)
      if (data.finishReason === 'needs_human_input' && data.humanQuestion) {
        pendingHumanQuestion.value = data.humanQuestion
        humanSessionId.value = data.humanQuestion.sessionId
        // 保存原始请求用于恢复
        pendingHumanQuestion.value._originalRequest = {
          provider: chatStore.provider,
          model: chatStore.model,
          messages: JSON.parse(JSON.stringify(session.messages)),
        }
      }
    }
  } catch (err) {
    clearInterval(hintTimer)
    console.error('[Agent] Error:', err)
    const elapsed = Math.round((Date.now() - startTime) / 1000)
    if (err.name === 'AbortError') {
      addLog(`⏳ 请求超时 (${elapsed}s)，后端可能仍在执行`)
      session.messages[aiIdx].content = '⏳ 请求超时（多 Agent 模式可能需要较长时间处理）。后端可能仍在执行，请稍后检查文件是否已生成。'
      session.messages[aiIdx].time = nowTime()
    } else {
      addLog(`❌ 请求失败: ${err.message} (${elapsed}s)`)
      session.messages[aiIdx].content = `❌ 请求失败: ${err.message}`
      session.messages[aiIdx].time = nowTime()
    }
  } finally {
    loading.value = false
    scrollToBottom()
    saveState()
    // 刷新 Token 用量
    if (usagePanelOpen.value) fetchUsage()
  }
}

// 提交人类回答
async function submitHumanAnswer() {
  if (!pendingHumanQuestion.value || !humanSessionId.value) return
  
  const answer = humanAnswer.value.trim()
  if (!answer) {
    alert('请输入您的回答')
    return
  }

  const session = currentSession.value
  if (!session) return

  // 添加用户回答到消息列表
  session.messages.push({
    role: 'user',
    content: `💬 回答: ${answer}`,
    time: nowTime(),
  })

  // 清空输入
  humanAnswer.value = ''
  const question = pendingHumanQuestion.value
  const sessionId = humanSessionId.value
  pendingHumanQuestion.value = null

  // 显示加载状态
  loading.value = true

  const aiIdx = session.messages.length
  session.messages.push(reactive({ role: 'assistant', content: '', toolSteps: [], time: '' }))

  try {
    // 调用恢复接口
    const resp = await fetch(`${API_BASE}/chat/resume`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        sessionId: sessionId,
        answer: answer,
        originalRequest: question._originalRequest,
      }),
    })

    const data = await resp.json()
    
    if (data.error) {
      session.messages[aiIdx].content = `❌ 恢复失败: ${data.error}`
      session.messages[aiIdx].time = nowTime()
      return
    }

    // 添加 Agent 继续的回复
    session.messages[aiIdx].content = data.content || '(Agent 继续处理...)'
    session.messages[aiIdx].time = nowTime()
    if (data.toolSteps) {
      session.messages[aiIdx].toolSteps = data.toolSteps
    }

    // 检查是否又有新的 HITL 问题
    if (data.finishReason === 'needs_human_input' && data.humanQuestion) {
      pendingHumanQuestion.value = data.humanQuestion
      humanSessionId.value = data.humanQuestion.sessionId
      pendingHumanQuestion.value._originalRequest = question._originalRequest
    }

  } catch (e) {
    session.messages[aiIdx].content = `❌ 恢复请求失败: ${e.message}`
    session.messages[aiIdx].time = nowTime()
  } finally {
    loading.value = false
    scrollToBottom()
    saveState()
  }
}

// 选择选项
function selectOption(option) {
  humanAnswer.value = option
  submitHumanAnswer()
}

async function sendStream(historyMessages, session, aiIdx, startTime, hintTimer) {
  clearInterval(hintTimer)

  const body = JSON.stringify({
    provider: chatStore.provider || 'qwen',
    model: chatStore.model || undefined,
    messages: historyMessages,
    systemPrompt: [
      '你是一个智能助手，可以使用工具获取实时信息和操作文件。',
      '重要规则：',
      '1. 当用户要求读取或查看文件内容时，你必须调用 readFile 工具，路径必须是绝对路径',
      '2. 当用户要求写入文件、导出报告、保存内容时，你必须调用 writeFile 或 generatePdf 工具，绝对不能假装已写入',
      '3. 当用户要求查询行情、新闻、知识库时，你必须调用对应工具获取实时数据',
      '4. 如果没有实际调用工具，绝对不能声称已经完成了该操作',
      '5. 工具调用的 path 参数必须是绝对路径（如 /Users/xxx/report.md），禁止使用 ~',
    ].join('\n'),
  })

  const controller = new AbortController()
  const timeoutId = setTimeout(() => controller.abort(), 120000)

  try {
    const resp = await fetch(`${API_BASE}/chat/agent/stream`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'text/event-stream' },
      body,
      signal: controller.signal,
    })
    clearTimeout(timeoutId)

    const reader = resp.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    let currentEvent = 'message'  // 跨 chunk 保持，不能放在 while 内
    const toolSteps = []
    const toolArgs = {}   // tool -> 本次调用的参数（tool_call 事件带）
    const toolStart = {}  // tool -> 开始时间戳，用于算耗时
    let fullContent = ''

    while (true) {
      const { done, value } = await reader.read()
      if (done) break

      buffer += decoder.decode(value, { stream: true })
      const lines = buffer.split('\n')
      buffer = lines.pop()

      for (const line of lines) {
        if (line.startsWith('event:')) {
          currentEvent = line.substring(6).trim()
        } else if (line.startsWith('data:')) {
          const dataStr = line.substring(5).trim()
          if (!dataStr) continue

          try {
            const data = JSON.parse(dataStr)

            if (currentEvent === 'thinking') {
              addLog(`🤔 ${data.message || '正在分析...'} (${Math.round((Date.now()-startTime)/1000)}s)`)
            } else if (currentEvent === 'tool_call') {
              addLog(`🔧 ${data.tool}(${formatArgs(data.arguments)})`)
              toolArgs[data.tool] = data.arguments || {}
              toolStart[data.tool] = Date.now()
            } else if (currentEvent === 'tool_result') {
              addLog(`✅ ${data.tool} → ${String(data.result).substring(0,80)}`)
              toolSteps.push({
                iteration: data.iteration,
                tool: data.tool,
                arguments: toolArgs[data.tool] || {},
                result: data.result,
                ms: toolStart[data.tool] ? Date.now() - toolStart[data.tool] : 0,
              })
              session.messages[aiIdx].toolSteps = [...toolSteps]
            } else if (currentEvent === 'content') {
              fullContent += data.content || ''
              session.messages[aiIdx].content = fullContent
            } else if (currentEvent === 'done') {
              clearInterval(hintTimer)
              const elapsed = Math.round((Date.now() - startTime) / 1000)
              if (data.content) {
                session.messages[aiIdx].content = data.content
              }
              if (data.toolSteps?.length && !toolSteps.length) {
                session.messages[aiIdx].toolSteps = data.toolSteps
              }
              session.messages[aiIdx].time = nowTime()
              session.messages[aiIdx].elapsed = elapsed
              session.messages[aiIdx].promptTokens = data.promptTokens || 0
              session.messages[aiIdx].completionTokens = data.completionTokens || 0
              addLog(`✅ 完成，耗时 ${elapsed}s`)

              // HITL: 流式模式也需要检查是否需要人类确认
              console.log('[HITL Stream Debug] data.finishReason:', data.finishReason)
              console.log('[HITL Stream Debug] data.humanQuestion:', data.humanQuestion)
              if (data.finishReason === 'needs_human_input' && data.humanQuestion) {
                pendingHumanQuestion.value = data.humanQuestion
                humanSessionId.value = data.humanQuestion.sessionId
                pendingHumanQuestion.value._originalRequest = {
                  provider: chatStore.provider,
                  model: chatStore.model,
                  messages: JSON.parse(JSON.stringify(session.messages)),
                }
              }
            }
          } catch (e) {
            // data 不是 JSON，忽略
          }
          currentEvent = 'message'
        }
      }
      scrollToBottom()
    }
  } catch (err) {
    clearInterval(hintTimer)
    const elapsed = Math.round((Date.now() - startTime) / 1000)
    if (err.name === 'AbortError') {
      addLog(`⏳ 请求超时 (${elapsed}s)`)
      session.messages[aiIdx].content = '⏳ 请求超时，后端可能仍在执行。'
    } else {
      addLog(`❌ 流式请求失败: ${err.message} (${elapsed}s)`)
      session.messages[aiIdx].content = `❌ 请求失败: ${err.message}`
    }
    session.messages[aiIdx].time = nowTime()
  } finally {
    loading.value = false
    scrollToBottom()
    saveState()
    // 刷新 Token 用量
    if (usagePanelOpen.value) fetchUsage()
  }
}

function sessionTokenTotal(session) {
  let total = 0
  for (const msg of session.messages) {
    if (msg.role === 'assistant') {
      total += (msg.promptTokens || 0) + (msg.completionTokens || 0)
    }
  }
  return total
}

// 判断是否在压缩分界线位置（被压缩的最后一条消息之后）
function session_compressedDividerAt(session, msgIndex) {
  if (!session || !session.compressedSummary) return false
  // 统计到当前位置为止的有效消息数（user/assistant）
  let validCount = 0
  for (let j = 0; j <= msgIndex; j++) {
    const m = session.messages[j]
    if (!m) return false
    if (m.role === 'user' || (m.role === 'assistant' && m.content && !m.isSystem)) {
      validCount++
    }
  }
  return validCount === (session.compressedUpTo || 0)
}

function toolIcon(name) {
  const icons = {
    getMarketPrice: '💰',
    getMarketNews: '📰',
    searchKnowledge: '📚',
    executeShell: '⚙️',
  }
  return icons[name] || '🔧'
}

function agentIcon(name) {
  const icons = {
    marketAnalyst: '📈',
    riskAnalyst: '🛡️',
    strategyAdvisor: '🎯',
  }
  return icons[name] || '🧑‍💼'
}

function switchToOrchestrator() {
  agentMode.value = 'orchestrator'
  if (!agentsEnabled.value && !agentsLoading.value) {
    appendSystemMessage('⚠️ 多 Agent 编排未启用（后端 multi-agent.enabled=false），将回退到单 Agent 模式')
  }
}

function formatArgs(args) {
  if (!args) return ''
  return Object.entries(args).map(([k, v]) => `${k}: ${v}`).join(', ')
}

function scrollToBottom() {
  nextTick(() => {
    const el = messagesContainer.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

watch(() => currentMessages.value.length, () => scrollToBottom())
</script>

<style scoped>
/* Markdown 渲染内容溢出控制 */
.prose-agent {
  word-break: break-word;
  overflow-wrap: anywhere;
}
.prose-agent :deep(pre),
.prose-agent :deep(code) {
  white-space: pre-wrap;
  word-break: break-all;
  overflow-wrap: anywhere;
}
.prose-agent :deep(p) {
  margin-bottom: 0.5rem;
}
.prose-agent :deep(ul),
.prose-agent :deep(ol) {
  padding-left: 1.25rem;
  margin-bottom: 0.5rem;
}
.prose-agent :deep(table) {
  display: block;
  overflow-x: auto;
  max-width: 100%;
}
/* 代码块增强：header + 复制按钮 */
.prose-agent :deep(.code-block) {
  position: relative;
  padding-top: 0;
}
.prose-agent :deep(.code-header) {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0.25rem 0.75rem;
  background: rgba(0,0,0,0.3);
  border-radius: 4px 4px 0 0;
  font-size: 0.7rem;
  margin-bottom: 0;
}
.prose-agent :deep(.code-lang-label) {
  color: #6b7280;
  font-family: monospace;
  font-weight: 600;
  letter-spacing: 0.5px;
}
.prose-agent :deep(.code-copy-btn) {
  background: none;
  border: none;
  cursor: pointer;
  font-size: 0.85rem;
  opacity: 0.6;
  transition: opacity 0.2s;
}
.prose-agent :deep(.code-copy-btn:hover) {
  opacity: 1;
}
.prose-agent :deep(.code-block code) {
  padding-top: 0.5rem;
  border-radius: 0 0 4px 4px;
}
</style>
