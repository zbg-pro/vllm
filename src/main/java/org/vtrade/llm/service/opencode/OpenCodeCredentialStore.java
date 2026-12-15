package org.vtrade.llm.service.opencode;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * OpenCode OAuth 凭据落盘存储
 *
 * <p>路径解析优先级：环境变量 {@code OPENCODE_OAUTH_FILE} &gt; {@code ~/.vllm/opencode-oauth.json}。
 * 写入采用同目录临时文件 + 原子 move，避免并发读写读到半截文件；
 * 写后尽力设置属主 600 权限（best-effort，失败仅告警不阻塞鉴权主流程）。</p>
 *
 * <p>注意：权限设置使用字符串式 {@code unix:mode} 属性而非 {@code java.nio.file.PosixFilePermissions} API，
 * 因当前开发机 JDK 镜像（temurin-17 / corretto-17）的 modules 被裁剪掉了 Posix* 类，
 * 字符串式属性在裁剪与健康 JDK 上均可正常工作。</p>
 */
@Slf4j
@Component
public class OpenCodeCredentialStore {

    /** 凭据文件路径环境变量（k8s 挂卷等场景覆盖默认路径） */
    public static final String ENV_PATH = "OPENCODE_OAUTH_FILE";

    private static final String DEFAULT_RELATIVE_PATH = ".vllm/opencode-oauth.json";
    /** 属主读写权限位 rw------- */
    private static final int MODE_OWNER_ONLY = 0600;

    private final Path file;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 生产默认构造：环境变量 &gt; 家目录默认路径 */
    public OpenCodeCredentialStore() {
        this(defaultPath());
    }

    /** 测试与部署注入用 */
    public OpenCodeCredentialStore(Path file) {
        this.file = file;
    }

    private static Path defaultPath() {
        String env = System.getenv(ENV_PATH);
        if (env != null && !env.isBlank()) {
            return Path.of(env);
        }
        return Path.of(System.getProperty("user.home"), DEFAULT_RELATIVE_PATH);
    }

    /** 读取凭据：文件缺失或损坏一律返回 empty（按未授权处理），绝不抛异常打断调用方 */
    public Optional<OpenCodeCredentials> load() {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            OpenCodeCredentials c = mapper.readValue(file.toFile(), OpenCodeCredentials.class);
            if (c == null || c.accessToken() == null || c.refreshToken() == null) {
                return Optional.empty();
            }
            return Optional.of(c);
        } catch (Exception e) {
            log.warn("[OpenCodeOAuth] 凭据文件读取失败，按未授权处理: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 原子落盘凭据：同目录临时文件写入 + 权限设置 + 原子 rename */
    public void save(OpenCodeCredentials c) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
            Files.write(tmp, mapper.writeValueAsBytes(c));
            setOwnerOnlyModeBestEffort(tmp);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("OpenCode 凭据落盘失败: " + file, e);
        }
    }

    /** 尽力设置属主 600 权限：仅 unix 视图文件系统生效，失败只告警（不阻塞凭据主流程） */
    private void setOwnerOnlyModeBestEffort(Path p) {
        try {
            if (!p.getFileSystem().supportedFileAttributeViews().contains("unix")) {
                return;
            }
            Files.setAttribute(p, "unix:mode", MODE_OWNER_ONLY);
        } catch (Exception e) {
            log.warn("[OpenCodeOAuth] 凭据文件权限设置失败（不阻塞）: {}", e.getMessage());
        }
    }
}
