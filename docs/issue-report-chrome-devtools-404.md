# 问题报告：GlobalExceptionHandler 报 Chrome DevTools 404

- 日期：2026-12-10
- 报告人：张玲（zhangling@bitv.com）
- 分析人：HighBlock-小叮当
- 结论：**非业务缺陷，无需修复**。来源是 Chrome 浏览器 DevTools 的自动探测请求，服务端已按设计正确降级处理。

## 一、现象

`logs/spring.log` 中出现：

```
DEBUG 64658 --- [vllm-gateway] [reactor-http-nio-*] o.v.l.exception.GlobalExceptionHandler :
  [exception] Static resource not found: 404 NOT_FOUND
  "No static resource .well-known/appspecific/com.chrome.devtools.json."
```

当日出现 3 次：16:21:19、16:25:16、16:26:42，日志级别为 DEBUG（非 ERROR）。

## 二、根因链路

```mermaid
sequenceDiagram
    participant C as Chrome 浏览器（DevTools 开启中）
    participant S as vllm-gateway 静态资源处理
    participant E as GlobalExceptionHandler

    C->>S: GET /.well-known/appspecific/com.chrome.devtools.json
    S->>S: 无此静态资源（WebFlux ResourceHandler）
    S-->>E: 抛 NoResourceFoundException(404)
    E->>E: log.debug 记录，返回 404 JSON
    E-->>C: 404 NOT_FOUND
```

1. **请求来源**：`.well-known/appspecific/com.chrome.devtools.json` 是 Chrome DevTools 的项目配置自动发现协议路径。浏览器打开 DevTools 调试本机页面时会主动 GET 该路径，期望服务返回 workspace 配置；服务没实现该协议，属正常情况。当天 16:19-16:26 有正常访问流量（ModelDiscovery、GraphRAG），16:21-16:26 三次触发与开发者开 DevTools 调试的时间吻合。
   - 标注：Chrome 行为说明基于已有知识（Chrome 130+ 起），本机外网不通未能联网复核版本号，路径语义以官方协议为准。
2. **框架行为**：Spring Boot 3.3.5（pom.xml `spring-boot-starter-parent` 3.3.5）。Spring Framework 6.1 起静态资源 404 不再静默，而是抛 `org.springframework.web.reactive.resource.NoResourceFoundException`（WebFlux 版本，线程名 reactor-http-nio-* 印证 WebFlux）。
3. **本服务处理**：`src/main/java/org/vtrade/llm/exception/GlobalExceptionHandler.java` 第 43-48 行专门捕获该异常，`log.debug` 记录并返回 404 JSON（code=NOT_FOUND，message=资源未找到）。若无此 handler，将落入第 50 行 `Exception.class` 兜底，打 ERROR + 全堆栈。

## 三、证据清单

| 证据 | 位置 | 关键内容 |
| --- | --- | --- |
| 日志统计 | `logs/spring.log` | 该路径 404 仅 3 条，均 DEBUG 级；另有 2 条 `rag-eval` 404（09:36，同类处理） |
| 异常处理代码 | `src/main/java/org/vtrade/llm/exception/GlobalExceptionHandler.java:43-48` | `@ExceptionHandler(NoResourceFoundException.class)` → `log.debug` |
| 框架版本 | `pom.xml` | `spring-boot-starter-parent` 3.3.5 |

## 四、影响评估

- 无业务影响：该请求只来自浏览器 DevTools，返回 404 是预期响应。
- 无性能影响：单次请求，未引发重试或堆积。
- 日志噪音评估：DEBUG 级别，默认日志级别下几乎不可见，无刷屏风险。

## 五、处置建议

维持现状，不修改代码。可选降噪手段（如未来日志量增多再启用）：

1. 不处理：现状已是最低噪音（DEBUG + 404 JSON）。
2. 如需彻底屏蔽，可在 logback 配置中将 `org.vtrade.llm.exception.GlobalExceptionHandler` 的相关输出过滤，或对 `.well-known/**` 路径直接短路返回 404，避免进入异常处理器。

## 六、附带发现

同日 09:36 存在 2 条 `No static resource rag-eval`，说明有人直接访问了 `/rag-eval` 路径且服务无对应静态资源或路由，同样被降级处理，无风险。若 `/rag-eval` 预期是前端路由，需由前端确认是否漏配。
