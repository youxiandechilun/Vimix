package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.service.CandidateFeedbackContextService.Context;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 明确引用当前项目中的某张图、素材或镜头；名称不能代替对象归属。 */
@Service
public class CreativeReferenceService {
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    public record Reference(String type, long id) {}
    public record Target(String type, long id, String label, String description) {}
    private final ProjectService projects;
    private final PlanService plans;
    private final AssetService assets;
    private final ProfileService profiles;
    private final StorageService storage;
    private final TaskMapper tasks;
    private final CandidateMediaAccess media;
    private final CandidateFeedbackContextService feedback;
    private final JsonMapper json;
    private final ProjectCanvasElementStore canvasElements;

    public CreativeReferenceService(ProjectService projects, PlanService plans, AssetService assets, ProfileService profiles,
            StorageService storage, TaskMapper tasks, CandidateMediaAccess media, CandidateFeedbackContextService feedback,
            JsonMapper json, ProjectCanvasElementStore canvasElements) {
        this.projects = projects; this.plans = plans; this.assets = assets; this.profiles = profiles; this.storage = storage;
        this.tasks = tasks; this.media = media; this.feedback = feedback; this.json = json;
        this.canvasElements = canvasElements;
    }

    public Context prepare(long userId, long projectId, List<Reference> references, boolean vision) {
        if (references == null || references.isEmpty()) return Context.none();
        if (references.size() > 8 || references.stream().anyMatch(r -> r == null || r.id() <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "一次最多明确引用 8 个有效对象");
        }
        projects.get(userId, projectId);
        List<Target> targets = new ArrayList<>();
        List<UnitImage> images = new ArrayList<>();
        String feedbackText = "";
        Long planId = null;
        int candidateCount = 0;
        for (Reference reference : references.stream().distinct().toList()) {
            switch (reference.type() == null ? "" : reference.type()) {
                case "ASSET" -> {
                    AssetRow asset = selectedAsset(userId, projectId, reference.id());
                    targets.add(new Target("ASSET", asset.id(), asset.name(), "素材类型：" + asset.assetType() + "；"
                            + ("TEXT".equals(asset.assetType()) && asset.textContent() != null ? asset.textContent() : asset.description())));
                    if ("IMAGE".equals(asset.assetType())) images.add(image(userId, asset.objectId(),
                            "引用素材 ASSET:" + asset.id() + " " + asset.name(), vision));
                }
                case "CANDIDATE" -> {
                    if (++candidateCount > 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "一次请选择一张目标候选，再附商品参考素材");
                    var candidate = tasks.candidate(userId, reference.id()).orElseThrow(BusinessException::notFound);
                    if (candidate.projectId() != projectId) throw BusinessException.notFound();
                    media.resolve(userId, candidate.id());
                    targets.add(new Target("CANDIDATE", candidate.id(), candidate.title(), "种类：" + candidate.kind()));
                    if ("IMAGE".equals(candidate.kind())) {
                        Context context = feedback.prepare(userId, projectId, candidate.id(), vision);
                        if (planId != null && !planId.equals(context.planVersionId())) {
                            throw new BusinessException(ErrorCode.BAD_REQUEST, "候选与镜头必须来自同一方案");
                        }
                        images.addAll(0, context.images()); feedbackText = context.text(); planId = context.planVersionId();
                    }
                }
                case "SHOT" -> {
                    var shot = plans.shot(reference.id());
                    var plan = plans.detail(userId, shot.planVersionId());
                    if (plan.plan().projectId() != projectId) throw BusinessException.notFound();
                    if (!"VIDEO".equals(plan.plan().outputKind()) && !plans.currentImageDesign(plan.plan().id())) {
                        throw new BusinessException(ErrorCode.VERSION_CONFLICT, "所引用图片设计已更新，请选择当前设计");
                    }
                    var latest = plans.latest(projectId);
                    if ("VIDEO".equals(plan.plan().outputKind()) && (latest == null || latest.id() != plan.plan().id())) {
                        throw new BusinessException(ErrorCode.VERSION_CONFLICT, "所引用镜头来自旧方案，请选择最新方案镜头");
                    }
                    if (planId != null && planId != shot.planVersionId()) throw new BusinessException(ErrorCode.BAD_REQUEST, "候选与镜头必须来自同一方案");
                    planId = shot.planVersionId();
                    targets.add(new Target("SHOT", shot.id(), "镜头 " + shot.shotNo(), json.writeValueAsString(shot)));
                }
                default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "引用对象类型无效");
            }
        }
        return new Context("以下是用户在界面明确选中的目标，ID已经服务端验证；只修改指定对象，不凭相同镜头序号猜测。\n"
                + json.writeValueAsString(targets) + "\n" + feedbackText, List.copyOf(images), planId);
    }

    public AssetRow selectedAsset(long userId, long projectId, long assetId) {
        projects.get(userId, projectId);
        LinkedHashSet<Long> allowed = new LinkedHashSet<>();
        allowed.addAll(canvasElements.allowedAssets(userId, projectId));
        for (var selection : projects.selections(userId, projectId)) {
            if ("ASSET".equals(selection.itemType())) allowed.add(selection.itemId());
            if ("PROFILE".equals(selection.itemType())) profiles.get(userId, selection.itemId()).items()
                    .forEach(item -> allowed.add(item.assetId()));
        }
        if (!allowed.contains(assetId)) throw new BusinessException(ErrorCode.BAD_REQUEST, "请先把参考图片加入当前项目");
        return assets.get(userId, assetId);
    }

    public UnitImage image(long userId, Long objectId, String label, boolean vision) {
        if (!vision) throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "当前文字模型不支持看图，请选择支持图片输入的模型");
        if (objectId == null) throw new BusinessException(ErrorCode.NOT_FOUND, "参考图片没有可读取文件");
        ObjectRow object = storage.object(objectId);
        if (object.ownerUserId() != userId || !"IMAGE".equals(object.kind().name())) throw BusinessException.notFound();
        if (object.sizeBytes() <= 0 || object.sizeBytes() > MAX_BYTES) throw new BusinessException(ErrorCode.FILE_REJECTED, "看图参考文件需为 5 MiB 以内图片");
        try (var input = Files.newInputStream(storage.path(object))) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new BusinessException(ErrorCode.FILE_REJECTED, "参考图片为空或超过 5 MiB");
            return new UnitImage(label.substring(0, Math.min(180, label.length())), object.mimeType(), Base64.getEncoder().encodeToString(bytes));
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "参考图片无法读取，请重新上传");
        }
    }
}
