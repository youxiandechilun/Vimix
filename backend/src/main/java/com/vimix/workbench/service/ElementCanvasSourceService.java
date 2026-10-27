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
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/** 区分真实参考分析与项目创作要求；创作槽不伪装成分析事实，也不调用模型。 */
@Service
public class ElementCanvasSourceService {
    public record Source(String source, Long referenceId, String referenceTitle, Long durationMs, AnalysisRow analysis,
            VideoAnalysisReport report, Long planId, Integer planVersionNo, List<CanvasShot> shots,
            List<VideoElement> elements, Map<String,ProjectCanvasElementStore.Entry> metadata,
            List<ElementCanvasService.SelectedMaterial> selectedMaterials,String revisionSeed) {
        public Source(String source,Long referenceId,String referenceTitle,Long durationMs,AnalysisRow analysis,
                VideoAnalysisReport report,Long planId,Integer planVersionNo,List<CanvasShot> shots,List<VideoElement> elements) {
            this(source,referenceId,referenceTitle,durationMs,analysis,report,planId,planVersionNo,shots,elements,Map.of(),List.of(),"");
        }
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
    private final ProjectCanvasElementStore elementStore;

    public ElementCanvasSourceService(ReferenceService references, AnalysisService analyses, PlanService plans,
            AssetService assets, StorageService storage) {
        this(references,analyses,plans,assets,storage,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ElementCanvasSourceService(ReferenceService references,AnalysisService analyses,PlanService plans,
            AssetService assets,StorageService storage,ProjectCanvasElementStore elementStore) {
        this.references = references;
        this.analyses = analyses;
        this.plans = plans;
        this.assets = assets;
        this.storage = storage;
        this.elementStore=elementStore;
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
        var materials=elementStore==null?List.<ElementCanvasService.SelectedMaterial>of():
                elementStore.materials(userId,project.id(),plan==null?null:plan.id(),List.of());
        return new Source("REFERENCE", ref.id(), ref.title(), ref.durationMs(), latest == null ? null : latest.row(),
                report, plan == null ? null : plan.id(), plan == null ? null : plan.versionNo(), shots,
                report == null || report.elements() == null ? List.of() : report.elements(),Map.of(),materials,
                elementStore==null?"":elementStore.revisionSeed(project.id(),materials));
    }

    private Source creation(long userId, ProjectRow project) {
        var latest = plans.latest(project.id());
        if (latest == null) {
            return creationSource(userId,project.id(),null,null,null,List.of());
        }
        var detail = plans.detail(userId, latest.id());
        List<Long> assetIds = detail.shots().stream()
                .flatMap(s -> Stream.concat(Stream.ofNullable(detail.firstFrameAssets().get(s.id())),
                        detail.shotAssets().getOrDefault(s.id(), List.of()).stream())).distinct().toList();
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
            String preview = Stream.concat(Stream.ofNullable(detail.firstFrameAssets().get(shot.id())),
                    detail.shotAssets().getOrDefault(shot.id(), List.of()).stream()).map(previews::get)
                    .filter(Objects::nonNull).findFirst().orElse(null);
            shots.add(new CanvasShot(shot.shotNo(), startMs / 1000.0, durationMs / 1000.0, shot.visual(), preview));
        }
        return creationSource(userId,project.id(),durationMs,latest.id(),latest.versionNo(),shots);
    }

    private Source creationSource(long userId,long projectId,Long duration,Long planId,Integer version,List<CanvasShot> shots) {
        if(elementStore==null) return new Source("CREATION",null,null,duration,null,null,planId,version,shots,CREATION_ELEMENTS);
        var entries=elementStore.entries(userId,projectId,planId);
        Map<String,ProjectCanvasElementStore.Entry> metadata=new java.util.LinkedHashMap<>();
        entries.forEach(entry -> metadata.put(entry.element().id(),entry));
        List<VideoElement> elements=new ArrayList<>(entries.stream().map(ProjectCanvasElementStore.Entry::element).toList());
        Set<String> bound=elementStore.boundIds(projectId);
        for(var legacy:CREATION_ELEMENTS) if(bound.contains(legacy.id()) && !metadata.containsKey(legacy.id())) elements.add(legacy);
        var materials=elementStore.materials(userId,projectId,planId,entries);
        return new Source("CREATION",null,null,duration,null,null,planId,version,shots,List.copyOf(elements),Map.copyOf(metadata),
                materials,elementStore.revisionSeed(projectId,materials));
    }

    static VideoElement legacyElement(String id) {
        return CREATION_ELEMENTS.stream().filter(e -> e.id().equals(id)).findFirst().orElse(null);
    }

    private static VideoElement slot(String id, String type, String name, String description) {
        return new VideoElement(id, type, name, description, List.of(), null, null, null);
    }

    private static double value(Double value) { return value == null ? 0 : value; }
}
