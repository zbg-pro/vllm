import { createRouter, createWebHistory } from 'vue-router'
import ChatView from '../views/ChatView.vue'
import KnowledgeView from '../views/KnowledgeView.vue'
import RagChatView from '../views/RagChatView.vue'
import AgentChatView from '../views/AgentChatView.vue'
import RagEvalView from '../views/RagEvalView.vue'
import EntityGraphView from '../views/EntityGraphView.vue'
import GraphRagView from '../views/GraphRagView.vue'
import TraceView from '../views/TraceView.vue'
import VectorStoreView from '../views/VectorStoreView.vue'

const routes = [
  {
    path: '/',
    name: 'chat',
    component: ChatView,
  },
  {
    path: '/knowledge',
    name: 'knowledge',
    component: KnowledgeView,
  },
  {
    path: '/rag',
    name: 'rag',
    component: RagChatView,
  },
  {
    path: '/agent',
    name: 'agent',
    component: AgentChatView,
  },
  {
    path: '/rag-eval',
    name: 'rag-eval',
    component: RagEvalView,
  },
  {
    // 新版力导向关系图（默认）
    path: '/graph',
    name: 'graph',
    component: EntityGraphView,
  },
  {
    // 旧版自绘视图，先保留对照，稳定后再删
    path: '/graph-old',
    name: 'graph-old',
    component: GraphRagView,
  },
  {
    path: '/trace',
    name: 'trace',
    component: TraceView,
  },
  {
    path: '/vector',
    name: 'vector',
    component: VectorStoreView,
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

export default router