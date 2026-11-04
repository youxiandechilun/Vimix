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
import com.vimix.workbench.service.media.VideoFramePreparation;
import com.vimix.asset.model.StorageRows.Scope;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final VideoFramePreparation frames;

    public GenerationInputService(GenerationInputMapper mapper, AssetService assets, StorageService storage,
            CandidateMediaAccess media, JsonMapper json, Clock clock) {
        this(mapper,assets,storage,media,json,clock,null);
    }

    @Autowired
    public GenerationInputService(GenerationInputMapper mapper, AssetService assets, StorageService storage,
            CandidateMediaAccess media, JsonMapper json, Clock clock, VideoFramePreparation frames) {
        this.mapper = mapper; this.assets = assets; this.storage = storage; this.media = media;
        this.json = json; this.clock = clock; this.frames=frames;
    }

    public void freeze(long userId, long stepId, String stage, long modelId, UnitPlan unit) {
        freeze(userId,stepId,stage,modelId,unit,null);
    }

    public void freeze(long userId, long stepId, String stage, long modelId, UnitPlan unit, Long sourceStepId) {
        freeze(userId,stepId,stage,modelId,unit,sourceStepId,mapper.designAspectRatio(stepId).orElse("9:16"));
    }

    public void freeze(long userId, long stepId, String stage, long modelId, UnitPlan unit, Long sourceStepId, String aspectRatio) {
        String mode=unit.inputMode()==null ? "DIRECT" : unit.inputMode();
        if (!List.of("DIRECT","GENERATED_IMAGE","PREVIOUS_VIDEO_LAST_FRAME","IDENTITY_IMAGE").contains(mode)
                || "IDENTITY_IMAGE".equals(mode) && (!"IMAGES".equals(stage) || !"IMAGE".equals(unit.stepType()))
                || ("DIRECT".equals(mode) != (sourceStepId==null))
                || (sourceStepId!=null && (unit.inputAssetId()!=null || unit.inputCandidateId()!=null))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,"自动生成的输入依赖不完整");
        }
        ObjectRow input = null;
        if (unit.inputCandidateId() != null) input = media.resolve(userId, unit.inputCandidateId());
        else if (unit.inputAssetId() != null) input = ownedAsset(userId, unit.inputAssetId());
        List<Long> refs = unit.referenceAssetIds().stream().map(id -> ownedAsset(userId, id).id()).toList();
        if (input != null) storage.path(input);
        mapper.insert(new InputRow(stepId, stage, modelId, unit.prompt(), unit.durationMs(), unit.shotNo(),
                input == null ? null : input.id(), input == null ? null : input.kind().name(),
                unit.inputCandidateId(), json.writeValueAsString(refs), clock.instant(), sourceStepId,mode,
                mapper.designAspectRatio(stepId).orElse(aspectRatio==null || aspectRatio.isBlank() ? "9:16" : aspectRatio),unit.executionJson()));
    }

    public boolean hasDependencies(long taskId) { return mapper.hasDependencies(taskId); }

    public enum DependencyState { READY, WAITING, FAILED }

    public DependencyState dependencyState(long userId, InputRow row) {
        if (row==null || row.sourceStepId()==null) return DependencyState.READY;
        var source=mapper.dependency(userId,row.stepId()).orElse(null);
        if (source==null || !expectedSource(row).equals(source.kind())) return DependencyState.FAILED;
        if (List.of("QUEUED","RUNNING","UNKNOWN").contains(source.status())) return DependencyState.WAITING;
        return "SUCCEEDED".equals(source.status()) && source.candidateId()!=null && source.objectId()!=null
                ? DependencyState.READY : DependencyState.FAILED;
    }

    public Input input(long userId, InputRow row, ModelRow model, Kind kind, Path workDir) {
        if (row.modelId() != model.id() || !(kind == Kind.IMAGE ? "IMAGES" : kind==Kind.SPEECH ? "SPEECH" : "VIDEOS").equals(row.stage())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "生成输入与已授权模型不一致");
        }
        if (row.sourceStepId()!=null && row.inputObjectId()==null) row=prepareDependency(userId,row,workDir);
        Path image = null; Path video = null;
        if (row.inputObjectId() != null) {
            ObjectRow object = ownedObject(userId, row.inputObjectId());
            if (!object.kind().name().equals(row.inputKind())) throw new BusinessException(ErrorCode.BAD_REQUEST, "输入文件类型已变化");
            if ("IMAGE".equals(row.inputKind())) {
                image = storage.path(object);
                if (kind==Kind.VIDEO && row.sourceStepId()==null && frames!=null) {
                    image=mapper.studioVideoShot(row.stepId())
                            ? frames.videoImage(image,workDir,"input-"+row.stepId(),row.aspectRatio())
                            : frames.image(image,workDir,"input-"+row.stepId(),row.aspectRatio());
                }
            }
            else if ("VIDEO".equals(row.inputKind())) video = storage.path(object);
        }
        List<Path> references = new ArrayList<>();
        for (Long id : json.readValue(row.referenceObjectIds(), Long[].class)) {
            references.add(storage.path(ownedObject(userId, id)));
        }
        return new Input(model, kind, row.prompt(), row.durationMs(), image, video, references,
                kind==Kind.IMAGE ? mapper.designAspectRatio(row.stepId()).orElse(row.aspectRatio()) : row.aspectRatio(),workDir,row.executionJson());
    }

    private InputRow prepareDependency(long userId, InputRow row, Path workDir) {
        var source=mapper.dependency(userId,row.stepId()).orElseThrow(BusinessException::notFound);
        if (!"SUCCEEDED".equals(source.status()) || source.candidateId()==null || source.objectId()==null
                || !expectedSource(row).equals(source.kind()) || frames==null && !"IDENTITY_IMAGE".equals(row.inputMode())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"前一生成步骤尚未成功交付");
        }
        ObjectRow object=ownedObject(userId,source.objectId());
        if (!source.kind().equals(object.kind().name())) throw new BusinessException(ErrorCode.BAD_REQUEST,"依赖文件类型不一致");
        if ("IDENTITY_IMAGE".equals(row.inputMode())) {
            // 造型第一参考是本次主身份步骤的真实原图；不裁成视频首帧，不选择其他轮次候选。
            mapper.bindDependency(row.stepId(),row.sourceStepId(),source.candidateId(),object.id());
            return mapper.find(row.stepId()).filter(current -> current.inputObjectId()!=null).orElseThrow();
        }
        Path prepared="PREVIOUS_VIDEO_LAST_FRAME".equals(row.inputMode())
                ? frames.lastFrame(storage.path(object),workDir,"last-frame-"+row.stepId(),row.aspectRatio(),
                    VideoFramePreparation.visibleEnd(mapper.find(source.sourceStepId()).filter(previous->"VIDEOS".equals(previous.stage()))
                        .orElseThrow(()->new BusinessException(ErrorCode.VERSION_CONFLICT,"前镜缺少原任务的冻结可见时长，未提取尾帧")).durationMs(),object.durationMs()))
                : frames.image(storage.path(object),workDir,"first-frame-"+row.stepId(),row.aspectRatio());
        ObjectRow frozen;
        try (InputStream stream=Files.newInputStream(prepared)) {
            frozen=storage.commit(userId,Scope.TEMPORARY,storage.stage(stream,64L*1024*1024));
        } catch (IOException ex) { throw new IllegalStateException("首帧保存失败",ex); }
        try {
            mapper.bindDependency(row.stepId(),row.sourceStepId(),source.candidateId(),frozen.id());
            return mapper.find(row.stepId()).filter(current -> current.inputObjectId()!=null).orElseThrow();
        } finally { storage.deleteIfUnreferenced(frozen.id()); }
    }

    private static String expectedSource(InputRow row) {
        return List.of("GENERATED_IMAGE","IDENTITY_IMAGE").contains(row.inputMode()) ? "IMAGE" : "PREVIOUS_VIDEO_LAST_FRAME".equals(row.inputMode()) ? "VIDEO" : "INVALID";
    }

    /** 活动任务引用解除后，补清理执行期间已过期或丢弃的输入；仍被作品/候选使用的对象会保留。 */
    public void releaseCompletedInputs(List<StepRow> steps) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (StepRow step : steps) mapper.find(step.id()).ifPresent(row -> {
            if (row.inputObjectId() != null) ids.add(row.inputObjectId());
            ids.addAll(List.of(json.readValue(row.referenceObjectIds(), Long[].class)));
            if (row.sourceStepId()!=null) ids.addAll(mapper.dependencyObjectIds(row.stepId()));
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
