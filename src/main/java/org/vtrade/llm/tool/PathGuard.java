package org.vtrade.llm.tool;

import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 文件路径安全校验
 * 所有文件写入/浏览工具的路径必须落在配置的基目录白名单内
 */
@Component
public class PathGuard {

    private final List<Path> allowedDirs;

    public PathGuard(LlmProperties properties) {
        String dirs = properties.getAgent().getAllowedBaseDirs();
        if (dirs == null || dirs.trim().isEmpty()) {
            this.allowedDirs = Arrays.asList(
                    Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize());
        } else {
            this.allowedDirs = Arrays.stream(dirs.split("\\s*,\\s*"))
                    .filter(s -> !s.isEmpty())
                    .map(s -> Paths.get(s).toAbsolutePath().normalize())
                    .collect(Collectors.toList());
        }
    }

    public List<Path> getAllowedDirs() {
        return allowedDirs;
    }

    /**
     * 检查路径是否在允许的基目录内
     *
     * @return null=允许, 非 null=错误消息
     */
    public String checkPath(String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            return "path 参数不能为空";
        }
        Path normalized = Paths.get(normalizePlaceholders(filePath)).toAbsolutePath().normalize();

        // 必须落在某个允许的基目录下
        for (Path base : allowedDirs) {
            if (normalized.startsWith(base)) {
                return null;
            }
        }

        return "路径不在允许的目录内: " + normalized + "（允许: " + allowedDirs + "）";
    }

    /**
     * 解析并校验路径，返回最终用于写盘的绝对路径。
     * 会先对常见的占位用户名（如 /Users/xxx/...、/home/user/...）做归一化，
     * 再确保结果落在基目录白名单内；否则抛出 IllegalArgumentException。
     */
    public Path resolvePath(String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            throw new IllegalArgumentException("path 参数不能为空");
        }
        Path normalized = Paths.get(normalizePlaceholders(filePath)).toAbsolutePath().normalize();
        for (Path base : allowedDirs) {
            if (normalized.startsWith(base)) {
                return normalized;
            }
        }
        throw new IllegalArgumentException(
                "路径不在允许的目录内: " + normalized + "（允许: " + allowedDirs + "）");
    }

    /**
     * 常见的"用户名占位符"，模型常用其构造路径而非真实用户名。
     */
    private static final Set<String> PLACEHOLDER_USERS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "xxx", "user", "username", "your_user", "youruser", "yourname",
                    "you", "me", "name", "example", "placeholder", "place",
                    "todo", "<user>", "<username>", "demo")));

    /**
     * 对 /Users/&lt;占位&gt;/... 或 /home/&lt;占位&gt;/... 形式的路径做归一化：
     * 若基目录白名单里存在同根目录（/Users 或 /home）的真实目录，
     * 且输入路径的第二段是占位符，则将第二段替换为真实用户名段。
     * 其它形式（绝对/相对路径、Windows 路径等）原样返回。
     */
    String normalizePlaceholders(String filePath) {
        if (filePath == null) {
            return null;
        }
        String trimmed = filePath.trim();
        for (Path base : allowedDirs) {
            Path parent = base.getParent();
            if (parent == null) {
                continue;
            }
            String root = parent.toString();
            String sep = root.endsWith("/") ? "" : "/";
            if (!trimmed.startsWith(root + sep)) {
                continue;
            }
            String rest = trimmed.substring(root.length() + sep.length());
            int slash = rest.indexOf('/');
            String firstSeg = slash < 0 ? rest : rest.substring(0, slash);
            String realUser = base.getName(base.getNameCount() - 1).toString();
            if (!firstSeg.equals(realUser) && isPlaceholder(firstSeg)) {
                String tail = slash < 0 ? "" : rest.substring(slash);
                return root + sep + realUser + tail;
            }
        }
        return filePath;
    }

    private static boolean isPlaceholder(String seg) {
        return seg != null && PLACEHOLDER_USERS.contains(seg.toLowerCase());
    }

    /**
     * 检查浏览路径是否在允许的基目录内（fileBrowserBaseDirs）
     */
    public static String checkBrowsePath(String filePath, LlmProperties properties) {
        String dirs = properties.getAgent().getFileBrowserBaseDirs();
        if (dirs == null || dirs.trim().isEmpty()) {
            return null;
        }
        if (filePath == null || filePath.trim().isEmpty()) {
            return null;
        }
        Path normalized = Paths.get(filePath).toAbsolutePath().normalize();
        List<Path> allowed = Arrays.stream(dirs.split("\\s*,\\s*"))
                .filter(s -> !s.isEmpty())
                .map(s -> Paths.get(s).toAbsolutePath().normalize())
                .collect(Collectors.toList());
        for (Path base : allowed) {
            if (normalized.startsWith(base)) {
                return null;
            }
        }
        return "目录不在允许的浏览范围内: " + normalized + "（允许: " + allowed + "）";
    }
}
