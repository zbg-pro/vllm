# vllm 项目工作约定

## 前端改动验收（2026-12-11 复盘教训，强制）

本项目前端使用 `vite-plugin-pwa`，浏览器会通过 Service Worker 预缓存 js/css/html。
**普通刷新不会加载新代码**——任何「改了没效果」必须先排查缓存，再怀疑代码逻辑。

每次改前端并打包后，必须完成以下验收：

1. 记录本次构建的 bundle 文件名（`chat-ui/dist/index.html` 中的 `assets/index-*.js`）。
2. 重启服务后确认服务端提供的是新 bundle：
   ```bash
   curl -s http://localhost:8090/ | grep -o 'assets/index-[^"]*\.js'
   ```
3. 让用户用**无痕窗口**验证，或 DevTools → Application → Service Workers → Unregister 后连续刷新两次。
4. **判断代码是否生效的唯一硬证据**：浏览器 F12 → Network 中实际加载的 bundle 文件名与本次构建一致。不一致就继续处理缓存，不要开始改代码。

## 排查纪律

- 先确认运行版本/缓存，再改代码；不允许「改了没效果就继续改」。
- 用户说「另一个页面正常」时，先 diff 两个页面的 DOM/CSS 结构，再做改动。
- 一次只改一个变量，改完立即验证；**连续两次修复无效必须停止盲改**，转为系统取证。
- 让用户提供具体操作步骤来复现，不凭描述脑补。

## 已知环境事实

- PWA 已设置 `selfDestroying: true`，`main.js` 会主动注销 Service Worker 并清空缓存。
- 前端静态资源打包进 fat jar：改前端后必须 `npm run build` → 复制 `dist` 到 `src/main/resources/static` 和 `target/classes/static` → `mvn -DskipTests package` → `cp target/vllm.jar vllm.jar`。
- 聊天页背景使用静态渐变（避免动态合成层干扰滚动）；评估页使用专属太空背景；其他页面使用极光 + SVG 数据光波。
- 聊天页与知识库问答页的消息容器结构必须保持一致：`flex-1 min-h-0 overflow-y-auto p-4 space-y-4`。
- 详细复盘见 `docs/2026-12-11-聊天页显示异常排查复盘.md`。
