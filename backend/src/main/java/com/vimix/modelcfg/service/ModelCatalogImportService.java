package com.vimix.modelcfg.service;

import com.vimix.admin.service.AdminModelService;
import com.vimix.admin.service.AdminModelService.ModelView;
import com.vimix.admin.service.AdminModelService.PriceInput;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelCatalogImportMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionView;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 勾选模型共享连接，能力、价格与启停逐项配置，在同一事务中提交。 */
@Service
public class ModelCatalogImportService {
    public record ImportInput(ConnectionInput connection, List<ModelRow> models, String reason, List<ImportPrice> prices,
            boolean createOnly) {
        public ImportInput(ConnectionInput connection, List<ModelRow> models, String reason, List<ImportPrice> prices) {
            this(connection, models, reason, prices, false);
        }
        public ImportInput(ConnectionInput connection, List<ModelRow> models, String reason) {
            this(connection, models, reason, List.of(), false);
        }
    }
    public record ImportPrice(String modelId, String kind, String protocol, PriceInput price) { }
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
    private final Clock clock;

    public ModelCatalogImportService(ModelConnectionService connections, ModelConnectionMapper connectionMapper,
            ModelCatalogImportMapper imports, ModelMapper models, AdminModelService adminModels,
            ModelSecretVault vault, SecretResolver secrets, Clock clock) {
        this.connections = connections; this.connectionMapper = connectionMapper;
        this.imports = imports; this.models = models; this.adminModels = adminModels;
        this.vault = vault; this.secrets = secrets; this.clock = clock;
    }

    @Transactional
    public ImportResult importModels(AdminPrincipal admin, ImportInput input) {
        admin.require("models");
        if (input == null || input.connection() == null || input.models() == null
                || input.models().isEmpty() || input.models().size() > 200) throw bad("请选择 1—200 个要保存的模型");
        if (input.reason() == null || input.reason().isBlank() || input.reason().length() > 500) throw bad("请填写修改原因，最多 500 个字");
        var seen = new HashSet<Identity>();
        for (ModelRow row : input.models()) {
            if (row == null || row.modelId() == null || row.modelId().isBlank() || row.modelId().length() > 200
                    || row.modelId().chars().anyMatch(Character::isISOControl) || row.kind() == null || row.protocol() == null) {
                throw bad("请为每个勾选模型填写有效的模型 ID、用途和协议");
            }
            if (!seen.add(new Identity(row.modelId(), row.kind(), row.protocol()))) throw bad("勾选模型中存在重复的模型 ID、用途和协议");
        }
        Map<Identity, PriceInput> prices = selectedPrices(input.prices(), seen);
        ConnectionView connection = resolveConnection(admin, input.connection(), input.reason());
        // 新建连接同样持有锁；导入会复用现有模型，避免重复点击造成重复配置。
        connectionMapper.lock(connection.id()).orElseThrow(BusinessException::notFound);
        List<ModelView> result = new ArrayList<>();
        int created = 0, enabled = 0, existing = 0;
        for (ModelRow row : input.models()) {
            Long previous = imports.findExisting(connection.id(), row.modelId(), row.kind(), row.protocol()).orElse(null);
            if (previous != null && input.createOnly()) {
                throw new BusinessException(ErrorCode.CONFLICT, "该模型已添加，请刷新模型列表后编辑");
            }
            ModelView saved;
            if (previous != null) {
                var stored = models.lockForUpdate(previous).orElseThrow(BusinessException::notFound);
                // 已存在身份只变更明确传入的价格与启停，能力调整仍走单项编辑。
                saved = new ModelView(stored, models.prices(previous));
                existing++;
            } else {
                saved = adminModels.save(admin, disabledModel(row, connection.id()), input.reason());
                created++;
            }
            long id = saved.model().id();
            PriceInput price = prices.get(new Identity(row.modelId(), row.kind(), row.protocol()));
            PriceRow current = models.currentPrice(id, clock.instant()).orElse(null);
            if (price != null && !"TEXT".equals(row.kind()) && unitMicro(price) == 0
                    && !ModelCatalogService.isFreeLocalSpeech(saved.model(), 0L, connection.baseUrl())) {
                throw bad("只有本机口播配音可设为 0 积分");
            }
            if (price != null && !samePrice(current, row.kind(), price)) {
                saved = adminModels.addPrice(admin, id, withReason(price, input.reason()));
                current = models.currentPrice(id, clock.instant()).orElse(null);
            }
            if (row.enabled() && (current == null || ("TEXT".equals(saved.model().kind())
                    ? !current.textReady() : !current.mediaReady()
                    && !ModelCatalogService.isFreeLocalSpeech(saved.model(), current.unitPriceMicro(), connection.baseUrl())))) {
                throw bad("模型 " + row.modelId() + " 尚未配置有效价格，请配置价格后启用，或先停用保存");
            }
            if (saved.model().enabled() != row.enabled()) {
                saved = adminModels.setEnabled(admin, id, row.enabled(), input.reason());
                if (row.enabled()) enabled++;
            }
            result.add(saved);
        }
        var current = new ConnectionView(connection.id(), connection.displayName(), connection.baseUrl(), connection.hasApiKey(),
                connectionMapper.modelCount(connection.id()), connection.updatedAt());
        return new ImportResult(current, List.copyOf(result), created, enabled, existing);
    }

    /** 未改变连接时仅持有锁，不刷新模型版本，保留未选模型的报价与转写缓存。 */
    private ConnectionView resolveConnection(AdminPrincipal admin, ConnectionInput input, String reason) {
        if (input.id() < 0) throw bad("供应商无效");
        if (input.id() > 0) {
            ConnectionRow stored = connectionMapper.lock(input.id()).orElseThrow(BusinessException::notFound);
            String name = input.displayName() == null ? "" : input.displayName().strip();
            String url = input.baseUrl() == null ? "" : input.baseUrl().strip();
            String key = input.apiKey() == null ? "" : input.apiKey().strip();
            if (!name.isEmpty() && !stored.displayName().equals(name)
                    || !url.isEmpty() && !ModelConnectionService.validateUrl(url).equals(ModelConnectionService.validateUrl(stored.baseUrl()))
                    || !key.isEmpty() && !sameKey(stored, key)) {
                throw bad("添加模型不能修改供应商名称、URL 或 API Key，请先在供应商管理中修改");
            }
            boolean configured = stored.secretCiphertext() != null && !stored.secretCiphertext().isBlank()
                    || secrets.isLegacyKeyConfigured(stored.apiKeyEnv());
            return new ConnectionView(stored.id(), stored.displayName(), stored.baseUrl(), configured,
                    connectionMapper.modelCount(stored.id()), stored.updatedAt());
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

    private static ModelRow disabledModel(ModelRow row, long connectionId) {
        String code = row.code() == null || row.code().isBlank() ? code(connectionId, row) : row.code();
        return new ModelRow(0, code, row.displayName(), row.kind(), row.protocol(), null, null, null, row.modelId(),
                row.acceptsImages(), row.reasoningEfforts(), row.contextWindow(), row.maxOutputTokens(), row.inputTypes(),
                row.maxDurationSeconds(), row.supportsCancel(), row.usageMappingVersion(), false, false, false, null, connectionId);
    }

    private static Map<Identity, PriceInput> selectedPrices(List<ImportPrice> inputs, Set<Identity> selected) {
        Map<Identity, PriceInput> result = new HashMap<>();
        if (inputs == null) return result;
        if (inputs.size() > selected.size()) throw bad("价格配置只能包含已勾选模型，且每个模型只配置一次");
        for (ImportPrice input : inputs) {
            if (input == null || input.modelId() == null || input.kind() == null || input.protocol() == null
                    || input.price() == null) throw bad("请填写完整的模型价格配置");
            Identity identity = new Identity(input.modelId(), input.kind(), input.protocol());
            if (!selected.contains(identity)) throw bad("价格配置的模型 ID、用途和协议必须与已勾选模型一致");
            if (result.putIfAbsent(identity, input.price()) != null) throw bad("同一模型不能重复配置价格");
            validatePrice(input.kind(), input.price());
        }
        return result;
    }

    private static void validatePrice(String kind, PriceInput price) {
        if (price.reason() != null && price.reason().length() > 500) throw bad("价格修改原因最多 500 个字");
        if ("TEXT".equals(kind)) {
            for (BigDecimal rate : new BigDecimal[] { price.rateUncachedInput(), price.rateOutput(),
                    price.rateCacheRead(), price.rateCacheWrite() }) {
                if (rate == null || rate.signum() < 0 || rate.scale() > 12 || rate.precision() - rate.scale() > 26) {
                    throw bad("文本模型需填写四档非负费率，最多 12 位小数");
                }
            }
        } else {
            long unit = unitMicro(price);
            if (unit == 0 && !"SPEECH".equals(kind)) throw bad("只有本机口播配音可设为 0 积分");
        }
    }

    private static long unitMicro(PriceInput price) {
        BigDecimal points = price.unitPricePointsDecimal() != null ? price.unitPricePointsDecimal()
                : price.unitPricePoints() == null ? null : BigDecimal.valueOf(price.unitPricePoints());
        // 此处只校验数值；实际供应商地址在 AdminModelService.addPrice 绑定后校验。
        if (points == null || points.signum() < 0) throw bad("每成功单位固定积分需为非负数");
        try { return points.movePointRight(6).longValueExact(); }
        catch (ArithmeticException ex) { throw bad("固定积分最多 6 位小数，且不能超出支持范围"); }
    }

    private static boolean samePrice(PriceRow current, String kind, PriceInput input) {
        if (current == null) return false;
        if (!"TEXT".equals(kind)) return Objects.equals(current.unitPriceMicro(), unitMicro(input));
        return sameDecimal(current.rateUncachedInput(), input.rateUncachedInput())
                && sameDecimal(current.rateOutput(), input.rateOutput())
                && sameDecimal(current.rateCacheRead(), input.rateCacheRead())
                && sameDecimal(current.rateCacheWrite(), input.rateCacheWrite());
    }

    private static boolean sameDecimal(BigDecimal left, BigDecimal right) {
        return left != null && right != null && left.compareTo(right) == 0;
    }

    private static PriceInput withReason(PriceInput input, String reason) {
        return new PriceInput(input.rateUncachedInput(), input.rateOutput(), input.rateCacheRead(), input.rateCacheWrite(),
                input.unitPricePoints(), input.unitPricePointsDecimal(),
                input.reason() == null || input.reason().isBlank() ? reason : input.reason());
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
