package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 文件写入工具
 * <p>
 * 原生 Java IO 写入文本文件（Markdown / TXT / JSON 等），
 * 不依赖 shell，不受引号/管道/特殊字符干扰。
 * 比 executeShell 的 echo 重定向方式更可靠。
 */
@Slf4j
@Component
public class FileWriterTool implements ToolHandler {

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private PathGuard pathGuard;

    private PathGuard getPathGuard() {
        return pathGuard;
    }

    /**
     * 返回允许写入的基目录描述（供工具描述展示给 LLM）。
     * 形如 "/Users/zhanglin" 或 "/Users/zhanglin, /tmp"。
     */
    private String allowedDirsDesc() {
        return pathGuard.getAllowedDirs().stream()
                .map(Path::toString)
                .collect(Collectors.joining(", "));
    }

    @Override
    public String getName() {
        return "writeFile";
    }

    @Override
    public ToolDefinition getDefinition() {
        String allowed = allowedDirsDesc();
        String desc = "将文本内容写入本地文件。支持 Markdown、TXT、JSON 等任意文本格式。"
                + "路径必须是绝对路径（如 /path/to/report.md），不要使用 ~ 或相对路径。"
                + "允许写入的基目录: " + allowed + "；path 必须落在其中某个目录之下。"
                + "如使用占位用户名（如 /Users/xxx/...）会被自动归一化到上述真实基目录。"
                + "如果目录不存在会自动创建。";
        String pathDesc = "文件绝对路径，必须以允许的基目录开头: " + allowed
                + "（如 " + allowed.split(",")[0].trim() + "/report.md）";
        return ToolDefinition.function(
                "writeFile",
                desc,
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("path", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", pathDesc);
                        }});
                        put("content", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "要写入的完整文本内容");
                        }});
                    }});
                    put("required", Arrays.asList("path", "content"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String filePath = (String) arguments.get("path");
        String content = arguments.get("content") != null
                ? String.valueOf(arguments.get("content"))
                : "";

        if (filePath == null || filePath.trim().isEmpty()) {
            return toJsonError("path 参数不能为空");
        }

        try {
            // 安全检查 + 占位路径归一化：路径必须落在基目录白名单内
            Path path;
            try {
                path = getPathGuard().resolvePath(filePath);
            } catch (IllegalArgumentException e) {
                return toJsonError(e.getMessage());
            }

            // 自动创建父目录
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
                log.info("[FileWriter] Created directories: {}", parent);
            }

            // 写入文件
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            Files.write(path, bytes);

            log.info("[FileWriter] Written {} bytes to {}", bytes.length, path);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("path", path.toString());
            result.put("size", bytes.length);
            result.put("sizeHuman", formatSize(bytes.length));
            result.put("encoding", "UTF-8");

            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[FileWriter] Write failed: {}", e.getMessage(), e);
            return toJsonError("写入文件失败: " + e.getMessage());
        }
    }

    private String formatSize(int bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }

    private String toJsonError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"unknown error\"}";
        }
    }
}
