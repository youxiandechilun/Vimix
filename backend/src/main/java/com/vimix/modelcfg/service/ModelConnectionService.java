package com.vimix.modelcfg.service;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 服务连接负责 URL 与加密凭据；模型只引用连接，独立保存协议和能力。 */
@Service
public class ModelConnectionService {
    public record ConnectionView(long id, String displayName, String baseUrl, boolean hasApiKey,
            long modelCount, Instant updatedAt) { }

    public record ConnectionInput(long id, String displayName, String baseUrl, String apiKey, String reason) {
        @Override public String toString() { return "ConnectionInput[id=" + id + ", apiKey=[REDACTED]]"; }
    }

    private final ModelConnectionMapper mapper;
    private final ModelSecretVault vault;
    private final SecretResolver secrets;
    private final AdminAuthService audit;
    private final Clock clock;

    public ModelConnectionService(ModelConnectionMapper mapper, ModelSecretVault vault, SecretResolver secrets,
            AdminAuthService audit, Clock clock) {
        this.mapper = mapper; this.vault = vault; this.secrets = secrets; this.audit = audit; this.clock = clock;
    }

    public List<ConnectionView> list(AdminPrincipal admin) {
        admin.require("models");
        return mapper.list().stream().map(this::view).toList();
    }

    @Transactional
    public ConnectionView save(AdminPrincipal admin, ConnectionInput input) {
        admin.require("models");
        String name = input.displayName() == null ? "" : input.displayName().strip();
        if (name.isEmpty() || name.length() > 64) throw bad("请填写 1—64 个字的服务连接名称");
        String url = validateUrl(input.baseUrl());
        String key = input.apiKey() == null ? "" : input.apiKey().strip();
        if (key.length() > 4096 || key.chars().anyMatch(c -> c <= 32 || c >= 127)) throw bad("API Key 格式无效");
        if (input.reason() == null || input.reason().isBlank()) throw bad("请填写修改原因");
        Instant now = clock.instant();
        long id = input.id();
        ConnectionRow previous = id == 0 ? null : mapper.lock(id).orElseThrow(BusinessException::notFound);
        if (previous == null && key.isEmpty()) throw bad("新增服务连接时请填写 API Key");
        if (id == 0) {
            GeneratedId generated = new GeneratedId();
            mapper.insert(generated, name, url, now);
            id = generated.value();
        }
        String cipher = previous == null ? null : previous.secretCiphertext();
        String env = previous == null ? null : previous.apiKeyEnv();
        if (!key.isEmpty()) {
            cipher = vault.encrypt(String.valueOf(id), key, mapper.storedSecrets() > 0);
            env = null;
        }
        mapper.update(id, name, url, env, cipher, now);
        mapper.refreshModels(id, name, url, env, now);
        audit.audit(admin.adminId(), "MODEL_CONNECTION_SAVE", "model_connection", String.valueOf(id), input.reason(),
                key.isEmpty() ? "连接信息更新，保留现有凭据" : "连接信息及凭据已更新");
        return view(mapper.find(id).orElseThrow());
    }

    @Transactional
    public void delete(AdminPrincipal admin, long id, String reason) {
        admin.require("models");
        mapper.lock(id).orElseThrow(BusinessException::notFound);
        long count = mapper.modelCount(id);
        if (count > 0) throw new BusinessException(ErrorCode.CONFLICT, "该服务连接仍被 " + count + " 个模型使用，请先更换模型的服务连接");
        mapper.delete(id);
        audit.audit(admin.adminId(), "MODEL_CONNECTION_DELETE", "model_connection", String.valueOf(id), reason, null);
    }

    /** 保存模型时只带入连接字段，不复制其他模型的 ID、协议、能力或价格。 */
    public ModelRow bind(ModelRow m) {
        if (m.connectionId() == null) return m; // 兼容已有开发模拟与环境变量接入。
        return bind(m, m.connectionId());
    }

    public ModelRow bind(ModelRow m, long connectionId) {
        if (m.isDev()) throw bad("开发模拟模型不能使用真实服务连接");
        ConnectionRow c = mapper.share(connectionId).orElseThrow(() -> bad("请选择有效的服务连接"));
        return new ModelRow(m.id(), m.code(), m.displayName(), m.kind(), m.protocol(), c.displayName(), c.baseUrl(),
                c.apiKeyEnv(), m.modelId(), m.acceptsImages(), m.reasoningEfforts(), m.contextWindow(), m.maxOutputTokens(),
                m.inputTypes(), m.maxDurationSeconds(), m.supportsCancel(), m.usageMappingVersion(), m.enabled(),
                m.isDefault(), m.isDev(), m.updatedAt(), c.id());
    }

    private ConnectionView view(ConnectionRow c) {
        boolean configured = c.secretCiphertext() != null && !c.secretCiphertext().isBlank()
                || secrets.isLegacyKeyConfigured(c.apiKeyEnv());
        return new ConnectionView(c.id(), c.displayName(), c.baseUrl(), configured, mapper.modelCount(c.id()), c.updatedAt());
    }

    static String validateUrl(String raw) {
        String value = raw == null ? "" : raw.strip().replaceAll("/+$", "");
        try {
            URI uri = URI.create(value);
            boolean loopback = Set.of("localhost", "127.0.0.1", "::1", "[::1]").contains(uri.getHost());
            if (value.length() > 500 || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                    || uri.getFragment() != null || !("https".equals(uri.getScheme()) || loopback && "http".equals(uri.getScheme()))) {
                throw bad("请填写有效的 HTTPS 接口根地址，本机调试地址可使用 HTTP");
            }
            return value;
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw bad("请填写有效的服务 URL，例如 https://api.example.com/v1");
        }
    }

    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
