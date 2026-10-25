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
 * 模型目录、价格版本与用户选择解析。提交时固定实际模型与价格快照；
 * 未选择或选择失效时明确返回 MODEL_UNAVAILABLE，不替换用户选择。
 */
@Service
public class ModelCatalogService {

    public record ModelOption(long id, String code, String displayName, String kind, boolean acceptsImages,
            List<String> reasoningEfforts, Integer contextWindow, Integer maxOutputTokens, List<String> inputTypes,
            Integer maxDurationSeconds, boolean supportsCancel, boolean isDev, Long priceVersionId,
            BigDecimal rateUncachedInput, BigDecimal rateOutput, BigDecimal rateCacheRead, BigDecimal rateCacheWrite,
            Long unitPriceMicro, boolean priceReady) {
    }

    /** source: PREFERENCE / EXPLICIT */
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

    /** 只解析本次明确选择或用户已保存的选择。 */
    public Resolved resolve(long userId, Kind kind, Long explicitModelId) {
        PreferenceRow pref = explicitModelId == null ? preferences(userId).get(kind.name()) : null;
        Long selectedId = explicitModelId != null ? explicitModelId : pref == null ? null : pref.modelConfigId();
        if (selectedId == null) {
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, kind == Kind.TEXT
                    ? "请先选择文本模型" : "请先在设置中选择" + kindName(kind) + "默认模型");
        }
        ModelRow model = mapper.find(selectedId).filter(m -> m.kind().equals(kind.name()))
                .orElseThrow(() -> unavailable("所选模型已删除，请重新选择"));
        return new Resolved(requireUsable(model), requirePrice(model, kind),
                explicitModelId == null ? "PREFERENCE" : "EXPLICIT");
    }

    private static String kindName(Kind kind) {
        return switch (kind) {
            case TEXT -> "文本";
            case IMAGE -> "图片生成";
            case VIDEO -> "视频生成";
            case TRANSCRIPTION -> "语音转写";
            case SPEECH -> "口播配音";
        };
    }

    public ModelOption toOption(ModelRow model) {
        Optional<PriceRow> price = mapper.currentPrice(model.id(), clock.instant());
        boolean ready = price.map(p -> "TEXT".equals(model.kind()) ? p.textReady() : p.mediaReady()).orElse(false);
        return new ModelOption(model.id(), model.code(), model.displayName(), model.kind(), model.acceptsImages(),
                model.efforts(), model.contextWindow(), model.maxOutputTokens(), model.inputs(),
                model.maxDurationSeconds(), model.supportsCancel(), model.isDev(),
                price.map(PriceRow::id).orElse(null),
                price.map(PriceRow::rateUncachedInput).orElse(null), price.map(PriceRow::rateOutput).orElse(null),
                price.map(PriceRow::rateCacheRead).orElse(null), price.map(PriceRow::rateCacheWrite).orElse(null),
                price.map(PriceRow::unitPriceMicro).orElse(null), ready);
    }

    /** 开发模拟模型只在 local 环境可见。 */
    public boolean visible(ModelRow model) {
        return !model.isDev() || properties.isLocal();
    }

    private ModelRow requireUsable(ModelRow model) {
        if (!model.enabled() || !visible(model)) {
            throw unavailable("所选模型已停用或不可用，请重新选择");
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

    private BusinessException unavailable(String message) {
        return new BusinessException(ErrorCode.MODEL_UNAVAILABLE, message);
    }
}
