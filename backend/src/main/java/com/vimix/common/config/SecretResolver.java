package com.vimix.common.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 供应商密钥解析：数据库只保存环境变量名；值依次取进程环境变量、data\secrets\backend.env（KEY=VALUE，本机开发用，不入库不入日志）。
 */
@Component
public class SecretResolver {

    private final Path file;

    public SecretResolver(VimixProperties properties) {
        this.file = properties.dataPath().resolve("secrets").resolve("backend.env");
    }

    public Optional<String> resolve(String envName) {
        if (envName == null || envName.isBlank()) {
            return Optional.empty();
        }
        String value = System.getenv(envName);
        if (value != null && !value.isBlank()) {
            return Optional.of(value.strip());
        }
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.strip();
                if (trimmed.startsWith("#") || !trimmed.contains("=")) {
                    continue;
                }
                int eq = trimmed.indexOf('=');
                if (trimmed.substring(0, eq).strip().equals(envName)) {
                    String v = trimmed.substring(eq + 1).strip();
                    if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) {
                        v = v.substring(1, v.length() - 1);
                    }
                    return v.isBlank() ? Optional.empty() : Optional.of(v);
                }
            }
        } catch (IOException ex) {
            return Optional.empty();
        }
        return Optional.empty();
    }
}
