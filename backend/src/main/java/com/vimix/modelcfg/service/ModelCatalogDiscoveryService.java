package com.vimix.modelcfg.service;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 发现只读取远端目录，不持久化凭据，也不从模型名称推断能力或价格。 */
@Service
public class ModelCatalogDiscoveryService {
    public record DiscoverInput(String baseUrl, String apiKey, Long connectionId, String protocol) {
        @Override public String toString() { return "DiscoverInput[connectionId=" + connectionId + ", apiKey=[REDACTED]]"; }
    }
    private static final Set<String> PROTOCOLS = Set.of("openai-models", "anthropic-models", "openai-completions", "openai-responses", "anthropic-messages",
            "openai-image", "ark-image", "openai-video", "yuanai-video", "ark-video", "openai-transcription", "openai-speech");
    private final ModelConnectionMapper connections;
    private final ModelSecretVault vault;
    private final SecretResolver secrets;
    private final ModelCatalogHttpClient client;

    public ModelCatalogDiscoveryService(ModelConnectionMapper connections, ModelSecretVault vault,
            SecretResolver secrets, ModelCatalogHttpClient client) {
        this.connections = connections; this.vault = vault; this.secrets = secrets; this.client = client;
    }

    public ModelCatalogHttpClient.DiscoveryResult discover(AdminPrincipal admin, DiscoverInput input) {
        admin.require("models");
        if (input == null || input.protocol() == null || !PROTOCOLS.contains(input.protocol())) throw bad("请选择有效的模型接口协议");
        String url = ModelConnectionService.validateUrl(input.baseUrl());
        String key = input.apiKey() == null ? "" : input.apiKey().strip();
        if (input.connectionId() != null && input.connectionId() > 0) {
            var stored = connections.find(input.connectionId()).orElseThrow(BusinessException::notFound);
            if (!url.equals(ModelConnectionService.validateUrl(stored.baseUrl()))) {
                throw bad("现有服务连接只能向已保存的 URL 获取模型；使用其他地址时请新建连接并填写 API Key");
            }
            if (key.isEmpty()) {
                key = stored.secretCiphertext() != null && !stored.secretCiphertext().isBlank()
                        ? vault.decrypt(String.valueOf(stored.id()), stored.secretCiphertext())
                        : secrets.resolveLegacyModelKey(stored.apiKeyEnv()).orElseThrow(() -> bad("请填写该服务的 API Key 后获取模型"));
            }
        }
        if (key.isEmpty() || key.length() > 4096 || key.chars().anyMatch(c -> c <= 32 || c >= 127)) {
            throw bad("请填写有效的 API Key");
        }
        return client.discover(url, key, input.protocol());
    }

    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
