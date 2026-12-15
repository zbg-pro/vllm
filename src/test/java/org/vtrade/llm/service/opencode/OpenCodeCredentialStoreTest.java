package org.vtrade.llm.service.opencode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * OpenCode 凭据存储测试
 * 覆盖：存取回环、新文件返回 empty、原子落盘权限 600、损坏文件容错
 */
class OpenCodeCredentialStoreTest {

    @TempDir
    Path tempDir;

    private OpenCodeCredentials sample() {
        return new OpenCodeCredentials(
                "at-abc123",
                "rt-xyz789",
                1796000000000L,
                "zhangling@bitv.com",
                "wrk_01KRMQVTXYGY5WHMRA74GZJ3DQ");
    }

    @Test
    void emptyWhenFileMissing() throws Exception {
        OpenCodeCredentialStore store = new OpenCodeCredentialStore(tempDir.resolve("cred.json"));
        assertTrue(store.load().isEmpty(), "文件不存在应返回 empty，不抛异常");
        assertFalse(Files.exists(tempDir.resolve("cred.json")));
    }

    @Test
    void saveLoadRoundTripAllFields() throws Exception {
        Path file = tempDir.resolve("cred.json");
        OpenCodeCredentialStore store = new OpenCodeCredentialStore(file);
        OpenCodeCredentials in = sample();
        store.save(in);
        Optional<OpenCodeCredentials> out = store.load();
        assertTrue(out.isPresent());
        assertEquals(in.accessToken(), out.get().accessToken());
        assertEquals(in.refreshToken(), out.get().refreshToken());
        assertEquals(in.expiresAtEpochMs(), out.get().expiresAtEpochMs());
        assertEquals(in.email(), out.get().email());
        assertEquals(in.workspace(), out.get().workspace());
    }

    @Test
    void savedFileHasOwnerOnlyPermission() throws Exception {
        Path file = tempDir.resolve("cred.json");
        OpenCodeCredentialStore store = new OpenCodeCredentialStore(file);
        store.save(sample());
        // 本机 JDK 镜像被裁剪掉 java.nio.file.Posix* 类，改用字符串式 unix:mode 校验（健康 JDK 同样适用）
        assumeTrue(file.getFileSystem().supportedFileAttributeViews().contains("unix"));
        int mode = (int) Files.getAttribute(file, "unix:mode");
        assertEquals(0600, mode & 0777, "凭据文件必须仅属主可读写 (rw-------)");
    }

    @Test
    void corruptedFileReturnsEmpty() throws Exception {
        Path file = tempDir.resolve("cred.json");
        Files.writeString(file, "{ not-valid-json !!");
        OpenCodeCredentialStore store = new OpenCodeCredentialStore(file);
        assertTrue(store.load().isEmpty(), "损坏文件应返回 empty，不抛异常");
    }
}
