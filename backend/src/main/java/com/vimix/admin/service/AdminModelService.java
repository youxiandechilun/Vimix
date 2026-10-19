package com.vimix.admin.service;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模型路由、启停、分类默认与价格版本。三文本协议走 SDK 原生 provider；图片／视频按适配器代码逐个接入。
 * 价格须附成本依据；新价格只影响此后的提交，运行中任务保留原价格快照。密钥只填环境变量名，不录入明文。
 */
@Service
public class AdminModelService {

    public static final Set<String> TEXT_PROTOCOLS = Set.of("openai-completions", "openai-responses", "anthropic-messages");

    public record ModelView(ModelRow model, List<PriceRow> prices) {
    }

    public record PriceInput(BigDecimal rateUncachedInput, BigDecimal rateOutput, BigDecimal rateCacheRead,
            BigDecimal rateCacheWrite, Long unitPricePoints, BigDecimal unitPricePointsDecimal, String costEvidence,
            String reason) {
    }

    private final ModelMapper mapper;
    private final AdminAuthService audit;
    private final Clock clock;

    public AdminModelService(ModelMapper mapper, AdminAuthService audit, Clock clock) {
        this.mapper = mapper;
        this.audit = audit;
        this.clock = clock;
    }

    public List<ModelView> list(AdminPrincipal admin) {
        admin.require("models");
        return mapper.list(null, false).stream().map(m -> new ModelView(m, mapper.prices(m.id()))).toList();
    }

    @Transactional
    public ModelView save(AdminPrincipal admin, ModelRow input, String reason) {
        admin.require("models");
        validate(input);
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
            mapper.lockForUpdate(input.id()).orElseThrow(BusinessException::notFound);
            mapper.update(input, now);
            id = input.id();
        }
        audit.audit(admin.adminId(), "MODEL_SAVE", "model", String.valueOf(id), reason, input.code() + " " + input.protocol());
        return new ModelView(mapper.find(id).orElseThrow(), mapper.prices(id));
    }

    @Transactional
    public ModelView setEnabled(AdminPrincipal admin, long id, boolean enabled, String reason) {
        admin.require("models");
        mapper.lockForUpdate(id).orElseThrow(BusinessException::notFound);
        mapper.setEnabled(id, enabled, clock.instant());
        audit.audit(admin.adminId(), "MODEL_ENABLE", "model", String.valueOf(id), reason, String.valueOf(enabled));
        return new ModelView(mapper.find(id).orElseThrow(), mapper.prices(id));
    }

    @Transactional
    public ModelView setDefault(AdminPrincipal admin, long id, String reason) {
        admin.require("models");
        ModelRow selected = mapper.find(id).orElseThrow(BusinessException::notFound);
        mapper.lockKind(selected.kind());
        ModelRow model = mapper.lockForUpdate(id).orElseThrow(BusinessException::notFound);
        if (!model.enabled()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先启用该模型再设为默认");
        }
        mapper.setDefault(model.kind(), id, clock.instant());
        audit.audit(admin.adminId(), "MODEL_DEFAULT", "model", String.valueOf(id), reason, model.kind());
        return new ModelView(mapper.find(id).orElseThrow(), mapper.prices(id));
    }

    @Transactional
    public ModelView addPrice(AdminPrincipal admin, long modelId, PriceInput in) {
        admin.require("models");
        ModelRow model = mapper.lockForUpdate(modelId).orElseThrow(BusinessException::notFound);
        if (in.costEvidence() == null || in.costEvidence().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写成本依据（真实成本测试记录）");
        }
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
            if (points == null || points.signum() <= 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "每成功单位固定积分需为正数");
            }
            unitMicro = points.movePointRight(6).setScale(0, java.math.RoundingMode.UNNECESSARY).longValueExact();
        }
        int version = mapper.maxPriceVersion(modelId) + 1;
        Instant now = clock.instant();
        mapper.insertPrice(new PriceRow(0, modelId, version, "TEXT".equals(model.kind()) ? in.rateUncachedInput() : null,
                "TEXT".equals(model.kind()) ? in.rateOutput() : null, "TEXT".equals(model.kind()) ? in.rateCacheRead() : null,
                "TEXT".equals(model.kind()) ? in.rateCacheWrite() : null, unitMicro, in.costEvidence(), now, true, now),
                admin.adminId(), now);
        audit.audit(admin.adminId(), "MODEL_PRICE", "model", String.valueOf(modelId), in.reason(), "price v" + version);
        return new ModelView(mapper.find(modelId).orElseThrow(), mapper.prices(modelId));
    }

    private static void validate(ModelRow m) {
        if (m.code() == null || !m.code().matches("^[a-z0-9][a-z0-9._-]{1,63}$")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型代码需为小写字母、数字、点、下划线或连字符");
        }
        if (!Set.of("TEXT", "IMAGE", "VIDEO").contains(m.kind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型类型无效");
        }
        if ("TEXT".equals(m.kind()) && !TEXT_PROTOCOLS.contains(m.protocol())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文本模型协议需为三种 SDK 原生协议之一");
        }
        if (m.apiKeyEnv() != null && !m.apiKeyEnv().isBlank() && !m.apiKeyEnv().matches("^[A-Za-z_][A-Za-z0-9_]*$")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密钥只填写环境变量名");
        }
        if (!m.isDev() && (m.baseUrl() == null || !m.baseUrl().startsWith("https://"))) {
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
