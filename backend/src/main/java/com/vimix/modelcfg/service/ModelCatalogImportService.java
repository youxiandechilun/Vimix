package com.vimix.modelcfg.service;

import com.vimix.admin.service.AdminModelService;
import com.vimix.admin.service.AdminModelService.ModelView;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelCatalogImportMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 勾选的模型与共享连接整体提交；只启用被勾选项，价格由原有价格发布流程配置。 */
@Service
public class ModelCatalogImportService {
    public record ImportInput(ConnectionInput connection, List<ModelRow> models, String reason) { }
    public record ImportResult(ConnectionView connection, List<ModelView> models, int createdCount,
            int enabledCount, int existingCount) { }
    private record Identity(String modelId, String kind, String protocol) { }
    private final ModelConnectionService connections;
    private final ModelConnectionMapper connectionMapper;
    private final ModelCatalogImportMapper imports;
    private final ModelMapper models;
    private final AdminModelService adminModels;
    private final ModelSecretVault vault;
    private final SecretResolver secrets;

    public ModelCatalogImportService(ModelConnectionService connections, ModelConnectionMapper connectionMapper,
            ModelCatalogImportMapper imports, ModelMapper models, AdminModelService adminModels,
            ModelSecretVault vault, SecretResolver secrets) {
        this.connections = connections; this.connectionMapper = connectionMapper;
        this.imports = imports; this.models = models; this.adminModels = adminModels;
        this.vault = vault; this.secrets = secrets;
    }

    @Transactional
    public ImportResult importModels(AdminPrincipal admin, ImportInput input) {
        admin.require("models");
        if (input == null || input.connection() == null || input.models() == null
                || input.models().isEmpty() || input.models().size() > 200) throw bad("请选择 1—200 个要启用的模型");
        if (input.reason() == null || input.reason().isBlank() || input.reason().length() > 500) throw bad("请填写修改原因，最多 500 个字");
        var seen = new HashSet<Identity>();
        for (ModelRow row : input.models()) {
            if (row == null || row.modelId() == null || row.modelId().isBlank() || row.modelId().length() > 200
                    || row.modelId().chars().anyMatch(Character::isISOControl) || row.kind() == null || row.protocol() == null) {
                throw bad("请为每个勾选模型填写有效的模型 ID、用途和协议");
            }
            if (!seen.add(new Identity(row.modelId(), row.kind(), row.protocol()))) throw bad("勾选模型中存在重复的模型 ID、用途和协议");
        }
        ConnectionView connection = resolveConnection(admin, input.connection(), input.reason());
        // 新建连接同样持有锁；导入会复用现有模型，避免重复点击造成重复配置。
        connectionMapper.lock(connection.id()).orElseThrow(BusinessException::notFound);
        List<ModelView> result = new ArrayList<>();
        int created = 0, enabled = 0, existing = 0;
        for (ModelRow row : input.models()) {
            Long previous = imports.findExisting(connection.id(), row.modelId(), row.kind(), row.protocol()).orElse(null);
            if (previous != null) {
                var stored = models.lockForUpdate(previous).orElseThrow(BusinessException::notFound);
                if (stored.enabled()) result.add(new ModelView(stored, models.prices(previous)));
                else { result.add(adminModels.setEnabled(admin, previous, true, input.reason())); enabled++; }
                existing++;
            } else {
                result.add(adminModels.save(admin, enabledModel(row, connection.id()), input.reason()));
                created++;
            }
        }
        var current = new ConnectionView(connection.id(), connection.displayName(), connection.baseUrl(), connection.hasApiKey(),
                connectionMapper.modelCount(connection.id()), connection.updatedAt());
        return new ImportResult(current, List.copyOf(result), created, enabled, existing);
    }

    /** 未改变连接时仅持有锁，不刷新模型版本，保留未选模型的报价与转写缓存。 */
    private ConnectionView resolveConnection(AdminPrincipal admin, ConnectionInput input, String reason) {
        if (input.id() < 0) throw bad("服务连接无效");
        if (input.id() > 0) {
            ConnectionRow stored = connectionMapper.lock(input.id()).orElseThrow(BusinessException::notFound);
            if (!ModelConnectionService.validateUrl(input.baseUrl()).equals(ModelConnectionService.validateUrl(stored.baseUrl()))) {
                throw bad("批量导入不能修改已有服务地址，请选择原服务或新建连接");
            }
            String name = input.displayName() == null ? "" : input.displayName().strip();
            String key = input.apiKey() == null ? "" : input.apiKey().strip();
            if (stored.displayName().equals(name) && (key.isEmpty() || sameKey(stored, key))) {
                boolean configured = stored.secretCiphertext() != null && !stored.secretCiphertext().isBlank()
                        || secrets.isLegacyKeyConfigured(stored.apiKeyEnv());
                return new ConnectionView(stored.id(), stored.displayName(), stored.baseUrl(), configured,
                        connectionMapper.modelCount(stored.id()), stored.updatedAt());
            }
        }
        return connections.save(admin, new ConnectionInput(input.id(), input.displayName(), input.baseUrl(), input.apiKey(), reason));
    }

    private boolean sameKey(ConnectionRow stored, String supplied) {
        try {
            String previous = stored.secretCiphertext() != null && !stored.secretCiphertext().isBlank()
                    ? vault.decrypt(String.valueOf(stored.id()), stored.secretCiphertext())
                    : secrets.resolveLegacyModelKey(stored.apiKeyEnv()).orElse(null);
            return previous != null && MessageDigest.isEqual(previous.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
        } catch (BusinessException ex) {
            // 管理员已显式填写 Key 时，旧密文无法读取仍应走保存流程修复；加密错误由保存流程返回。
            return false;
        }
    }

    private static ModelRow enabledModel(ModelRow row, long connectionId) {
        String code = row.code() == null || row.code().isBlank() ? code(connectionId, row) : row.code();
        return new ModelRow(0, code, row.displayName(), row.kind(), row.protocol(), null, null, null, row.modelId(),
                row.acceptsImages(), row.reasoningEfforts(), row.contextWindow(), row.maxOutputTokens(), row.inputTypes(),
                row.maxDurationSeconds(), row.supportsCancel(), row.usageMappingVersion(), true, false, false, null, connectionId);
    }

    private static String code(long connectionId, ModelRow model) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((connectionId + "\n" + model.kind() + "\n"
                    + model.protocol() + "\n" + model.modelId()).getBytes(StandardCharsets.UTF_8));
            return "imp-" + HexFormat.of().formatHex(digest).substring(0, 60);
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable", ex); }
    }

    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
