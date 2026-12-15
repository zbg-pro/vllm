# Chat UI 前端部署说明

## 环境要求

- Node.js >= 18
- npm >= 9

## 常用命令

| 操作 | 命令 | 说明 |
|------|------|------|
| 安装依赖 | `cd chat-ui && npm install` | 首次或依赖变更后执行 |
| 开发启动 | `cd chat-ui && npm run dev` | Vite dev server，端口 3000，支持热更新 |
| 打包构建 | `cd chat-ui && npm run build` | 输出到 `chat-ui/dist/` 目录，生产环境使用 |
| 预览构建结果 | `cd chat-ui && npm run preview` | 本地预览打包后的 dist 产物 |

## 开发模式

开发模式下前端运行在 `http://localhost:3000`，通过 Vite proxy 转发 API 请求到后端 `http://localhost:8090`。

SSE（流式聊天）连接直连后端 `http://localhost:8090`（绕过 Vite proxy），依赖后端 CORS 配置支持跨域。

相关配置见 `chat-ui/vite.config.js`：

```js
server: {
  port: 3000,
  proxy: {
    '/api': {
      target: 'http://localhost:8090',
      changeOrigin: true,
      // SSE 流式响应必须禁用压缩和缓冲
      configure: (proxy) => {
        proxy.on('proxyReq', (proxyReq) => {
          proxyReq.setHeader('Accept-Encoding', 'identity')
        })
      }
    }
  }
}
```

## 生产部署

### 方式一：后端静态文件服务（推荐）

将前端打包产物集成到 Spring Boot，由后端统一提供服务：

```bash
# 1. 打包前端
cd chat-ui && npm run build

# 2. 复制 dist 内容到后端静态资源目录
rm -rf ../src/main/resources/static/*
cp -r dist/* ../src/main/resources/static/

# 3. 重启后端即可访问 http://localhost:8090
```

注意：此方式下 SSE 直连地址 `http://localhost:8090` 同源，不存在跨域问题。

### 方式二：独立部署前端

前端单独部署到 Nginx 或其他 Web 服务器：

```bash
cd chat-ui && npm run build
# 将 dist/ 目录部署到 Web 服务器
```

Nginx 配置参考：

```nginx
server {
    listen 80;
    server_name your-domain.com;
    root /path/to/chat-ui/dist;
    index index.html;

    # SPA 路由 fallback
    location / {
        try_files $uri $uri/ /index.html;
    }

    # API 代理到后端
    location /api/ {
        proxy_pass http://localhost:8090;
        proxy_http_version 1.1;
        proxy_set_header Connection '';

        # SSE 流式响应：禁用缓冲
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 300s;
    }
}
```

## 目录结构

```
chat-ui/
├── public/           # 静态资源（直接复制到 dist）
├── src/
│   ├── assets/       # 样式和图标
│   ├── components/   # Vue 组件
│   ├── composables/  # 可复用逻辑（useSSE, useChatApi）
│   ├── stores/       # Pinia 状态管理（chat.js）
│   └── views/        # 页面视图
├── package.json      # 依赖和脚本
├── vite.config.js    # Vite 配置（代理、端口）
└── .gitignore        # 排除 node_modules/dist
```

## 注意事项

- `node_modules/` 不要提交到 Git，`chat-ui/.gitignore` 已配置排除
- 如误删 `node_modules`，执行 `npm install` 即可恢复
- SSE 流式接口为 `GET /api/v1/chat/sse`，浏览器 EventSource 只支持 GET 请求
- 非流式降级接口为 `POST /api/v1/chat`，SSE 连接失败时自动降级