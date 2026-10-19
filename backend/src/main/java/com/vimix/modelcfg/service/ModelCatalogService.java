package com.vimix.modelcfg.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模型目录、价格版本与“用户偏好／管理员默认”解析。提交时固定实际模型与价格快照；
 * 偏好失效时明确返回 MODEL_UNAVAILABLE 并附可用默认，不静默替换。
 */
@Service
public class ModelCatalogService {

    public record ModelOption(long id, String code, String displayName, String kind, boolean acceptsImages,
            List<String> reasoningEfforts, Integer contextWindow, Integer maxOutputTokens, List<String> inputTypes,
            Integer maxDurationSeconds, boolean supportsCancel, boolean isDefault, boolean isDev, Long priceVersionId,
            BigDecimal rateUncachedInput, BigDecimal rateOutput, BigDecimal rateCacheRead, BigDecimal rateCacheWrite,
            Long unitPriceMicro, boolean priceReady) {
    }

    /** source: PREFERENCE / DEFAULT / EXPLICIT */
    public record Resolved(ModelRow model, PriceRow price, String source) {
    }

    private final ModelMapper mapper;
    private final VimixProperties properties;
    private final Clock clock;

    public ModelCatalogService(ModelMapper mapper, VimixProperties properties, Clock clock) {
        this.mapper = mapper;
        this.properties = properties;
        this.clock = clock;
    }

    public ModelRow model(long id) {
        return mapper.find(id).orElseThrow(BusinessException::notFound);
    }

    public PriceRow price(long priceVersionId) {
        return mapper.price(priceVersionId).orElseThrow(BusinessException::notFound);
    }

    /** 由计费授权事务调用：报价生成后可能发生删除，写授权前必须重新锁定并核对。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForAuthorization(long modelId, long priceId) {
        ModelRow model = mapper.lock(modelId).filter(m -> m.enabled() && visible(m))
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTHORIZATION_CHANGED, "模型已变化，请重新选择并确认"));
        mapper.lockPrice(priceId).filter(p -> p.modelConfigId() == model.id() && p.enabled())
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTHORIZATION_CHANGED, "模型价格已变化，请重新确认"));
    }

    /** 由重复任务配置事务调用，不允许保存已删除或类型不符的模型。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSelection(long modelId, Kind kind) {
        mapper.lock(modelId).filter(m -> m.enabled() && m.kind().equals(kind.name()) && visible(m))
                .orElseThrow(() -> new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "所选模型不可用，请重新选择"));
    }

    public List<ModelOption> options(Kind kind) {
        return mapper.list(kind.name(), true).stream().filter(this::visible).map(this::toOption).toList();
    }

    public Map<String, PreferenceRow> preferences(long userId) {
        return mapper.preferences(userId).stream().collect(Collectors.toMap(PreferenceRow::kind, Function.identity()));
    }

    public Optional<ModelOption> defaultOption(Kind kind) {
        return mapper.findDefault(kind.name()).filter(this::visible).map(this::toOption);
    }

    /** 解析一次提交使用的模型；explicitModelId 为空时按偏好、再按管理员默认。 */
    public Resolved resolve(long userId, Kind kind, Long explicitModelId) {
        if (explicitModelId != null) {
            ModelRow model = mapper.find(explicitModelId).filter(m -> m.kind().equals(kind.name()))
                    .orElseThrow(() -> unavailable(kind, "所选模型不存在"));
            return new Resolved(requireUsable(model, kind), requirePrice(model, kind), "EXPLICIT");
        }
        PreferenceRow pref = preferences(userId).get(kind.name());
        if (pref != null && pref.modelConfigId() != null) {
            ModelRow model = mapper.find(pref.modelConfigId()).orElse(null);
            if (model == null || !model.enabled() || !visible(model)) {
                throw unavailable(kind, "当前模型不可用，可使用管理员默认");
            }
            return new Resolved(model, requirePrice(model, kind), "PREFERENCE");
        }
        ModelRow model = mapper.findDefault(kind.name()).filter(this::visible)
                .orElseThrow(() -> new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "管理员尚未配置可用的默认模型"));
        return new Resolved(model, requirePrice(model, kind), "DEFAULT");
    }

    public ModelOption toOption(ModelRow model) {
        Optional<PriceRow> price = mapper.currentPrice(model.id(), clock.instant());
        boolean ready = price.map(p -> "TEXT".equals(model.kind()) ? p.textReady() : p.mediaReady()).orElse(false);
        return new ModelOption(model.id(), model.code(), model.displayName(), model.kind(), model.acceptsImages(),
                model.efforts(), model.contextWindow(), model.maxOutputTokens(), model.inputs(),
                model.maxDurationSeconds(), model.supportsCancel(), model.isDefault(), model.isDev(),
                price.map(PriceRow::id).orElse(null),
                price.map(PriceRow::rateUncachedInput).orElse(null), price.map(PriceRow::rateOutput).orElse(null),
                price.map(PriceRow::rateCacheRead).orElse(null), price.map(PriceRow::rateCacheWrite).orElse(null),
                price.map(PriceRow::unitPriceMicro).orElse(null), ready);
    }

    /** 开发模拟模型只在 local 环境可见。 */
    public boolean visible(ModelRow model) {
        return !model.isDev() || properties.isLocal();
    }

    private ModelRow requireUsable(ModelRow model, Kind kind) {
        if (!model.enabled() || !visible(model)) {
            throw unavailable(kind, "当前模型不可用，可使用管理员默认");
        }
        return model;
    }

    private PriceRow requirePrice(ModelRow model, Kind kind) {
        PriceRow price = mapper.currentPrice(model.id(), clock.instant())
                .orElseThrow(() -> new BusinessException(ErrorCode.PRICE_NOT_READY));
        boolean ready = kind == Kind.TEXT ? price.textReady() : price.mediaReady();
        if (!ready) {
            throw new BusinessException(ErrorCode.PRICE_NOT_READY);
        }
        return price;
    }

    private BusinessException unavailable(Kind kind, String message) {
        return new BusinessException(ErrorCode.MODEL_UNAVAILABLE, message, defaultOption(kind).orElse(null));
    }
}
