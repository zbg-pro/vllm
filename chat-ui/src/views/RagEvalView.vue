<template>
  <div class="flex h-full relative">
    <!-- 外太空 Halo 背景（仅评估页） -->
    <div class="halo-bg" aria-hidden="true">
      <div class="halo-nebula"></div>
      <div class="halo-stars"></div>
      <div class="halo-stars-2"></div>
      <div class="halo-stars-3"></div>
      <div class="halo-ring"></div>
      <div class="halo-shooting-star star-1"></div>
      <div class="halo-shooting-star star-2"></div>
      <div class="halo-shooting-star star-3"></div>
      <div class="halo-shooting-star star-4"></div>
      <div class="halo-shooting-star star-5"></div>
      <div class="halo-shooting-star star-6"></div>
      <div class="halo-horizon"></div>
    </div>
    <!-- 战舰悬浮层：写实战舰图，边缘渐隐融入星空，点击穿透 -->
    <div class="halo-ship-layer" aria-hidden="true">
      <img src="/halo-ship.png" alt="" class="halo-battleship" />
    </div>
    <!-- 侧边栏 -->
    <aside class="w-64 bg-gray-900/75 backdrop-blur-md flex flex-col border-r border-gray-800/70 shrink-0 relative z-10">
      <div class="p-4 border-b border-gray-800">
        <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
          <span>📊</span> RAG 评估
        </h1>
      </div>

      <!-- 知识库选择 -->
      <div class="p-3 border-b border-gray-800">
        <p class="text-xs text-gray-500 px-1 mb-2">选择知识库</p>
        <select
          v-model="selectedKb"
          @change="onKbChange"
          class="w-full bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none"
        >
          <option value="">— 请选择 —</option>
          <option v-for="kb in knowledgeStore.knowledgeBases" :key="kb" :value="kb">
            {{ kb }}
          </option>
        </select>
        <div v-if="knowledgeStore.stats" class="mt-2 text-xs text-gray-500">
          <template v-if="currentKbChunks !== null">「{{ selectedKb }}」分块: {{ currentKbChunks }} 条</template>
          <template v-else>全部知识库分块: {{ knowledgeStore.stats.totalChunks }} 条</template>
        </div>
      </div>

      <!-- 错误提示 -->
      <div v-if="store.error" class="m-3 p-3 bg-red-900/30 border border-red-800 rounded-lg text-xs text-red-300">
        {{ store.error }}
        <button @click="store.clearError()" class="float-right text-red-400">✕</button>
      </div>

      <!-- 步骤说明 -->
      <div class="flex-1 min-h-0 overflow-y-auto p-4">
        <div class="text-xs text-gray-600 space-y-3">
          <p class="text-gray-500 font-medium">评估流程</p>
          <p>① 选择知识库</p>
          <p>② AI 自动生成测试题</p>
          <p>③ 预览 / 编辑测试题</p>
          <p>④ 跑评估，看指标</p>
          <p>⑤ 调参数，对比效果</p>
        </div>
      </div>
    </aside>

    <!-- 主区域 -->
    <main class="flex-1 min-h-0 overflow-y-auto relative z-10">
      <div v-if="!selectedKb" class="h-full flex items-center justify-center text-gray-600 text-sm">
        ← 请在左侧选择一个知识库
      </div>

      <div v-else class="p-6 max-w-5xl mx-auto space-y-6">

        <!-- ===== Step 1: 生成测试集 ===== -->
        <section class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-emerald-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">1</span>
            生成测试集
          </h2>

          <div class="flex items-end gap-4 mb-4">
            <div>
              <label class="text-xs text-gray-500 block mb-1">每 chunk 生成问题数</label>
              <select v-model="questionsPerChunk" class="bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none">
                <option :value="2">2</option>
                <option :value="3">3</option>
                <option :value="5">5</option>
              </select>
            </div>
            <div>
              <label class="text-xs text-gray-500 block mb-1">厂商</label>
              <select v-model="genProvider" class="bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none">
                <option value="ollama">ollama-local</option>
                <option value="qwen">通义千问</option>
                <option value="deepseek">DeepSeek</option>
                <option value="openai">OpenAI</option>
              </select>
            </div>
            <div>
              <label class="text-xs text-gray-500 block mb-1">LLM 模型</label>
              <select v-model="modelName" class="bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none w-40">
                <option v-if="genModelsLoading" value="" disabled>加载中...</option>
                <option v-for="m in genAvailableModels" :key="m.id" :value="m.id">{{ modelLabel(m) }}{{ billingTag(m) }}</option>
              </select>
            </div>
            <button
              @click="handleGenerate"
              :disabled="store.generating"
              class="bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500 text-white text-sm px-4 py-2 rounded-lg transition flex items-center gap-2"
            >
              <svg v-if="store.generating" class="animate-spin w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" />
              </svg>
              {{ store.generating ? '生成中...' : '🚀 生成测试集' }}
            </button>
            <button
              v-if="store.testSet.length > 0"
              @click="handleClear"
              :disabled="store.loading"
              class="bg-gray-800 hover:bg-red-900/50 text-gray-400 hover:text-red-400 text-sm px-4 py-2 rounded-lg border border-gray-700 transition"
            >
              🗑️ 清空
            </button>
          </div>

          <div v-if="store.generating && store.genProgress" class="mt-3 p-3 bg-gray-900/60 border border-gray-800 rounded-lg">
            <div class="flex items-center justify-between text-xs mb-2">
              <span class="text-emerald-400 font-medium">
                {{ phaseLabel(store.genProgress.phase) }}：第 {{ store.genProgress.completedChunks }}/{{ store.genProgress.totalChunks }} 块
              </span>
              <span class="text-gray-500">
                已出 {{ store.genProgress.questionCount }} 题 · 失败 {{ store.genProgress.failedChunks }} 块
              </span>
            </div>
            <div class="h-2 bg-gray-800 rounded-full overflow-hidden mb-2">
              <div
                class="h-full bg-emerald-600 rounded-full transition-all duration-500"
                :style="{ width: progressPercent(store.genProgress) + '%' }"
              ></div>
            </div>
            <div class="flex items-center justify-between text-[11px] text-gray-500">
              <span>已用时 {{ formatMs(store.genProgress.elapsedMs) }}<template v-if="store.genProgress.avgMsPerChunk"> · 平均每块 {{ formatMs(store.genProgress.avgMsPerChunk) }} · 每题 {{ formatMs(store.genProgress.avgMsPerQuestion) }}</template></span>
              <span v-if="etaText(store.genProgress)">预计剩余 {{ etaText(store.genProgress) }}</span>
            </div>
            <p class="text-[10px] text-gray-600 leading-relaxed mt-2">
              原理：AI 逐块阅读原文，为每块出「答案就在这段原文里」的题；该块即标准答案。全部完成后合并去重、按知识库保存，用于评估检索命中率。
            </p>
          </div>
          <div v-else-if="store.generating" class="text-xs text-emerald-400 animate-pulse">
            AI 正在为每个 chunk 生成问题，请耐心等待...
          </div>
          <div v-else-if="store.testSet.length > 0" class="text-xs text-gray-500">
            已生成 <span class="text-emerald-400 font-medium">{{ store.testSet.length }}</span> 个问题
            <span v-if="currentKbChunks !== null && currentKbChunks > 100" class="text-gray-600 ml-1">
              （从 {{ currentKbChunks }} 个 chunk 中随机采样 100 个生成）
            </span>
          </div>

          <!-- 采样提示 -->
          <div v-if="currentKbChunks !== null && currentKbChunks > 100 && store.testSet.length === 0 && !store.generating"
               class="text-xs text-yellow-500/70 mt-2">
            ⚡ 知识库有 {{ currentKbChunks }} 个 chunk，将随机采样 100 个生成测试题（约 1-2 分钟）
          </div>
        </section>

        <!-- ===== Step 2: 测试集预览 ===== -->
        <section v-if="store.testSet.length > 0" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-emerald-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">2</span>
            测试集预览
            <span class="text-xs text-gray-500 font-normal">（可删除质量差的问题）</span>
          </h2>

          <div class="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-gray-500 mb-3">
            <span>库：<span class="text-gray-300">{{ store.testSetMeta.knowledgeBase || selectedKb }}</span></span>
            <span v-if="store.testSetMeta.collectionName">集合：<span class="font-mono text-gray-400">{{ store.testSetMeta.collectionName }}</span></span>
            <span v-if="store.testSetMeta.generatedAt">生成于 {{ formatTs(store.testSetMeta.generatedAt) }}</span>
            <span>共 {{ store.testSet.length }} 题</span>
          </div>

          <div class="max-h-64 overflow-y-auto space-y-2">
            <div
              v-for="(q, idx) in store.testSet"
              :key="q.id"
              class="group flex items-start gap-3 p-3 bg-gray-800/50 rounded-lg hover:bg-gray-800 transition"
            >
              <span class="text-xs text-gray-600 mt-0.5 shrink-0">#{{ idx + 1 }}</span>
              <div class="flex-1 min-w-0">
                <p class="text-sm text-gray-200">{{ q.question }}</p>
                <p class="text-xs text-gray-600 mt-1">
                  ← {{ q.expectedTitle || '(无标题)' }}
                </p>
              </div>
              <button
                @click="handleDeleteQuestion(q.id)"
                class="opacity-0 group-hover:opacity-100 text-gray-500 hover:text-red-400 transition shrink-0"
                title="删除此问题"
              >
                <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                  <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" />
                </svg>
              </button>
            </div>
          </div>
        </section>

        <!-- ===== Step 3: 跑评估 ===== -->
        <section v-if="store.testSet.length > 0" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-emerald-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">3</span>
            运行评估
          </h2>

          <div class="flex items-end gap-4 mb-4 flex-wrap">
            <div>
              <label class="text-xs text-gray-500 block mb-1" title="Hybrid = 关键词和语义两路一起找；Dense only = 只按语义找">检索模式</label>
              <div class="flex rounded-lg overflow-hidden border border-gray-700">
                <button
                  @click="useBM25 = true"
                  :class="['px-3 py-2 text-xs transition', useBM25 ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
                  title="关键词和语义两路一起找，通常更准"
                >Hybrid (Dense+BM25)</button>
                <button
                  @click="useBM25 = false"
                  :class="['px-3 py-2 text-xs transition', !useBM25 ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
                  title="只按语义找，型号编号容易漏"
                >Dense only</button>
              </div>
            </div>
            <div>
              <label class="text-xs text-gray-500 block mb-1" title="最终交给大模型几条资料，默认 5">topK</label>
              <input type="number" v-model.number="topK" min="1" max="20"
                class="bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none w-20" />
            </div>
            <div>
              <label class="text-xs text-gray-500 block mb-1" title="相似度门槛，低于这个分数的资料直接丢掉，范围 0 到 1">minSim</label>
              <input type="number" v-model.number="minSim" min="0" max="1" step="0.05"
                class="bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none w-20" />
            </div>
            <div>
              <label class="text-xs text-gray-500 block mb-1" title="对候选资料再精读一遍重新排序，更准但更慢">Rerank</label>
              <div class="flex rounded-lg overflow-hidden border border-gray-700">
                <button
                  @click="useRerank = true"
                  :class="['px-3 py-2 text-xs transition', useRerank ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
                >ON</button>
                <button
                  @click="useRerank = false"
                  :class="['px-3 py-2 text-xs transition', !useRerank ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
                >OFF</button>
              </div>
            </div>
            <div>
              <label class="text-xs text-gray-500 block mb-1" title="用 GraphRAG 实体卡关联词扩充检索问题，与聊天页开关行为一致">GraphRAG</label>
              <div class="flex rounded-lg overflow-hidden border border-gray-700">
                <button
                  @click="useGraphRag = true"
                  :class="['px-3 py-2 text-xs transition', useGraphRag ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
                >ON</button>
                <button
                  @click="useGraphRag = false"
                  :class="['px-3 py-2 text-xs transition', !useGraphRag ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
                >OFF</button>
              </div>
            </div>
            <button
              @click="handleRunEval"
              :disabled="store.evaluating"
              class="bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500 text-white text-sm px-4 py-2 rounded-lg transition flex items-center gap-2"
            >
              <svg v-if="store.evaluating" class="animate-spin w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" />
              </svg>
              {{ store.evaluating ? '评估中...' : '▶ 开始评估' }}
            </button>
          </div>

          <!-- 参数说明：给非技术同学看 -->
          <details class="mb-3 text-xs text-gray-400 bg-gray-800/40 border border-gray-800 rounded-lg px-3 py-2">
            <summary class="cursor-pointer text-gray-400 hover:text-gray-200 select-none">
              这些参数是什么意思？点开看说明
            </summary>
            <dl class="mt-3 space-y-2">
              <div>
                <dt class="text-gray-200">Hybrid (Dense+BM25)</dt>
                <dd class="text-gray-500 mt-0.5">两路一起找资料。Dense 按「意思像不像」找，BM25 按「字面有没有」找。混合通常更准。</dd>
              </div>
              <div>
                <dt class="text-gray-200">Dense only</dt>
                <dd class="text-gray-500 mt-0.5">只按意思找。问法和原文用词差很远也能找到，但型号、编号这类字面信息容易漏。</dd>
              </div>
              <div>
                <dt class="text-gray-200">topK</dt>
                <dd class="text-gray-500 mt-0.5">最后交给大模型几条资料，默认 5。调大资料更全，噪音也更多。</dd>
              </div>
              <div>
                <dt class="text-gray-200">minSim</dt>
                <dd class="text-gray-500 mt-0.5">相似度门槛，范围 0 到 1。低于这个分数的资料直接丢掉，默认 0.3。调高更严格。</dd>
              </div>
              <div>
                <dt class="text-gray-200">Rerank</dt>
                <dd class="text-gray-500 mt-0.5">精排开关。先粗选一批候选（默认 10 条），再逐条精读重排，最后留 topK 条。更准，但会更慢。</dd>
              </div>
            </dl>
            <p class="mt-3 text-gray-600">不懂就保持默认，默认值就是推荐值。</p>
          </details>

          <div v-if="store.evaluating && store.evalProgress" class="mt-3 p-3 bg-gray-900/60 border border-gray-800 rounded-lg">
            <div class="flex items-center justify-between text-xs mb-2">
              <span class="text-emerald-400 font-medium">
                {{ phaseLabel(store.evalProgress.phase) }}：第 {{ store.evalProgress.completedQuestions }}/{{ store.evalProgress.totalQuestions }} 题
              </span>
              <span class="text-gray-500">
                已命中 {{ store.evalProgress.hitCount }} 题<template v-if="store.evalProgress.recallSoFar != null"> · 实时 Recall {{ store.evalProgress.recallSoFar }}%</template>
              </span>
            </div>
            <div class="h-2 bg-gray-800 rounded-full overflow-hidden mb-2">
              <div class="h-full bg-emerald-600 rounded-full transition-all duration-500"
                   :style="{ width: progressPercent(store.evalProgress) + '%' }"></div>
            </div>
            <div class="flex items-center justify-between text-[11px] text-gray-500">
              <span>已用时 {{ formatMs(store.evalProgress.elapsedMs) }}<template v-if="store.evalProgress.avgMsPerQuestion"> · 平均每题 {{ formatMs(store.evalProgress.avgMsPerQuestion) }}</template></span>
              <span v-if="etaText(store.evalProgress)">预计剩余 {{ etaText(store.evalProgress) }}</span>
            </div>
            <p class="text-[10px] text-gray-600 leading-relaxed mt-2">
              原理：用测试集每道题去检索，看标准答案所在的块有没有进 top-{{ store.evalProgress.topK ?? 5 }}。开精排时每题约 8-10 秒；全程后台运行，关掉页面也不会中断。
            </p>
          </div>
          <div v-else-if="store.evaluating" class="text-xs text-emerald-400 animate-pulse">
            正在提交评估任务...
          </div>
        </section>

        <!-- ===== 历史评估结果（各检索组合保留最新一次） ===== -->
        <section v-if="store.resultsList && store.resultsList.length > 0" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-3 flex items-center gap-2">
            <span class="bg-gray-700 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">📋</span>
            历史评估结果（每种组合保留最新一次）
          </h2>
          <div class="overflow-x-auto">
            <table class="w-full text-xs">
              <thead>
                <tr class="text-gray-500 border-b border-gray-800">
                  <th class="text-left py-2 pr-3">检索组合</th>
                  <th class="text-right py-2 px-2">Recall</th>
                  <th class="text-right py-2 px-2">MRR</th>
                  <th class="text-right py-2 px-2">命中</th>
                  <th class="text-right py-2 px-2">评估时间</th>
                  <th class="text-right py-2 pl-3"></th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in store.resultsList" :key="r.comboKey" class="border-b border-gray-800/50 hover:bg-gray-800/30">
                  <td class="py-2 pr-3 text-gray-300">
                    {{ r.useBM25 ? 'Hybrid' : 'Dense' }}{{ r.useRerank ? ' + 精排' : '' }}{{ r.graphRagEnabled ? ' + GraphRAG' : '' }}
                  </td>
                  <td class="text-right py-2 px-2 font-medium" :class="metricColor(r.recallAtK)">{{ (r.recallAtK * 100).toFixed(1) }}%</td>
                  <td class="text-right py-2 px-2 text-gray-400">{{ r.mrr.toFixed(3) }}</td>
                  <td class="text-right py-2 px-2 text-gray-400">{{ r.hitCount }}/{{ r.totalQuestions }}</td>
                  <td class="text-right py-2 px-2 text-gray-500">{{ formatTs(r.evaluatedAt) }}</td>
                  <td class="text-right py-2 pl-3">
                    <button @click="store.fetchResultByCombo(selectedKb, r.comboKey)"
                            class="text-emerald-400 hover:text-emerald-300 transition">查看</button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p class="text-[11px] text-gray-600 mt-2">同一组合重新评估成功后自动覆盖旧记录；「查看」展开该组合的指标明细与未命中题。</p>
        </section>

        <!-- ===== Step 4: 评估结果 ===== -->
        <section v-if="store.evalResult" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-emerald-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">4</span>
            评估结果
            <span class="text-xs text-gray-500 font-normal">
              (topK={{ store.evalResult.topK }}, minSim={{ store.evalResult.minSim }},
              {{ store.evalResult.useBM25 ? 'Hybrid' : 'Dense only' }}{{ store.evalResult.useRerank ? ' + Rerank' : '' }}{{ store.evalResult.graphRagEnabled ? ' + GraphRAG' : '' }})
            </span>
          </h2>

          <!-- 指标卡 -->
          <div class="grid grid-cols-3 gap-4 mb-6">
            <div class="bg-gray-800/50 rounded-xl p-4 text-center">
              <div class="text-3xl font-bold" :class="metricColor(store.evalResult.recallAtK)">
                {{ (store.evalResult.recallAtK * 100).toFixed(1) }}%
              </div>
              <div class="text-xs text-gray-500 mt-2">Recall@{{ store.evalResult.topK }}</div>
              <div class="mt-2 h-1.5 bg-gray-700 rounded-full overflow-hidden">
                <div class="h-full bg-emerald-500 rounded-full transition-all duration-500"
                  :style="{ width: (store.evalResult.recallAtK * 100) + '%' }"></div>
              </div>
              <div class="text-xs text-gray-600 mt-1">{{ store.evalResult.hitCount }}/{{ store.evalResult.totalQuestions }} 命中</div>
            </div>

            <div class="bg-gray-800/50 rounded-xl p-4 text-center">
              <div class="text-3xl font-bold" :class="metricColor(store.evalResult.mrr)">
                {{ store.evalResult.mrr.toFixed(3) }}
              </div>
              <div class="text-xs text-gray-500 mt-2">MRR</div>
              <div class="mt-2 h-1.5 bg-gray-700 rounded-full overflow-hidden">
                <div class="h-full bg-blue-500 rounded-full transition-all duration-500"
                  :style="{ width: (store.evalResult.mrr * 100) + '%' }"></div>
              </div>
              <div class="text-xs text-gray-600 mt-1">平均倒数排名</div>
            </div>

            <div class="bg-gray-800/50 rounded-xl p-4 text-center">
              <div class="text-3xl font-bold" :class="metricColor(store.evalResult.precisionAtK)">
                {{ (store.evalResult.precisionAtK * 100).toFixed(1) }}%
              </div>
              <div class="text-xs text-gray-500 mt-2">Precision@{{ store.evalResult.topK }}</div>
              <div class="mt-2 h-1.5 bg-gray-700 rounded-full overflow-hidden">
                <div class="h-full bg-purple-500 rounded-full transition-all duration-500"
                  :style="{ width: (store.evalResult.precisionAtK * 100) + '%' }"></div>
              </div>
              <div class="text-xs text-gray-600 mt-1">top-K 精确率</div>
            </div>
          </div>

          <!-- 未命中详情 -->
          <div v-if="missedDetails.length > 0">
            <h3 class="text-sm font-medium text-red-400 mb-3 flex items-center gap-2">
              ❌ 未命中 ({{ missedDetails.length }} 个)
            </h3>
            <div class="space-y-3 max-h-[600px] overflow-y-auto">
              <div
                v-for="(d, idx) in missedDetails"
                :key="idx"
                class="p-3 bg-gray-800/30 rounded-lg border border-gray-800"
              >
                <div class="flex items-start justify-between gap-2">
                  <div class="flex-1 min-w-0">
                    <p class="text-sm text-gray-200">{{ d.question }}</p>
                    <p class="text-xs text-gray-600 mt-1">
                      <span v-if="d.foundRank > 0" class="text-yellow-500">
                        排第 {{ d.foundRank }} 名（超出 top-{{ store.evalResult.topK }}）
                      </span>
                      <span v-else class="text-red-500">完全未检索到</span>
                    </p>

                    <!-- 期望的内容 -->
                    <div class="text-xs text-gray-500 mt-2 pl-2 border-l-2 border-gray-700">
                      <span class="text-gray-600">期望内容:</span>
                      {{ d.expectedSnippet || '(无)' }}
                    </div>

                    <!-- 实际检索到的内容 -->
                    <div v-if="d.retrievedSnippets && d.retrievedSnippets.length > 0" class="mt-2 space-y-1">
                      <p class="text-xs text-gray-600">实际检索到:</p>
                      <div
                        v-for="(snippet, ri) in d.retrievedSnippets"
                        :key="ri"
                        class="text-xs text-gray-500 pl-2 border-l-2 border-gray-800"
                      >
                        <span class="text-gray-700">[{{ ri + 1 }}]</span>
                        sim={{ d.retrievedScores[ri] }}
                        {{ snippet }}
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- 全部命中 -->
          <div v-else class="text-sm text-emerald-400 py-4 text-center">
            🎉 所有问题全部命中！
          </div>
        </section>

        <!-- ===== Step 5: 端到端评估（LLM-as-a-Judge）===== -->
        <section v-if="store.testSet.length > 0" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-blue-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">5</span>
            端到端评估（LLM-as-a-Judge）
            <span class="text-xs text-gray-500 font-normal">（生成答案 → LLM 裁判打分）</span>
          </h2>

          <!-- 答题模型 + 裁判模型选择 -->
          <div class="grid grid-cols-2 gap-4 mb-4">
            <!-- 答题模型 -->
            <div class="bg-gray-800/30 rounded-lg p-3 border border-gray-700/50">
              <p class="text-xs text-emerald-400 font-medium mb-2">📝 答题模型（被测对象）</p>
              <div class="flex gap-2">
                <select v-model="answerProvider"
                  class="bg-gray-800 text-gray-200 text-xs rounded-lg px-2 py-1.5 border border-gray-700 focus:border-emerald-500 focus:outline-none">
                  <option value="ollama">ollama-local</option>
                  <option value="qwen">通义千问</option>
                  <option value="deepseek">DeepSeek</option>
                  <option value="openai">OpenAI</option>
                </select>
                <select v-model="answerModel"
                  class="bg-gray-800 text-gray-200 text-xs rounded-lg px-2 py-1.5 border border-gray-700 focus:border-emerald-500 focus:outline-none flex-1">
                  <option v-if="ansModelsLoading" value="" disabled>加载中...</option>
                  <option v-for="m in ansAvailableModels" :key="m.id" :value="m.id">{{ modelLabel(m) }}{{ billingTag(m) }}</option>
                </select>
              </div>
            </div>

            <!-- 裁判模型 -->
            <div class="bg-gray-800/30 rounded-lg p-3 border border-gray-700/50">
              <p class="text-xs text-blue-400 font-medium mb-2">⚖️ 裁判模型（打分者，建议用大模型）</p>
              <div class="flex gap-2">
                <select v-model="judgeProvider"
                  class="bg-gray-800 text-gray-200 text-xs rounded-lg px-2 py-1.5 border border-gray-700 focus:border-blue-500 focus:outline-none">
                  <option value="ollama">ollama-local</option>
                  <option value="qwen">通义千问</option>
                  <option value="deepseek">DeepSeek</option>
                  <option value="openai">OpenAI</option>
                </select>
                <select v-model="judgeModel"
                  class="bg-gray-800 text-gray-200 text-xs rounded-lg px-2 py-1.5 border border-gray-700 focus:border-blue-500 focus:outline-none flex-1">
                  <option v-if="judgeModelsLoading" value="" disabled>加载中...</option>
                  <option v-for="m in judgeAvailableModels" :key="m.id" :value="m.id">{{ modelLabel(m) }}{{ billingTag(m) }}</option>
                </select>
              </div>
              <p class="text-xs text-gray-600 mt-1" v-if="judgeProvider === 'ollama'">
                ⚠️ 本地小模型当裁判区分度低，建议选 API 大模型
              </p>
            </div>
          </div>

          <div class="flex items-end gap-4 mb-4 flex-wrap">
            <div class="text-xs text-gray-500">
              采样最多 20 题，每题 2 次 LLM 调用（生成答案 + 裁判打分），约需 3-5 分钟
            </div>
            <button
              @click="handleRunE2E"
              :disabled="store.evaluatingE2E"
              class="bg-blue-600 hover:bg-blue-500 disabled:bg-gray-700 disabled:text-gray-500 text-white text-sm px-4 py-2 rounded-lg transition flex items-center gap-2"
            >
              <svg v-if="store.evaluatingE2E" class="animate-spin w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" />
              </svg>
              {{ store.evaluatingE2E ? '评估中...' : '🔬 开始端到端评估' }}
            </button>
          </div>
          <div v-if="store.evaluatingE2E && store.e2eProgress" class="mt-3 p-3 bg-gray-900/60 border border-gray-800 rounded-lg">
            <div class="flex items-center justify-between text-xs mb-2">
              <span class="text-blue-400 font-medium">
                {{ phaseLabel(store.e2eProgress.phase) }}：第 {{ store.e2eProgress.completedQuestions }}/{{ store.e2eProgress.totalQuestions }} 题
              </span>
              <span class="text-gray-500">已用时 {{ formatMs(store.e2eProgress.elapsedMs) }}</span>
            </div>
            <div class="h-2 bg-gray-800 rounded-full overflow-hidden mb-2">
              <div class="h-full bg-blue-600 rounded-full transition-all duration-500"
                   :style="{ width: progressPercent(store.e2eProgress) + '%' }"></div>
            </div>
            <div class="flex items-center justify-between text-[11px] text-gray-500">
              <span><template v-if="store.e2eProgress.avgMsPerQuestion">平均每题 {{ formatMs(store.e2eProgress.avgMsPerQuestion) }}</template></span>
              <span v-if="etaText(store.e2eProgress)">预计剩余 {{ etaText(store.e2eProgress) }}</span>
            </div>
            <p class="text-[10px] text-gray-600 leading-relaxed mt-2">
              原理：每题先检索资料、让答案模型生成回答，再由裁判模型按「忠实度/相关性」打分。全程后台运行，关掉页面不会中断。
            </p>
          </div>
          <div v-else-if="store.evaluatingE2E" class="text-xs text-blue-400 animate-pulse">
            正在提交端到端评估任务...
          </div>
        </section>

        <!-- ===== Step 6: 端到端评估结果 ===== -->
        <section v-if="store.e2eResult" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-blue-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">6</span>
            端到端评估结果
            <span class="text-xs text-gray-500 font-normal">
              ({{ store.e2eResult.totalQuestions }} 题, 答题={{ store.e2eResult.model }},
              裁判={{ store.e2eResult.judgeProvider }}/{{ store.e2eResult.judgeModel }})
            </span>
          </h2>

          <!-- 指标卡 -->
          <div class="grid grid-cols-2 gap-4 mb-6">
            <div class="bg-gray-800/50 rounded-xl p-4 text-center">
              <div class="text-3xl font-bold" :class="metricColor(store.e2eResult.avgFaithfulness)">
                {{ (store.e2eResult.avgFaithfulness * 100).toFixed(0) }}%
              </div>
              <div class="text-xs text-gray-500 mt-2">Faithfulness（忠实度）</div>
              <div class="mt-2 h-1.5 bg-gray-700 rounded-full overflow-hidden">
                <div class="h-full bg-emerald-500 rounded-full transition-all duration-500"
                  :style="{ width: (store.e2eResult.avgFaithfulness * 100) + '%' }"></div>
              </div>
              <div class="text-xs text-gray-600 mt-1">答案是否忠于参考资料</div>
            </div>

            <div class="bg-gray-800/50 rounded-xl p-4 text-center">
              <div class="text-3xl font-bold" :class="metricColor(store.e2eResult.answerRelevance)">
                {{ (store.e2eResult.answerRelevance * 100).toFixed(0) }}%
              </div>
              <div class="text-xs text-gray-500 mt-2">Answer Relevance（切题度）</div>
              <div class="mt-2 h-1.5 bg-gray-700 rounded-full overflow-hidden">
                <div class="h-full bg-blue-500 rounded-full transition-all duration-500"
                  :style="{ width: (store.e2eResult.answerRelevance * 100) + '%' }"></div>
              </div>
              <div class="text-xs text-gray-600 mt-1">答案是否切题回答了问题</div>
            </div>
          </div>

          <!-- 答案详情 -->
          <h3 class="text-sm font-medium text-gray-300 mb-3">每题答案与打分</h3>
          <div class="space-y-3 max-h-[600px] overflow-y-auto">
            <div
              v-for="(d, idx) in store.e2eResult.details"
              :key="idx"
              class="p-3 bg-gray-800/30 rounded-lg border border-gray-800"
            >
              <div class="flex items-start gap-2 mb-2">
                <span class="text-xs text-gray-600 mt-0.5">#{{ idx + 1 }}</span>
                <p class="text-sm text-gray-200 flex-1">{{ d.question }}</p>
              </div>
              <div class="flex gap-4 text-xs mb-2">
                <span :class="d.faithfulness >= 0.7 ? 'text-emerald-400' : d.faithfulness >= 0.4 ? 'text-yellow-400' : 'text-red-400'">
                  忠实度 {{ (d.faithfulness * 100).toFixed(0) }}%
                </span>
                <span :class="d.answerRelevance >= 0.7 ? 'text-emerald-400' : d.answerRelevance >= 0.4 ? 'text-yellow-400' : 'text-red-400'">
                  切题度 {{ (d.answerRelevance * 100).toFixed(0) }}%
                </span>
                <span class="text-gray-600">检索 {{ d.retrievedCount }} 条</span>
              </div>
              <div class="text-xs text-gray-400 pl-2 border-l-2 border-gray-700">
                <span class="text-gray-600">答案:</span>
                {{ d.generatedAnswer && d.generatedAnswer.length > 300 ? d.generatedAnswer.substring(0, 300) + '...' : d.generatedAnswer }}
              </div>
            </div>
          </div>
        </section>

      </div>
    </main>

    <!-- 重新出题确认弹层：已有测试集时先说明「替换 + 备份 + 旧成绩失效」再开跑 -->
    <div
      v-if="pendingGenerate"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/60"
      @click.self="pendingGenerate = false"
    >
      <div class="bg-gray-900 border border-gray-700 rounded-xl p-5 w-80 shadow-xl">
        <p class="text-sm text-gray-200 mb-1">确认重新生成测试集？</p>
        <p class="text-xs text-gray-500 mb-1 break-all">{{ selectedKb }}</p>
        <p class="text-xs text-gray-600 mb-4 leading-relaxed">
          将替换现有 {{ store.testSet.length }} 道题（旧测试集自动备份，保留最近 3 份）；
          旧评估成绩考的是旧卷子，将自动失效、需要重新评估。预计 5-15 分钟。
        </p>
        <div class="flex gap-2 justify-end">
          <button
            @click="pendingGenerate = false"
            class="px-3 py-1.5 rounded-lg text-xs bg-gray-800 text-gray-400 hover:bg-gray-700 transition"
          >取消</button>
          <button
            @click="confirmGenerate"
            class="px-3 py-1.5 rounded-lg text-xs bg-emerald-600 text-white hover:bg-emerald-500 transition"
          >确认重出</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRagEvalStore } from '../stores/ragEval'
import { useKnowledgeStore } from '../stores/knowledge'
import { useModels, FALLBACK_MODELS, billingTag, modelLabel } from '../composables/useModels'

const store = useRagEvalStore()
const knowledgeStore = useKnowledgeStore()

const selectedKb = ref('')
const questionsPerChunk = ref(3)
/** 重出题确认：已有测试集时先弹层说明「替换 + 备份 + 旧成绩失效」 */
const pendingGenerate = ref(false)

/** 时间戳格式化为 年-月-日 时:分 */
function formatTs(ts) {
  if (!ts) return ''
  const d = new Date(ts)
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

// Step 1: 测试集生成的厂商/模型
const genProvider = ref('ollama')
const modelName = ref('gemma3:4b')

// ===== 进度辅助（出题 / 评估 / E2E 共用的进度条） =====
function phaseLabel(phase) {
  switch (phase) {
    case 'GENERATING': return '正在逐块出题'
    case 'SAVING': return '正在保存测试集'
    case 'RUNNING': return '正在评估'
    case 'DONE': return '已完成'
    case 'FAILED': return '已失败'
    default: return phase || '进行中'
  }
}

function progressPercent(p) {
  if (!p) return 0
  const done = p.completedChunks ?? p.completedQuestions ?? 0
  const total = p.totalChunks ?? p.totalQuestions ?? 0
  if (!total) return 0
  return Math.min(100, Math.round((done / total) * 100))
}

function formatMs(ms) {
  if (ms == null) return ''
  if (ms < 1000) return ms + 'ms'
  const s = ms / 1000
  if (s < 60) return s.toFixed(1) + '秒'
  const m = Math.floor(s / 60)
  return m + '分' + Math.round(s % 60) + '秒'
}

function etaText(p) {
  if (!p) return ''
  const done = p.completedChunks ?? p.completedQuestions ?? 0
  const total = p.totalChunks ?? p.totalQuestions ?? 0
  if (!done || !total || p.phase === 'DONE' || p.phase === 'FAILED') return ''
  const remain = total - done
  if (remain <= 0) return ''
  const etaMs = (p.elapsedMs / done) * remain
  return formatMs(etaMs)
}
const { availableModels: genAvailableModels, modelsLoading: genModelsLoading } =
  useModels(computed(() => genProvider.value))

// Step 5: E2E 答题模型
const answerProvider = ref('ollama')
const answerModel = ref('qwen3:8b')
const { availableModels: ansAvailableModels, modelsLoading: ansModelsLoading } =
  useModels(computed(() => answerProvider.value))

// Step 5: E2E 裁判模型
const judgeProvider = ref('qwen')
const judgeModel = ref('qwen-plus')
const { availableModels: judgeAvailableModels, modelsLoading: judgeModelsLoading } =
  useModels(computed(() => judgeProvider.value))
const topK = ref(5)
const minSim = ref(0.3)
const useBM25 = ref(true)
const useRerank = ref(false)
const useGraphRag = ref(false)

const missedDetails = computed(() => {
  if (!store.evalResult || !store.evalResult.details) return []
  return store.evalResult.details.filter((d) => !d.hit)
})

/** 当前选中知识库的分块数（取自 stats.knowledgeBases 明细），未选中时为 null */
const currentKbChunks = computed(() => {
  if (!knowledgeStore.stats || !selectedKb.value) return null
  return knowledgeStore.stats.knowledgeBases?.[selectedKb.value] ?? null
})

function metricColor(value) {
  if (value >= 0.7) return 'text-emerald-400'
  if (value >= 0.4) return 'text-yellow-400'
  return 'text-red-400'
}

async function onKbChange() {
  if (selectedKb.value) {
    await store.fetchTestSet(selectedKb.value)
    await store.fetchLastResult(selectedKb.value)
    await store.fetchResults(selectedKb.value)
    await store.fetchLastE2EResult(selectedKb.value)
  }
}

async function handleGenerate() {
  if (!selectedKb.value) return
  // 已有测试集时先确认：重出会替换现有卷子并让旧成绩失效，避免误点
  if (store.testSet.length > 0) {
    pendingGenerate.value = true
    return
  }
  await store.generateTestSet(selectedKb.value, questionsPerChunk.value, genProvider.value, modelName.value)
}

async function confirmGenerate() {
  pendingGenerate.value = false
  if (!selectedKb.value) return
  await store.generateTestSet(selectedKb.value, questionsPerChunk.value, genProvider.value, modelName.value)
}

async function handleClear() {
  if (!confirm(`确定清空「${selectedKb.value}」的测试集？`)) return
  await store.clearTestSet(selectedKb.value)
}

async function handleDeleteQuestion(qid) {
  await store.deleteQuestion(selectedKb.value, qid)
}

async function handleRunEval() {
  await store.runEvaluation(selectedKb.value, topK.value, minSim.value, useBM25.value, useRerank.value, useGraphRag.value)
}

async function handleRunE2E() {
  await store.runE2EEvaluation(
    selectedKb.value, topK.value, minSim.value, useBM25.value, useRerank.value,
    answerProvider.value, answerModel.value,
    judgeProvider.value, judgeModel.value,
    useGraphRag.value,
  )
}

onMounted(async () => {
  await knowledgeStore.fetchList()
  await knowledgeStore.fetchStats()
})
</script>
