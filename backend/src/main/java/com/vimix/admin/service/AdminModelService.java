package com.vimix.admin.service;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.service.ModelConnectionService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模型路由、启停与价格版本。三文本协议走 SDK 原生 provider；图片／视频按适配器代码逐个接入。
 * 新价格只影响此后的提交。新模型通过服务连接共享 URL 与凭据。
 */
@Service
public class AdminModelService {

    public static final Set<String> TEXT_PROTOCOLS = Set.of("openai-completions", "openai-responses", "anthropic-messages");

    public record ModelView(ModelRow model, List<PriceRow> prices) {
    }

    public record PriceInput(BigDecimal rateUncachedInput, BigDecimal rateOutput, BigDecimal rateCacheRead,
            BigDecimal rateCacheWrite, Long unitPricePoints, BigDecimal unitPricePointsDecimal, String reason) {
    }

    private final ModelMapper mapper;
    private final AdminAuthService audit;
    private final Clock clock;
    private final ModelConnectionService connections;

    public AdminModelService(ModelMapper mapper, AdminAuthService audit, Clock clock, ModelConnectionService connections) {
        this.mapper = mapper;
        this.audit = audit;
        this.clock = clock;
        this.connections = connections;
    }

    public List<ModelView> list(AdminPrincipal admin) {
        admin.require("models");
        return mapper.list(null, false).stream().map(m -> new ModelView(m, mapper.prices(m.id()))).toList();
    }

    @Transactional
    public ModelView save(AdminPrincipal admin, ModelRow input, String reason) {
        return save(admin, input, reason, null);
    }

    /** 模型只维护自身配置；供应商凭据统一由供应商入口管理。 */
    @Transactional
    public ModelView save(AdminPrincipal admin, ModelRow input, String reason, ConnectionInput connection) {
        admin.require("models");
        if (input == null || input.id() < 0) throw new BusinessException(ErrorCode.BAD_REQUEST, "模型配置无效");
        if (connection != null) throw new BusinessException(ErrorCode.BAD_REQUEST,
                "请在供应商管理中修改 URL 和 API Key，模型配置不能新建或修改供应商");
        validate(input);
        ModelRow previous = input.id() == 0 ? null : mapper.find(input.id()).orElseThrow(BusinessException::notFound);
        if (previous != null) requireSameOwner(previous, input);
        else if (!input.isDev() && input.connectionId() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先新增供应商，再为供应商添加模型");
        }
        // 与供应商更新和导入保持同一锁顺序：供应商共享锁，再模型写锁。
        input = connections.bind(input);
        Instant now = clock.instant();
        long id;
        if (input.id() == 0) {
            if (mapper.findByCode(input.code()).isPresent()) {
                throw new BusinessException(ErrorCode.CONFLICT, "模型代码已存在");
            }
            GeneratedId key = new GeneratedId();
            mapper.insert(key, input, now);
            id = key.value();
        } else {
            requireSameOwner(mapper.lockForUpdate(input.id()).orElseThrow(BusinessException::notFound), input);
            requireValidZeroPrice(input);
            mapper.update(input, now);
            id = input.id();
        }
        audit.audit(admin.adminId(), "MODEL_SAVE", "model", String.valueOf(id), reason, input.code() + " " + input.protocol());
        return new ModelView(mapper.find(id).orElseThrow(), mapper.prices(id));
    }

    private static void requireSameOwner(ModelRow previous, ModelRow input) {
        if (!Objects.equals(previous.connectionId(), input.connectionId()) || !Objects.equals(previous.kind(), input.kind())
                || previous.isDev() != input.isDev()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "既有模型的所属供应商、类型和开发状态不能修改，请在相应供应商和类型下另行添加模型");
        }
    }

    private void requireValidZeroPrice(ModelRow bound) {
        var price = mapper.currentPrice(bound.id(), clock.instant()).orElse(null);
        if (price != null && price.unitPriceMicro() != null && price.unitPriceMicro() == 0
                && !ModelCatalogService.isFreeLocalSpeech(bound, price.unitPriceMicro())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "零积分配音仅适用于本机服务，请先配置有效价格再修改模型");
        }
    }

    @Transactional
    public ModelView setEnabled(AdminPrincipal admin, long id, boolean enabled, String reason) {
        admin.require("models");
        ModelRow bound = connections.bind(mapper.find(id).orElseThrow(BusinessException::notFound));
        bound = connections.bind(mapper.lockForUpdate(id).orElseThrow(BusinessException::notFound));
        if (enabled) requireValidZeroPrice(bound);
        mapper.setEnabled(id, enabled, clock.instant());
        audit.audit(admin.adminId(), "MODEL_ENABLE", "model", String.valueOf(id), reason, String.valueOf(enabled));
        return new ModelView(mapper.find(id).orElseThrow(), mapper.prices(id));
    }

    @Transactional
    public ModelView addPrice(AdminPrincipal admin, long modelId, PriceInput in) {
        admin.require("models");
        // 先锁实际供应商，再锁模型，和供应商修改的顺序一致。
        ModelRow model = connections.bind(mapper.find(modelId).orElseThrow(BusinessException::notFound));
        model = connections.bind(mapper.lockForUpdate(modelId).orElseThrow(BusinessException::notFound));
        Long unitMicro = null;
        if ("TEXT".equals(model.kind())) {
            for (BigDecimal rate : List.of(nz(in.rateUncachedInput()), nz(in.rateOutput()), nz(in.rateCacheRead()),
                    nz(in.rateCacheWrite()))) {
                if (rate.signum() < 0 || rate.scale() > 12) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "费率需为非负数，最多 12 位小数");
                }
            }
        } else {
            BigDecimal points = in.unitPricePointsDecimal() != null ? in.unitPricePointsDecimal()
                    : in.unitPricePoints() == null ? null : BigDecimal.valueOf(in.unitPricePoints());
            if (points == null || points.signum() < 0
                    || points.signum() == 0 && !ModelCatalogService.isFreeLocalSpeech(model, 0L)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "每成功单位固定积分需为正数，只有本机口播配音可设为 0");
            }
            unitMicro = points.movePointRight(6).setScale(0, java.math.RoundingMode.UNNECESSARY).longValueExact();
        }
        int version = mapper.maxPriceVersion(modelId) + 1;
        // DATETIME(3) 会将更高精度的小数向上舍入；先截断，保证刚发布的价格在同一时刻即可查询生效。
        Instant now = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        mapper.insertPrice(new PriceRow(0, modelId, version, "TEXT".equals(model.kind()) ? in.rateUncachedInput() : null,
                "TEXT".equals(model.kind()) ? in.rateOutput() : null, "TEXT".equals(model.kind()) ? in.rateCacheRead() : null,
                "TEXT".equals(model.kind()) ? in.rateCacheWrite() : null, unitMicro, null, now, true, now),
                admin.adminId(), now);
        audit.audit(admin.adminId(), "MODEL_PRICE", "model", String.valueOf(modelId), in.reason(), "price v" + version);
        return new ModelView(mapper.find(modelId).orElseThrow(), mapper.prices(modelId));
    }

    private static void validate(ModelRow m) {
        if (m.displayName() == null || m.displayName().isBlank() || m.displayName().length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写模型名称，最多 64 个字");
        }
        if (m.modelId() == null || m.modelId().isBlank() || m.modelId().length() > 200) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写服务商提供的模型 ID，最多 200 个字符");
        }
        if (m.code() == null || !m.code().matches("^[a-z0-9][a-z0-9._-]{1,63}$")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型代码需为小写字母、数字、点、下划线或连字符");
        }
        if (!Set.of("TEXT", "IMAGE", "VIDEO", "TRANSCRIPTION", "SPEECH").contains(m.kind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型类型无效");
        }
        if ("TEXT".equals(m.kind()) && !TEXT_PROTOCOLS.contains(m.protocol())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文本模型协议需为三种 SDK 原生协议之一");
        }
        if ("IMAGE".equals(m.kind()) && !Set.of("openai-image", "ark-image", "dev-image").contains(m.protocol())
                || "VIDEO".equals(m.kind()) && !Set.of("openai-video", "yuanai-video", "ark-video", "dev-video").contains(m.protocol())
                || "TRANSCRIPTION".equals(m.kind()) && !"openai-transcription".equals(m.protocol())
                || "SPEECH".equals(m.kind()) && (!"openai-speech".equals(m.protocol()) || m.isDev())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型类型与接口协议不匹配");
        }
        if ("yuanai-video".equals(m.protocol()) && (m.isDev() || m.maxDurationSeconds() == null
                || m.maxDurationSeconds() < 1 || m.maxDurationSeconds() > 6 || m.supportsCancel()
                || m.inputs().isEmpty() || m.inputs().stream().anyMatch(value -> !Set.of("text", "image").contains(value)))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "该视频接口仅支持文字和首帧图片输入，时长上限需为 1—6 秒，不支持取消或视频输入");
        }
        if ("TRANSCRIPTION".equals(m.kind()) && (m.isDev() || m.maxDurationSeconds() != null
                && (m.maxDurationSeconds() < 1 || m.maxDurationSeconds() > 900))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "转写模型最长时长需为 1—900 秒，不支持开发模拟");
        }
        if ("TEXT".equals(m.kind()) && (m.contextWindow() == null || m.contextWindow() < 512 || m.contextWindow() > 10_000_000
                || m.maxOutputTokens() == null || m.maxOutputTokens() < 64 || m.maxOutputTokens() > 1_000_000
                || m.maxOutputTokens() > m.contextWindow())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写有效的上下文窗口及最大输出 Token，最大输出不能超过上下文窗口");
        }
        if (m.apiKeyEnv() != null && !m.apiKeyEnv().isBlank() && !m.apiKeyEnv().matches("^[A-Za-z_][A-Za-z0-9_]*$")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密钥只填写环境变量名");
        }
        if (!m.isDev() && m.connectionId() == null && (m.baseUrl() == null || !m.baseUrl().startsWith("https://"))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非开发模型的服务地址需为 https");
        }
    }

    private static BigDecimal nz(BigDecimal value) {
        if (value == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文本模型需填写四档费率（可为 0）");
        }
        return value;
    }
}
