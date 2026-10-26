package com.vimix.workbench.service;

import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.service.ElementCanvasService.CanvasShot;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/** 区分真实参考分析与项目创作要求；创作槽不伪装成分析事实，也不调用模型。 */
@Service
public class ElementCanvasSourceService {
    public record Source(String source, Long referenceId, String referenceTitle, Long durationMs, AnalysisRow analysis,
            VideoAnalysisReport report, Long planId, Integer planVersionNo, List<CanvasShot> shots,
            List<VideoElement> elements) {
        Long analysisId() { return analysis == null ? null : analysis.id(); }
    }

    private static final List<VideoElement> CREATION_ELEMENTS = List.of(
            slot("CP1", "CHARACTER", "人物", "设置本次创作需要的人物形象或人物资料"),
            slot("CG1", "PRODUCT", "商品", "设置本次创作需要的商品外观、事实与商品资料"),
            slot("CS1", "SCENE", "场景", "设置本次创作的场景、环境与构图要求"),
            slot("CB1", "PLOT", "剧情", "设置本次创作的故事、内容与表达要求"),
            slot("CV1", "VOICE", "口播", "设置本次创作的口播文案或配音素材"),
            slot("CM1", "MUSIC", "音乐", "设置本次创作的背景音乐素材"),
            slot("CF1", "SFX", "音效", "设置本次创作的音效素材"));

    private final ReferenceService references;
    private final AnalysisService analyses;
    private final PlanService plans;
    private final AssetService assets;
    private final StorageService storage;

    public ElementCanvasSourceService(ReferenceService references, AnalysisService analyses, PlanService plans,
            AssetService assets, StorageService storage) {
        this.references = references;
        this.analyses = analyses;
        this.plans = plans;
        this.assets = assets;
        this.storage = storage;
    }

    public Source load(long userId, ProjectRow project) {
        return "REFERENCE".equals(project.mode()) && project.referenceVideoId() != null
                ? reference(userId, project) : creation(userId, project);
    }

    private Source reference(long userId, ProjectRow project) {
        var ref = references.get(userId, project.referenceVideoId());
        var latest = analyses.latestForProject(userId, ref.id(), project.id());
        VideoAnalysisReport report = latest == null ? null : latest.report();
        List<CanvasShot> shots = new ArrayList<>();
        if (report != null && report.shots() != null) {
            for (var shot : report.shots()) {
                shots.add(new CanvasShot(shots.size() + 1, value(shot.startSec()), value(shot.endSec()),
                        Stream.of(shot.subject(), shot.action(), shot.scene()).filter(Objects::nonNull)
                                .filter(s -> !s.isBlank()).reduce((a, b) -> a + " · " + b).orElse(""), null));
            }
        }
        var plan = plans.latest(project.id());
        return new Source("REFERENCE", ref.id(), ref.title(), ref.durationMs(), latest == null ? null : latest.row(),
                report, plan == null ? null : plan.id(), plan == null ? null : plan.versionNo(), shots,
                report == null || report.elements() == null ? List.of() : report.elements());
    }

    private Source creation(long userId, ProjectRow project) {
        var latest = plans.latest(project.id());
        if (latest == null) {
            return new Source("CREATION", null, null, null, null, null, null, null, List.of(), CREATION_ELEMENTS);
        }
        var detail = plans.detail(userId, latest.id());
        List<Long> assetIds = detail.shots().stream()
                .flatMap(s -> detail.shotAssets().getOrDefault(s.id(), List.of()).stream()).distinct().toList();
        Map<Long, String> previews = new HashMap<>();
        if (!assetIds.isEmpty()) {
            for (var asset : assets.byIds(userId, assetIds)) {
                if ("IMAGE".equals(asset.assetType()) && asset.objectId() != null) {
                    previews.put(asset.id(), storage.signedUrl(asset.objectId()));
                }
            }
        }
        List<CanvasShot> shots = new ArrayList<>();
        long durationMs = 0;
        for (var shot : detail.shots()) {
            long startMs = durationMs;
            durationMs += shot.durationMs();
            String preview = detail.shotAssets().getOrDefault(shot.id(), List.of()).stream().map(previews::get)
                    .filter(Objects::nonNull).findFirst().orElse(null);
            shots.add(new CanvasShot(shot.shotNo(), startMs / 1000.0, durationMs / 1000.0, shot.visual(), preview));
        }
        return new Source("CREATION", null, null, durationMs, null, null, latest.id(), latest.versionNo(), shots,
                CREATION_ELEMENTS);
    }

    private static VideoElement slot(String id, String type, String name, String description) {
        return new VideoElement(id, type, name, description, List.of(), null, null, null);
    }

    private static double value(Double value) { return value == null ? 0 : value; }
}
