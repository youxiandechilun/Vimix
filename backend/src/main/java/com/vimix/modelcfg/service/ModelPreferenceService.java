package com.vimix.modelcfg.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import com.vimix.modelcfg.service.ModelCatalogService.ModelOption;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 用户独立选择每类模型；文本模型与思考强度由工作台输入框选择。 */
@Service
public class ModelPreferenceService {

    /** status: OK / UNAVAILABLE / UNSELECTED / LOCAL（明确选择本机 Whisper） */
    public record KindPreference(String kind, Long selectedModelId, String reasoningEffort, String status,
            ModelOption effective, List<ModelOption> options) {
    }

    private final ModelMapper mapper;
    private final ModelCatalogService catalog;
    private final Clock clock;

    public ModelPreferenceService(ModelMapper mapper, ModelCatalogService catalog, Clock clock) {
        this.mapper = mapper;
        this.catalog = catalog;
        this.clock = clock;
    }

    public KindPreference preference(long userId, Kind kind) {
        PreferenceRow pref = catalog.preferences(userId).get(kind.name());
        List<ModelOption> options = catalog.options(kind);
        Long selected = pref == null ? null : pref.modelConfigId();
        String effort = pref == null ? null : pref.reasoningEffort();
        if (selected == null) {
            return new KindPreference(kind.name(), null, effort,
                    pref != null && kind == Kind.TRANSCRIPTION ? "LOCAL" : "UNSELECTED", null, options);
        }
        ModelOption chosen = options.stream().filter(o -> o.id() == selected).findFirst().orElse(null);
        if (chosen == null) {
            return new KindPreference(kind.name(), selected, effort, "UNAVAILABLE",
                    null, options);
        }
        return new KindPreference(kind.name(), selected, effort, "OK", chosen, options);
    }

    @Transactional
    public KindPreference update(long userId, Kind kind, Long modelId, String reasoningEffort) {
        if (modelId != null) {
            ModelRow model = mapper.lock(modelId).filter(m -> m.kind().equals(kind.name()) && m.enabled()
                    && catalog.visible(m)).orElseThrow(() -> new BusinessException(ErrorCode.MODEL_UNAVAILABLE));
            if (reasoningEffort != null && !model.efforts().contains(reasoningEffort)) {
                throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "该模型不支持所选思考强度");
            }
        }
        if (modelId == null && kind != Kind.TRANSCRIPTION) {
            mapper.deletePreference(userId, kind.name());
        } else {
            mapper.upsertPreference(userId, kind.name(), modelId, modelId == null ? null : reasoningEffort, clock.instant());
        }
        return preference(userId, kind);
    }
}
