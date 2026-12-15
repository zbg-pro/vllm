import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { VitePWA } from 'vite-plugin-pwa'

export default defineConfig({
  plugins: [
    vue(),
    VitePWA({
      // 自毁模式：新版本激活时主动注销旧 Service Worker 并清理缓存，保证改动能立即生效
      selfDestroying: true,
      registerType: 'autoUpdate',
      includeAssets: ['icon-192.png'],
      manifest: {
        name: 'BitV AI',
        short_name: 'BitV AI',
        description: 'AI 聊天网关 - 多提供商聊天、RAG 知识库、Agent',
        theme_color: '#0f172a',
        background_color: '#0f172a',
        display: 'standalone',
        scope: '/',
        start_url: '/',
        lang: 'zh-CN',
        icons: [
          {
            src: 'icon-192.png',
            sizes: '192x192',
            type: 'image/png',
          },
          {
            src: 'icon-512.png',
            sizes: '512x512',
            type: 'image/png',
          },
          {
            src: 'icon-maskable-512.png',
            sizes: '512x512',
            type: 'image/png',
            purpose: 'maskable',
          },
        ],
      },
      workbox: {
        // 只缓存静态资源，API 请求不走 SW
        navigateFallback: 'index.html',
        navigateFallbackDenylist: [/^\/api\//],
        globPatterns: ['**/*.{js,css,html,ico,png,svg,woff2}'],
        runtimeCaching: [
          {
            // API 请求：NetworkOnly（不缓存，避免拿到旧数据）
            urlPattern: /^https?:\/\/localhost:8090\/api\/.*/,
            handler: 'NetworkOnly',
            method: 'GET',
          },
        ],
      },
      devOptions: {
        enabled: true,
      },
    }),
  ],
  build: {
    rollupOptions: {
      output: {
        // 给懒加载的第三方库起可读名字：默认会拿包内 dist/index.js 当 chunk 名，全变成 index-xxx.js
        manualChunks(id) {
          if (id.includes('node_modules')) {
            if (id.includes('markmap-lib')) return 'markmap-lib'
            if (id.includes('markmap-view')) return 'markmap-view'
            if (id.includes('markmap-common')) return 'markmap-common'
            if (id.includes('html2pdf') || id.includes('jspdf') || id.includes('html2canvas')) return 'pdf'
            if (id.includes('echarts') || id.includes('zrender')) return 'graph'
          }
        },
      },
    },
  },
  server: {
    port: 3001,
    proxy: {
      '/api': {
        target: 'http://localhost:8090',
        changeOrigin: true,
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.setHeader('Accept-Encoding', 'identity')
          })
        },
      },
      '/ws': {
        target: 'ws://localhost:8090',
        ws: true,
      },
    },
  },
})
