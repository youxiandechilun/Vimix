package com.vimix.common.config;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelSecretVault;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 供应商密钥解析：新模型连接从密文读取；旧模型连接按环境变量、backend.env、host.env 顺序读取。
 */
@Component
public class SecretResolver {

    private final Path file;
    private final ModelConnectionMapper connections;
    private final ModelSecretVault vault;

    public SecretResolver(VimixProperties properties) {
        this(properties, null, null);
    }

    @Autowired
    public SecretResolver(VimixProperties properties, ModelConnectionMapper connections, ModelSecretVault vault) {
        this.file = properties.dataPath().resolve("secrets").resolve("backend.env");
        this.connections = connections;
        this.vault = vault;
    }

    public record ModelCredentials(String baseUrl, String apiKey) {
        @Override public String toString() { return "ModelCredentials[apiKey=[REDACTED]]"; }
    }

    public record TextCredentials(String baseUrl, String apiKeyEnv, String apiKey) {
        @Override public String toString() { return "TextCredentials[apiKey=[REDACTED]]"; }
    }

    /** 旧文字模型的环境变量仍由宿主读取，迁移连接不要求后端持有 host.env 中的 Key。 */
    public TextCredentials forTextModel(ModelRow model) {
        if (model.connectionId() == null) return new TextCredentials(model.baseUrl(), model.apiKeyEnv(), null);
        var connection = connection(model);
        if (connection.secretCiphertext() == null || connection.secretCiphertext().isBlank()) {
            return new TextCredentials(connection.baseUrl(), connection.apiKeyEnv(), null);
        }
        return new TextCredentials(connection.baseUrl(), null,
                vault.decrypt(String.valueOf(connection.id()), connection.secretCiphertext()));
    }

    /** URL 和 Key 从同一条连接读取，避免更新连接后混用旧地址与新凭据。 */
    public ModelCredentials forModel(ModelRow model) {
        if (model.connectionId() == null) {
            return new ModelCredentials(model.baseUrl(), resolveLegacyModelKey(model.apiKeyEnv()).orElseThrow(() ->
                    new IllegalStateException("未配置模型密钥（环境变量 " + model.apiKeyEnv() + "）")));
        }
        var connection = connection(model);
        String key = connection.secretCiphertext() != null && !connection.secretCiphertext().isBlank()
                ? vault.decrypt(String.valueOf(connection.id()), connection.secretCiphertext())
                : resolveLegacyModelKey(connection.apiKeyEnv()).orElseThrow(() ->
                        new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "未配置服务连接的 API Key"));
        return new ModelCredentials(connection.baseUrl(), key);
    }

    private ModelConnectionMapper.ConnectionRow connection(ModelRow model) {
        if (connections == null || vault == null) throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE);
        return connections.find(model.connectionId()).orElseThrow(() ->
                new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "服务连接不存在，请重新选择模型"));
    }

    /** 管理页只展示配置状态，兼容原先分别由后端、宿主读取的密钥文件。 */
    public boolean isLegacyKeyConfigured(String envName) {
        return resolveLegacyModelKey(envName).isPresent();
    }

    /** 模型目录和模型连接共用同一解析规则；旧文字运行仍由 forTextModel 把变量名交给宿主。 */
    public Optional<String> resolveLegacyModelKey(String envName) {
        return resolve(envName).or(() -> readFile(file.resolveSibling("host.env"), envName));
    }

    public Optional<String> resolve(String envName) {
        if (envName == null || envName.isBlank()) {
            return Optional.empty();
        }
        String value = System.getenv(envName);
        if (value != null && !value.isBlank()) {
            return Optional.of(value.strip());
        }
        return readFile(file, envName);
    }

    private static Optional<String> readFile(Path source, String envName) {
        if (envName == null || envName.isBlank() || !Files.isRegularFile(source)) {
            return Optional.empty();
        }
        try {
            for (String line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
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
