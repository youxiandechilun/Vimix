package com.vimix.workbench.service;

import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.ImageDesignMapper;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.ImageDesignModels.*;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 独立静态图片设计：保存单页设计稿，实际生成仍需用户确认图片报价。 */
@Service
public class ImageDesignService {
    private final ImageDesignMapper designs;
    private final PlanMapper plans;
    private final ProjectMapper projects;
    private final ProjectService projectService;
    private final AssetService assets;
    private final JsonMapper json;
    private final Clock clock;

    public ImageDesignService(ImageDesignMapper designs, PlanMapper plans, ProjectMapper projects,
            ProjectService projectService, AssetService assets, JsonMapper json, Clock clock) {
        this.designs = designs; this.plans = plans; this.projects = projects; this.projectService = projectService;
        this.assets = assets; this.json = json; this.clock = clock;
    }

    public List<View> list(long userId, long projectId) {
        projectService.get(userId, projectId);
        return designs.list(projectId).stream().map(this::view).toList();
    }

    public List<View> page(long userId, long projectId, int limit, int offset) {
        projectService.get(userId, projectId);
        return designs.page(projectId, limit, offset).stream().map(this::view).toList();
    }

    public long count(long userId, long projectId) {
        projectService.get(userId, projectId);
        return designs.count(projectId);
    }

    @Transactional
    public View saveFromAgent(long userId, long projectId, String unitId, Draft request, boolean isDev, Long basedOnPlanId) {
        projects.lock(projectId).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
        Row original = null;
        if (basedOnPlanId != null && !"VIDEO".equals(plans.find(basedOnPlanId).orElseThrow(BusinessException::notFound).outputKind())) {
            original = designs.currentByPlan(basedOnPlanId).filter(r -> r.projectId() == projectId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.VERSION_CONFLICT, "图片设计已更新，请基于当前图片设计重新发起优化"));
        }
        List<Long> ids = request.sourceAssetIds() == null ? List.of() : request.sourceAssetIds();
        if (!designs.inspectedAssets(unitId).containsAll(ids)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先使用 vimix_asset_inspect 实际读取所有商品参考图，再保存图片设计");
        }
        View saved = save(userId, projectId, request, isDev);
        if (original != null && designs.replaceCurrent(original.id(), saved.id()) != 1) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "图片设计已更新，请重新发起优化");
        }
        if (original != null) plans.supersedeImageDraft(original.planVersionId());
        return saved;
    }

    @Transactional
    public View edit(long userId, long id, EditRequest request) {
        Row original = designs.find(id).orElseThrow(BusinessException::notFound);
        projects.lock(original.projectId()).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
        if (request.expectedPlanVersionId() == null || request.expectedPlanVersionId() != original.planVersionId()) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "图片设计版本已变化，请刷新后修改");
        }
        Draft prior = json.readValue(original.designJson(), Draft.class);
        // 编辑保留已观察来源；新增图片须经下一轮看图分析，不能把文字输入伪装成观察事实。
        if (request.sourceAssetIds() == null || request.sourceAssetIds().size() > 4
                || request.sourceAssetIds().stream().anyMatch(assetId -> assetId == null || assetId <= 0)
                || !Set.copyOf(prior.sourceAssetIds()).equals(Set.copyOf(request.sourceAssetIds()))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "更换商品参考图后，请在聊天中重新分析并生成图片设计");
        }
        View saved = save(userId, original.projectId(), new Draft(prior.outputKind(), request.title(), request.sourceAssetIds(),
                request.visibleElements(), request.colorPalette(), request.composition(), request.visibleText(),
                request.uncertainties(), request.headline(), request.body(), request.prompt(), request.aspectRatio()),
                plans.find(original.planVersionId()).orElseThrow().isDev());
        if (designs.replaceCurrent(id, saved.id()) != 1) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "图片设计已被其他修改替代，请编辑最新版本");
        }
        plans.supersedeImageDraft(original.planVersionId());
        projects.insertMessage(new GeneratedId(), original.projectId(), "AGENT", "PLAN", "图片设计已更新，等待确认生成",
                json.writeValueAsString(new ChatService.PlanCard(saved.planVersionId())), null, "DONE", clock.instant());
        return saved;
    }

    private View save(long userId, long projectId, Draft request, boolean isDev) {
        projects.lock(projectId).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
        Draft draft = checked(userId, request);
        var now = clock.instant();
        GeneratedId planId = new GeneratedId();
        plans.insert(planId, new PlanRow(0, projectId, plans.maxVersion(projectId) + 1, "DRAFT", draft.title(),
                draft.outputKind(), draft.headline() + (draft.body().isBlank() ? "" : "\n" + draft.body()), null, null,
                "静态图片独立输出；不得自动生成视频。商品事实只来自用户资料。", draft.composition(), "AGENT", isDev,
                now, null, draft.outputKind()), now);
        GeneratedId shotId = new GeneratedId();
        String prompt = "生成一张 " + draft.aspectRatio() + " 画幅宣传设计图片。以参考商品图的真实可见外观为准，保持形状、包装、标签与颜色。"
                + "不虚构商品功效、成分或认证。\n构图：" + draft.composition() + "\n标题：" + draft.headline()
                + "\n文案：" + draft.body() + "\n设计要求：" + draft.prompt();
        if (prompt.length() > 4000) throw new BusinessException(ErrorCode.BAD_REQUEST, "设计提示词合计超过 4000 字，请精简");
        plans.insertShot(shotId, new ShotRow(0, planId.value(), 1, 1000, draft.composition(), draft.headline(), null, null,
                draft.sourceAssetIds().isEmpty() ? "TEXT_TO_IMAGE" : "IMAGE_EDIT", prompt, null, false));
        for(int referenceOrder=0;referenceOrder<draft.sourceAssetIds().size();referenceOrder++) {
            plans.insertShotAssetOrdered(shotId.value(),draft.sourceAssetIds().get(referenceOrder),"INPUT",referenceOrder);
        }
        GeneratedId designId = new GeneratedId();
        designs.insert(designId, projectId, planId.value(), json.writeValueAsString(draft), now);
        projectService.touch(projectId);
        return view(new Row(designId.value(), projectId, planId.value(), json.writeValueAsString(draft), now));
    }

    private Draft checked(long userId, Draft request) {
        if (request == null || !Set.of("POSTER", "PRODUCT_IMAGE").contains(request.outputKind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择海报或商品宣传图输出类型");
        }
        List<Long> ids = request.sourceAssetIds() == null ? List.of() : request.sourceAssetIds().stream().distinct().toList();
        if (ids.size() > 4 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "商品参考图最多 4 张；具体模型支持数量以报价检查为准");
        }
        ids.forEach(id -> {
            if (!"IMAGE".equals(assets.get(userId, id).assetType())) throw new BusinessException(ErrorCode.BAD_REQUEST, "设计来源必须是图片");
        });
        String ratio = request.aspectRatio() == null ? "1:1" : request.aspectRatio();
        if (!Set.of("1:1", "9:16", "16:9").contains(ratio)) throw new BusinessException(ErrorCode.BAD_REQUEST, "图片画幅仅支持1:1、9:16、16:9");
        return new Draft(request.outputKind(), text(request.title(), 100, true), ids,
                items(request.visibleElements(), 30), items(request.colorPalette(), 12), text(request.composition(), 1000, true),
                items(request.visibleText(), 30), items(request.uncertainties(), 20), text(request.headline(), 300, false),
                text(request.body(), 1000, false), text(request.prompt(), 2400, true), ratio);
    }

    private View view(Row row) {
        Draft d = json.readValue(row.designJson(), Draft.class);
        return new View(row.id(), row.planVersionId(), d.outputKind(), d.title(), d.sourceAssetIds(), d.visibleElements(),
                d.colorPalette(), d.composition(), d.visibleText(), d.uncertainties(), d.headline(), d.body(), d.prompt(), d.aspectRatio(), row.createdAt());
    }

    private static List<String> items(List<String> values, int max) {
        if (values == null) return List.of();
        if (values.size() > max) throw new BusinessException(ErrorCode.BAD_REQUEST, "设计观察项目过多，请精简");
        return values.stream().map(v -> text(v, 300, true)).toList();
    }

    private static String text(String value, int max, boolean required) {
        String result = value == null ? "" : value.strip();
        if ((required && result.isEmpty()) || result.length() > max) throw new BusinessException(ErrorCode.BAD_REQUEST, "图片设计文字为空或超过长度限制");
        return result;
    }
}
