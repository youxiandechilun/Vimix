package com.vimix.modelcfg.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.workbench.service.media.MediaReferencePolicy;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模型目录、价格版本与用户选择解析。提交时固定实际模型与价格快照；
 * 未选择的音频路线可初始化为已部署就绪的本机模型；其他未选择或失效选择不自动替换。
 */
@Service
public class ModelCatalogService {

    public record ModelOption(long id, String code, String displayName, String kind, boolean acceptsImages,
            List<String> reasoningEfforts, Integer contextWindow, Integer maxOutputTokens, List<String> inputTypes,
            Integer maxDurationSeconds, boolean supportsCancel, boolean isDev, Long priceVersionId,
            BigDecimal rateUncachedInput, BigDecimal rateOutput, BigDecimal rateCacheRead, BigDecimal rateCacheWrite,
            Long unitPriceMicro, boolean priceReady,
            MediaReferencePolicy.VideoInputCapabilities videoInputCapabilities,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxImageInputImages) {
        public ModelOption(long id,String code,String displayName,String kind,boolean acceptsImages,
                List<String> reasoningEfforts,Integer contextWindow,Integer maxOutputTokens,List<String> inputTypes,
                Integer maxDurationSeconds,boolean supportsCancel,boolean isDev,Long priceVersionId,
                BigDecimal rateUncachedInput,BigDecimal rateOutput,BigDecimal rateCacheRead,BigDecimal rateCacheWrite,
                Long unitPriceMicro,boolean priceReady) {
            this(id,code,displayName,kind,acceptsImages,reasoningEfforts,contextWindow,maxOutputTokens,inputTypes,
                    maxDurationSeconds,supportsCancel,isDev,priceVersionId,rateUncachedInput,rateOutput,rateCacheRead,
                    rateCacheWrite,unitPriceMicro,priceReady,null,null);
        }
    }

    /** source: PREFERENCE / EXPLICIT */
    public record Resolved(ModelRow model, PriceRow price, String source) {
    }

    private final ModelMapper mapper;
    private final VimixProperties properties;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private LocalAudioDefaults localAudioDefaults;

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

    /** 零金额仅限真实本机配音；连接先锁，随后按模型、价格顺序复核，避免改址竞态。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockFreeLocalSpeechAuthorization(long modelId, long priceId) {
        ModelRow before = mapper.find(modelId).orElseThrow(BusinessException::notFound);
        String url = before.connectionId() == null ? before.baseUrl()
                : mapper.lockConnectionBaseUrl(before.connectionId()).orElseThrow(BusinessException::notFound);
        ModelRow model = mapper.lock(modelId).filter(m -> m.enabled() && visible(m)
                && java.util.Objects.equals(m.connectionId(), before.connectionId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTHORIZATION_CHANGED));
        PriceRow price = mapper.lockPrice(priceId).filter(p -> p.modelConfigId() == modelId && p.enabled()
                && !p.effectiveAt().isAfter(clock.instant()))
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTHORIZATION_CHANGED));
        if (!isFreeLocalSpeech(model, price.unitPriceMicro(), model.connectionId() == null ? model.baseUrl() : url)
                || mapper.currentPrice(modelId, clock.instant()).filter(p -> p.id() == priceId).isEmpty()) {
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED, "免费本机配音配置已变化，请重新确认");
        }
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
        var saved=mapper.preferences(userId);
        if(localAudioDefaults!=null&&localAudioDefaults.initialize(userId,saved))saved=mapper.preferences(userId);
        return saved.stream().collect(Collectors.toMap(PreferenceRow::kind, Function.identity()));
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
        boolean ready = price.map(p -> "TEXT".equals(model.kind()) ? p.textReady() : p.mediaReady() || isFreeLocalSpeech(model, p)).orElse(false);
        List<String> inputs = model.inputs();
        Integer maxImageInputImages = null;
        if ("IMAGE".equals(model.kind())) {
            maxImageInputImages = inputs.contains("image") ? MediaReferencePolicy.imageInputs(model.protocol()) : 0;
        }
        return new ModelOption(model.id(), model.code(), model.displayName(), model.kind(), model.acceptsImages(),
                model.efforts(), model.contextWindow(), model.maxOutputTokens(), inputs,
                model.maxDurationSeconds(), model.supportsCancel(), model.isDev(),
                price.map(PriceRow::id).orElse(null),
                price.map(PriceRow::rateUncachedInput).orElse(null), price.map(PriceRow::rateOutput).orElse(null),
                price.map(PriceRow::rateCacheRead).orElse(null), price.map(PriceRow::rateCacheWrite).orElse(null),
                price.map(PriceRow::unitPriceMicro).orElse(null), ready,
                MediaReferencePolicy.videoInputs(model), maxImageInputImages);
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
        boolean ready = kind == Kind.TEXT ? price.textReady() : price.mediaReady() || isFreeLocalSpeech(model, price);
        if (!ready) {
            throw new BusinessException(ErrorCode.PRICE_NOT_READY);
        }
        return price;
    }

    private BusinessException unavailable(String message) {
        return new BusinessException(ErrorCode.MODEL_UNAVAILABLE, message);
    }

    public boolean isFreeLocalSpeech(ModelRow model, PriceRow price) {
        if (price == null || price.modelConfigId() != model.id()) return false;
        String actualUrl = model.connectionId() == null ? model.baseUrl()
                : mapper.connectionBaseUrl(model.connectionId()).orElse(null);
        return isFreeLocalSpeech(model, price.unitPriceMicro(), actualUrl);
    }

    /** 仅用于已经从供应商连接绑定过的服务端模型；运行时判断使用上面的实际连接查询。 */
    public static boolean isFreeLocalSpeech(ModelRow model, Long unitPriceMicro) {
        return model != null && isFreeLocalSpeech(model, unitPriceMicro, model.baseUrl());
    }

    public static boolean isFreeLocalSpeech(ModelRow model, Long unitPriceMicro, String actualUrl) {
        return model != null && "SPEECH".equals(model.kind()) && "openai-speech".equals(model.protocol())
                && !model.isDev() && unitPriceMicro != null && unitPriceMicro == 0 && isLocalSpeechUrl(actualUrl);
    }

    public static boolean isLocalSpeechUrl(String value) {
        try {
            URI uri = URI.create(value);
            return "http".equals(uri.getScheme()) && Set.of("localhost", "127.0.0.1", "::1", "[::1]").contains(uri.getHost())
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && (uri.getPort() == -1 || uri.getPort() > 0 && uri.getPort() <= 65535);
        } catch (IllegalArgumentException | NullPointerException ex) { return false; }
    }
}
