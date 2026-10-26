package com.vimix.modelcfg.service;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 供应商负责 URL 与加密凭据；名下模型独立保存协议、能力、价格与启停。 */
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
    private final AdminCatalogDeletionMapper work;

    public ModelConnectionService(ModelConnectionMapper mapper, ModelSecretVault vault, SecretResolver secrets,
            AdminAuthService audit, Clock clock, AdminCatalogDeletionMapper work) {
        this.mapper = mapper; this.vault = vault; this.secrets = secrets; this.audit = audit; this.clock = clock;
        this.work = work;
    }

    public List<ConnectionView> list(AdminPrincipal admin) {
        admin.require("models");
        return mapper.list().stream().map(this::view).toList();
    }

    @Transactional
    public ConnectionView save(AdminPrincipal admin, ConnectionInput input) {
        admin.require("models");
        if (input == null || input.id() < 0) throw bad("供应商无效");
        String name = input.displayName() == null ? "" : input.displayName().strip();
        if (name.isEmpty() || name.length() > 64) throw bad("请填写 1—64 个字的供应商名称");
        String url = validateUrl(input.baseUrl());
        String key = input.apiKey() == null ? "" : input.apiKey().strip();
        if (key.length() > 4096 || key.chars().anyMatch(c -> c <= 32 || c >= 127)) throw bad("API Key 格式无效");
        String reason = reason(input.reason());
        Instant now = clock.instant();
        long id = input.id();
        ConnectionRow previous = id == 0 ? null : mapper.lock(id).orElseThrow(BusinessException::notFound);
        if (previous == null && key.isEmpty()) throw bad("新增供应商时请填写 API Key");
        boolean urlChanged = previous != null && !url.equals(validateUrl(previous.baseUrl()));
        if (urlChanged && key.isEmpty()) throw bad("更换供应商 URL 时请重新填写该地址的 API Key");
        boolean keyChanged = !key.isEmpty() && (previous == null || !sameKey(previous, key));
        if (previous != null) {
            List<Long> linked = mapper.lockModels(id);
            if (urlChanged && !ModelCatalogService.isLocalSpeechUrl(url) && mapper.zeroPriceModelCount(id, now) > 0) {
                throw bad("该供应商包含零积分本机配音，请先配置正数价格，再改为非本机服务地址");
            }
            if (urlChanged || keyChanged) {
                for (long model : linked) requireRouteChangeAllowed(model);
            }
            if (!urlChanged && !keyChanged && Objects.equals(name, previous.displayName())) return view(previous);
        }
        if (id == 0) {
            GeneratedId generated = new GeneratedId();
            mapper.insert(generated, name, url, now);
            id = generated.value();
        }
        String cipher = previous == null ? null : previous.secretCiphertext();
        String env = previous == null ? null : previous.apiKeyEnv();
        if (keyChanged) {
            cipher = vault.encrypt(String.valueOf(id), key, mapper.storedSecrets() > 0);
            env = null;
        }
        mapper.update(id, name, url, env, cipher, now);
        mapper.refreshModels(id, name, url, env, now);
        audit.audit(admin.adminId(), "MODEL_CONNECTION_SAVE", "model_connection", String.valueOf(id), reason,
                keyChanged ? "供应商信息及凭据已更新" : "供应商信息更新，保留现有凭据");
        return view(mapper.find(id).orElseThrow());
    }

    @Transactional
    public void delete(AdminPrincipal admin, long id, String reason) {
        admin.require("models");
        String checkedReason = reason(reason);
        mapper.lock(id).orElseThrow(BusinessException::notFound);
        long count = mapper.modelCount(id);
        if (count > 0) throw new BusinessException(ErrorCode.CONFLICT, "该供应商仍有 " + count + " 个模型，请先删除名下模型后再删除供应商");
        mapper.delete(id);
        audit.audit(admin.adminId(), "MODEL_CONNECTION_DELETE", "model_connection", String.valueOf(id), checkedReason, null);
    }

    /** 保存模型时只带入连接字段，不复制其他模型的 ID、协议、能力或价格。 */
    public ModelRow bind(ModelRow m) {
        if (m.connectionId() == null) return m; // 兼容已有开发模拟与环境变量接入。
        return bind(m, m.connectionId());
    }

    public ModelRow bind(ModelRow m, long connectionId) {
        if (m.isDev()) throw bad("开发模拟模型不能使用真实供应商");
        ConnectionRow c = mapper.share(connectionId).orElseThrow(() -> bad("请选择有效的供应商"));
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

    private void requireRouteChangeAllowed(long modelId) {
        if (work.modelHasActiveWork(modelId)) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "该供应商仍有正在执行的任务，请待任务结束后修改 URL 或 API Key");
        }
        if (work.modelHasRecoverableUnknownWork(modelId)) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "该供应商有需要按原任务号核实的媒体结果，请完成核实后修改 URL 或 API Key");
        }
        if (work.modelHasUnconfirmedAgentWork(modelId)) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "该供应商的原 Agent 单元超时后尚未确认结束，请确认原单元结束后修改 URL 或 API Key");
        }
    }

    /** 同一 Key 的重复输入不重加密、不改变版本，也不误拦截正在运行的任务。 */
    boolean sameKey(ConnectionRow stored, String supplied) {
        try {
            String previous = stored.secretCiphertext() != null && !stored.secretCiphertext().isBlank()
                    ? vault.decrypt(String.valueOf(stored.id()), stored.secretCiphertext())
                    : secrets.resolveLegacyModelKey(stored.apiKeyEnv()).orElse(null);
            return previous != null && MessageDigest.isEqual(previous.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
        } catch (BusinessException ex) {
            return false;
        }
    }

    private static String reason(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.length() > 500) throw bad("请填写 1—500 个字的修改原因");
        return value;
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
