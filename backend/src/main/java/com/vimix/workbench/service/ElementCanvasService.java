package com.vimix.workbench.service;

import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.model.WorkbenchRows.ElementBindingRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.service.ProjectService.Mode;
import com.vimix.workbench.service.ProjectService.ReplaceMode;
import com.vimix.workbench.service.ProjectService.Setup;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 元素画布：把参考视频分析拆出的元素（人物、商品、场景、剧情、口播、音乐、音效）与用户的替换选择放在一起。
 * 选择只保存在项目里，不分析、不生成、不扣积分；生成方案时由 Agent 通过 vimix_project_get 读取替换清单。
 * 替换来源校验：人物／商品可用对应资料或图片，场景可用图片或文字，剧情用文字，口播用音频或新文案，音乐用音频。
 */
@Service
public class ElementCanvasService {

    public static final Set<String> TYPES = Set.of("CHARACTER", "PRODUCT", "SCENE", "PLOT", "VOICE", "MUSIC", "SFX");

    public record BindRequest(String action, Long assetId, Long profileId, String text) {
    }

    /** 替换来源的展示信息：kind 为 ASSET / PROFILE / TEXT；previewUrl 为图片缩略或音频地址。 */
    public record Replacement(String kind, Long id, String name, String assetType, String previewUrl, String text,
            List<Long> assetIds) {
    }

    public record ElementView(VideoElement element, String action, Replacement replacement, boolean stale) {
    }

    public record CanvasView(long projectId, String projectTitle, long referenceId, String referenceTitle,
            Long durationMs, AnalysisRow analysis, VideoAnalysisReport report, List<ElementView> elements) {
    }

    private final ElementBindingMapper mapper;
    private final ProjectService projects;
    private final ReferenceService references;
    private final AnalysisService analyses;
    private final AssetService assets;
    private final ProfileService profiles;
    private final StorageService storage;
    private final Clock clock;

    public ElementCanvasService(ElementBindingMapper mapper, ProjectService projects, ReferenceService references,
            AnalysisService analyses, AssetService assets, ProfileService profiles, StorageService storage, Clock clock) {
        this.mapper = mapper;
        this.projects = projects;
        this.references = references;
        this.analyses = analyses;
        this.assets = assets;
        this.profiles = profiles;
        this.storage = storage;
        this.clock = clock;
    }

    /** 打开参考视频的画布：沿用该视频最近的复刻项目，没有就新建一个（不选博主时也可以）。 */
    @Transactional
    public long open(long userId, long referenceId) {
        ReferenceRow ref = references.get(userId, referenceId);
        Long existing = mapper.latestReferenceProject(userId, referenceId);
        if (existing != null) {
            return existing;
        }
        String title = "元素替换：" + (ref.title() == null || ref.title().isBlank() ? "参考视频 " + referenceId : ref.title());
        ProjectRow project = projects.create(userId, new Setup(ref.creatorId(), Mode.REFERENCE, ReplaceMode.BOTH,
                title.length() > 60 ? title.substring(0, 60) : title, referenceId, null));
        return project.id();
    }

    public CanvasView view(long userId, long projectId) {
        ProjectRow project = referenceProject(userId, projectId);
        ReferenceRow ref = references.get(userId, project.referenceVideoId());
        var latest = analyses.latest(userId, ref.id());
        List<ElementView> views = new ArrayList<>();
        if (latest != null && latest.report() != null && latest.report().elements() != null) {
            Map<String, ElementBindingRow> bound = bindings(projectId);
            for (VideoElement e : latest.report().elements()) {
                ElementBindingRow b = bound.get(e.id());
                views.add(new ElementView(e, b == null ? "KEEP" : b.action(), b == null ? null : replacement(userId, b),
                        b != null && b.analysisId() != latest.row().id()));
            }
        }
        return new CanvasView(projectId, project.title(), ref.id(), ref.title(), ref.durationMs(),
                latest == null ? null : latest.row(), latest == null ? null : latest.report(), views);
    }

    @Transactional
    public CanvasView bind(long userId, long projectId, String elementId, BindRequest request) {
        ProjectRow project = referenceProject(userId, projectId);
        var latest = analyses.latest(userId, project.referenceVideoId());
        VideoElement element = latest == null || latest.report() == null || latest.report().elements() == null ? null
                : latest.report().elements().stream().filter(e -> e.id().equals(elementId)).findFirst().orElse(null);
        if (element == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "当前分析版本里没有这个元素，请刷新画布");
        }
        String action = request.action() == null ? "REPLACE" : request.action().toUpperCase();
        if ("KEEP".equals(action)) {
            mapper.delete(projectId, elementId);
            return view(userId, projectId);
        }
        String text = request.text() == null || request.text().isBlank() ? null : request.text().strip();
        if (text != null && text.length() > 2000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文字最多 2000 字");
        }
        Long assetId = null;
        Long profileId = null;
        if ("REMOVE".equals(action)) {
            if (Set.of("PLOT").contains(element.type())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "剧情段落不能直接去掉，可以改写成新的内容");
            }
        } else if ("REPLACE".equals(action)) {
            if (request.profileId() != null) {
                var profile = profiles.get(userId, request.profileId());
                String expected = "CHARACTER".equals(element.type()) ? "PERSON" : "PRODUCT".equals(element.type()) ? "PRODUCT" : null;
                if (expected == null || !expected.equals(profile.profile().profileType())) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "CHARACTER".equals(element.type())
                            ? "人物只能替换为人物资料" : "PRODUCT".equals(element.type()) ? "商品只能替换为商品资料"
                            : "这类元素不能用人物／商品资料替换");
                }
                profileId = profile.profile().id();
            } else if (request.assetId() != null) {
                AssetRow asset = assets.get(userId, request.assetId());
                Set<String> allowed = switch (element.type()) {
                    case "CHARACTER", "PRODUCT", "SCENE" -> Set.of("IMAGE");
                    case "VOICE", "MUSIC", "SFX" -> Set.of("AUDIO");
                    default -> Set.of();
                };
                if (!allowed.contains(asset.assetType())) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, allowed.isEmpty() ? "剧情段落请填写改写后的文字"
                            : "这个元素需要" + (allowed.contains("IMAGE") ? "图片" : "音频") + "素材");
                }
                assetId = asset.id();
            } else if (text == null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择用来替换的素材、资料，或填写文字");
            } else if (Set.of("MUSIC", "SFX").contains(element.type())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "音乐和音效请用音频素材替换，或选择去掉");
            }
        } else {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的操作");
        }
        mapper.upsert(new ElementBindingRow(projectId, elementId, latest.row().id(), element.type(), action, assetId,
                profileId, text, null), clock.instant());
        projects.touch(projectId);
        return view(userId, projectId);
    }

    /**
     * 供 Agent 生成方案读取的替换清单：每个元素的处理方式与可直接写进 assetIds 的素材 ID。
     * 没有画布选择的项目返回 null，不改变原有方案流程。
     */
    public Map<String, Object> brief(long userId, long projectId) {
        ProjectRow project = projects.get(userId, projectId);
        if (!"REFERENCE".equals(project.mode()) || project.referenceVideoId() == null || bindings(projectId).isEmpty()) {
            return null;
        }
        CanvasView canvas = view(userId, projectId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (ElementView v : canvas.elements()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", v.element().id());
            item.put("type", v.element().type());
            item.put("name", v.element().name());
            item.put("original", v.element().description());
            item.put("shots", v.element().shots());
            item.put("action", v.action());
            if (v.replacement() != null) {
                item.put("replacement", v.replacement());
            }
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("analysisId", canvas.analysis().id());
        out.put("elements", items);
        out.put("rule", "按参考视频的镜头顺序与节奏逐镜改写：KEEP 保留原样；REPLACE 用 replacement 替换——人物／商品／场景把"
                + " replacement.assetIds 写进出现该元素的每个镜头的 assetIds，剧情用 replacement.text 改写对应段落，口播用新文案"
                + "（音频素材则作为成片口播）；REMOVE 在对应镜头中去掉该元素。不要把原视频里的人物或商品写进提示词。");
        return out;
    }

    private Replacement replacement(long userId, ElementBindingRow b) {
        if (b.profileId() != null) {
            try {
                var p = profiles.get(userId, b.profileId());
                List<Long> ids = p.items().stream().map(i -> i.assetId()).toList();
                String preview = p.items().isEmpty() ? null : storage.signedUrl(assets.get(userId, ids.get(0)).objectId());
                // 资料的事实说明一并给出：商品事实只来自用户资料
                String facts = b.textValue() != null ? b.textValue()
                        : p.profile().factsText() != null ? p.profile().factsText() : p.profile().description();
                return new Replacement("PROFILE", p.profile().id(), p.profile().name(), p.profile().profileType(), preview,
                        facts, ids);
            } catch (BusinessException ex) {
                return new Replacement("PROFILE", b.profileId(), "（资料已删除）", null, null, b.textValue(), List.of());
            }
        }
        if (b.assetId() != null) {
            try {
                AssetRow a = assets.get(userId, b.assetId());
                return new Replacement("ASSET", a.id(), a.name(), a.assetType(), storage.signedUrl(a.objectId()), b.textValue(),
                        List.of(a.id()));
            } catch (BusinessException ex) {
                return new Replacement("ASSET", b.assetId(), "（素材已删除）", null, null, b.textValue(), List.of());
            }
        }
        return b.textValue() == null ? null : new Replacement("TEXT", null, null, null, null, b.textValue(), List.of());
    }

    private Map<String, ElementBindingRow> bindings(long projectId) {
        return mapper.list(projectId).stream().collect(Collectors.toMap(ElementBindingRow::elementId, Function.identity()));
    }

    private ProjectRow referenceProject(long userId, long projectId) {
        ProjectRow project = projects.get(userId, projectId);
        if (!"REFERENCE".equals(project.mode()) || project.referenceVideoId() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "元素画布只用于参考视频复刻项目");
        }
        return project;
    }
}
