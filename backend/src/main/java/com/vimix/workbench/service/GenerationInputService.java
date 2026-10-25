package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.service.GenerationPlanner.UnitPlan;
import com.vimix.workbench.service.media.MediaAdapter.Input;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 提交时解析受控对象引用，执行时只读冻结输入。 */
@Service
public class GenerationInputService {
    private final GenerationInputMapper mapper;
    private final AssetService assets;
    private final StorageService storage;
    private final CandidateMediaAccess media;
    private final JsonMapper json;
    private final Clock clock;

    public GenerationInputService(GenerationInputMapper mapper, AssetService assets, StorageService storage,
            CandidateMediaAccess media, JsonMapper json, Clock clock) {
        this.mapper = mapper; this.assets = assets; this.storage = storage; this.media = media;
        this.json = json; this.clock = clock;
    }

    public void freeze(long userId, long stepId, String stage, long modelId, UnitPlan unit) {
        ObjectRow input = null;
        if (unit.inputCandidateId() != null) input = media.resolve(userId, unit.inputCandidateId());
        else if (unit.inputAssetId() != null) input = ownedAsset(userId, unit.inputAssetId());
        List<Long> refs = unit.referenceAssetIds().stream().map(id -> ownedAsset(userId, id).id()).toList();
        if (input != null) storage.path(input);
        mapper.insert(new InputRow(stepId, stage, modelId, unit.prompt(), unit.durationMs(), unit.shotNo(),
                input == null ? null : input.id(), input == null ? null : input.kind().name(),
                unit.inputCandidateId(), json.writeValueAsString(refs), clock.instant()));
    }

    public Input input(long userId, InputRow row, ModelRow model, Kind kind, Path workDir) {
        if (row.modelId() != model.id() || !(kind == Kind.IMAGE ? "IMAGES" : "VIDEOS").equals(row.stage())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "生成输入与已授权模型不一致");
        }
        Path image = null; Path video = null;
        if (row.inputObjectId() != null) {
            ObjectRow object = ownedObject(userId, row.inputObjectId());
            if (!object.kind().name().equals(row.inputKind())) throw new BusinessException(ErrorCode.BAD_REQUEST, "输入文件类型已变化");
            if ("IMAGE".equals(row.inputKind())) image = storage.path(object);
            else if ("VIDEO".equals(row.inputKind())) video = storage.path(object);
        }
        List<Path> references = new ArrayList<>();
        for (Long id : json.readValue(row.referenceObjectIds(), Long[].class)) {
            references.add(storage.path(ownedObject(userId, id)));
        }
        return new Input(model, kind, row.prompt(), row.durationMs(), image, video, references,
                mapper.designAspectRatio(row.stepId()).orElse("9:16"), workDir);
    }

    /** 活动任务引用解除后，补清理执行期间已过期或丢弃的输入；仍被作品/候选使用的对象会保留。 */
    public void releaseCompletedInputs(List<StepRow> steps) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (StepRow step : steps) mapper.find(step.id()).ifPresent(row -> {
            if (row.inputObjectId() != null) ids.add(row.inputObjectId());
            ids.addAll(List.of(json.readValue(row.referenceObjectIds(), Long[].class)));
        });
        ids.forEach(storage::deleteIfUnreferenced);
    }

    private ObjectRow ownedAsset(long userId, long assetId) {
        return ownedObject(userId, assets.get(userId, assetId).objectId());
    }

    private ObjectRow ownedObject(long userId, long objectId) {
        ObjectRow row = storage.object(objectId);
        if (row.ownerUserId() != userId) throw BusinessException.notFound();
        if (!storage.exists(row)) throw new BusinessException(ErrorCode.NOT_FOUND, "生成输入文件已不可用，请重新选择图片");
        storage.path(row);
        return row;
    }
}
