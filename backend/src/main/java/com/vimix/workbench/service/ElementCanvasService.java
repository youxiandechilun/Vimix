package com.vimix.workbench.service;

import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.auth.Tokens;
import com.vimix.workbench.model.CreativeStateModels.State;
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
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 元素画布：参考视频分析元素的替换选择，或项目的整体创作要求（人物、商品、场景、剧情、口播、音乐、音效）。
 * 选择只保存在项目里，不分析、不生成、不扣积分；生成方案时由 Agent 通过 vimix_project_get 读取替换清单。
 * 替换来源校验：人物／商品可用对应资料或图片，场景可用图片或文字，剧情用文字，口播用音频或新文案，音乐用音频。
 */
@Service
public class ElementCanvasService {

    public static final Set<String> TYPES = Set.of("CHARACTER", "PRODUCT", "SCENE", "PLOT", "VOICE", "MUSIC", "SFX");

    public record BindRequest(String action, Long assetId, Long profileId, String text, String expectedRevision) {
        public BindRequest(String action, Long assetId, Long profileId, String text) { this(action, assetId, profileId, text, null); }
    }

    /** 替换来源的展示信息：kind 为 ASSET / PROFILE / TEXT；previewUrl 为图片缩略或音频地址。 */
    public record Replacement(String kind, Long id, String name, String assetType, String previewUrl, String text,
            List<Long> assetIds) {
    }

    public record ElementAsset(long id,String name,String assetType,String previewUrl) { }
    public record SelectedMaterial(String kind,long id,String name,String type,String previewUrl,List<Long> assetIds,boolean classified) { }

    public record ElementView(VideoElement element, String action, Replacement replacement, boolean stale,
            List<ElementAsset> assets,String origin,Long planVersionId,List<Long> shotIds) {
        public ElementView(VideoElement element,String action,Replacement replacement,boolean stale) {
            this(element,action,replacement,stale,List.of(),"REFERENCE",null,List.of());
        }
    }

    public record CanvasShot(int no, double startSec, double endSec, String caption, String previewUrl) {
    }

    public record CanvasView(long projectId, String projectTitle, String source, String projectMode, Long referenceId,
            String referenceTitle, Long durationMs, AnalysisRow analysis, VideoAnalysisReport report, Long planId,
            Integer planVersionNo, List<CanvasShot> shots, List<ElementView> elements, String revision, State creativeState,
            List<SelectedMaterial> selectedMaterials) {
    }

    private final ElementBindingMapper mapper;
    private final ProjectService projects;
    private final ReferenceService references;
    private final ElementCanvasSourceService sources;
    private final AssetService assets;
    private final ProfileService profiles;
    private final StorageService storage;
    private final Clock clock;
    private final CreativeStateService creativeState;

    public ElementCanvasService(ElementBindingMapper mapper, ProjectService projects, ReferenceService references,
            ElementCanvasSourceService sources, AssetService assets, ProfileService profiles, StorageService storage,
            Clock clock, CreativeStateService creativeState) {
        this.mapper = mapper;
        this.projects = projects;
        this.references = references;
        this.sources = sources;
        this.assets = assets;
        this.profiles = profiles;
        this.storage = storage;
        this.clock = clock;
        this.creativeState = creativeState;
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

    @Transactional(readOnly = true)
    public CanvasView view(long userId, long projectId) {
        ProjectRow project = projects.get(userId, projectId);
        var source = sources.load(userId, project);
        List<ElementView> views = new ArrayList<>();
        Map<String, ElementBindingRow> bound = bindings(projectId);
        for (VideoElement e : source.elements()) {
            ElementBindingRow b = bound.get(e.id());
            if (b != null && !matchesSource(source, e, b)) b = null;
            var data=source.metadata().get(e.id());
            views.add(new ElementView(e, b == null ? "KEEP" : b.action(), b == null ? null : replacement(userId, b),
                    b != null && !Objects.equals(b.analysisId(), source.analysisId()), data==null?List.of():data.assets(),
                    data==null?("REFERENCE".equals(source.source())?"REFERENCE":b==null?"PLACEHOLDER":"USER"):data.origin(),
                    data==null?null:data.planVersionId(),data==null?List.of():data.shotIds()));
        }
        return new CanvasView(projectId, project.title(), source.source(), project.mode(), source.referenceId(),
                source.referenceTitle(), source.durationMs(), source.analysis(), source.report(), source.planId(),
                source.planVersionNo(), source.shots(), views, revision(source, bound), creativeState.get(userId, projectId),
                source.selectedMaterials());
    }

    public String revision(long userId, long projectId) {
        var project = projects.get(userId, projectId);
        return revision(sources.load(userId, project), bindings(projectId));
    }

    /** User-controlled reference inputs, independent of newly saved proposal identity. */
    public String inputRevision(long userId,long projectId) {
        var project=projects.get(userId,projectId);var source=sources.load(userId,project);
        String values=bindings(projectId).values().stream().sorted(java.util.Comparator.comparing(ElementBindingRow::elementId))
                .map(b->{var value=replacement(userId,b);return b+":"+(value==null?"":value.kind()+":"+value.id()+":"+value.assetType()+":"
                        +java.util.Base64.getEncoder().encodeToString(Objects.toString(value.text(),"").getBytes(java.nio.charset.StandardCharsets.UTF_8))+":"+value.assetIds());})
                .collect(Collectors.joining("|"));
        String selected=projects.selections(userId,projectId).stream().map(s->s.itemType()+":"+s.itemId()).sorted().collect(Collectors.joining("|"));
        return Tokens.sha256(source.source()+":"+source.referenceId()+":"+source.analysisId()+":"+values+":"+selected+":"+project.mode()+":"+project.replaceMode()+":"+project.creatorId()+":"+project.ruleVersionId());
    }

    private static String revision(ElementCanvasSourceService.Source source, Map<String, ElementBindingRow> bindings) {
        String values = bindings.values().stream().sorted(java.util.Comparator.comparing(ElementBindingRow::elementId))
                .map(Object::toString).collect(Collectors.joining("|"));
        return Tokens.sha256(source.source() + ":" + source.referenceId() + ":" + source.analysisId() + ":"
                + source.planId() + ":" + values + ":" + source.revisionSeed());
    }

    @Transactional
    public CanvasView bind(long userId, long projectId, String elementId, BindRequest request) {
        mapper.lockProject(userId, projectId).orElseThrow(BusinessException::notFound);
        if (request.expectedRevision() != null && !request.expectedRevision().equals(revision(userId, projectId))) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "画布已更新，请刷新后再保存");
        }
        ProjectRow project = projects.get(userId, projectId);
        var source = sources.load(userId, project);
        VideoElement element = source.elements().stream().filter(e -> e.id().equals(elementId)).findFirst().orElse(null);
        if(element==null && "CREATION".equals(source.source())) element=ElementCanvasSourceService.legacyElement(elementId);
        if (element == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "当前画布里没有这个元素，请刷新画布");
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
            // A project-local exclusion is reversible and applies only to later plans.
            // Reference reports, confirmed plans, frozen task inputs and media stay intact.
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
        mapper.upsert(new ElementBindingRow(projectId, elementId, source.analysisId(), element.type(), action, assetId,
                profileId, text, null), clock.instant());
        projects.touch(projectId);
        return view(userId, projectId);
    }

    /**
     * 供 Agent 生成方案读取的替换清单：每个元素的处理方式与可直接写进 assetIds 的素材 ID。
     * 没有画布选择的项目返回 null，不改变原有方案流程。
     */
    public Map<String, Object> brief(long userId, long projectId) {
        return brief(view(userId, projectId));
    }

    public Map<String, Object> brief(CanvasView canvas) {
        if (canvas.elements().stream().anyMatch(ElementView::stale)) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "参考分析已更新，请在元素画布重新确认旧版本设置后再生成方案");
        }
        if (canvas.elements().stream().allMatch(v -> "KEEP".equals(v.action()) && Set.of("PLACEHOLDER","REFERENCE").contains(v.origin()))) return null;
        List<Map<String, Object>> items = new ArrayList<>();
        for (ElementView v : canvas.elements()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", v.element().id());
            item.put("type", v.element().type());
            item.put("name", v.element().name());
            item.put("original", v.element().description());
            item.put("shots", v.element().shots());
            item.put("action", v.action());
            item.put("descriptionRole","REPLACE".equals(v.action())?"SOURCE_EVIDENCE_ONLY":"ORIGINAL_ELEMENT");
            item.put("requirementScope",replacementScope(v));
            item.put("origin",v.origin());
            item.put("assetIds",v.assets().stream().map(ElementAsset::id).toList());
            item.put("planVersionId",v.planVersionId());
            item.put("shotIds",v.shotIds());
            if (v.replacement() != null) {
                item.put("replacement", v.replacement());
            }
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", canvas.source());
        out.put("projectMode", canvas.projectMode());
        out.put("analysisId", canvas.analysis() == null ? null : canvas.analysis().id());
        out.put("planId", canvas.planId());
        out.put("planVersionNo", canvas.planVersionNo());
        out.put("elements", items);
        out.put("intentPolicy",planningIntent(canvas));
        out.put("rule", "CREATION".equals(canvas.source())
                ? "这些元素是本项目已整理的人物、场景或其他创作要求，不是参考视频分析事实。每个稳定ID代表独立元素；同一元素多张素材是多角度，不代表多人。"
                        + "MODEL/USER来源的KEEP沿用已保存描述及assetIds，PLACEHOLDER的KEEP才表示未指定；REPLACE优先按replacement，REMOVE表示不使用。"
                        + "shotIds与planVersionId限定到精确版本，不把旧版本的镜头关系套到新方案。"
                        + "结合用户当前要求及已选风格规则安排剧情与镜头；人物／商品／场景素材只在实际出现该元素的镜头写入 replacement.assetIds，"
                        + "不要因 shots 为空虚构该元素出现在全部镜头。剧情和口播按 replacement.text 编写；音乐、音效使用选定音频。"
                        + "没有方案时先生成可编辑方案，有方案时据此修改新版本；保留用户其他整体要求。"
                : "按参考视频的镜头顺序与节奏逐镜改写：KEEP在与明确替换不冲突的独立元素范围内保留；REPLACE 用 replacement 替换——人物／商品／场景把"
                + " replacement.assetIds 写进出现该元素的每个镜头的 assetIds，剧情用 replacement.text 改写对应段落，口播用新文案"
                + "（音频素材则作为成片口播）；REMOVE 在对应镜头中去掉该元素。被替换元素的原描述仅作参考证据，不能成为新提示词的外观要求。"
                + "intentPolicy明确人物／场景整套外观优先级；未单独指定的原服装或原布景不能覆盖替换素材，独立展示的商品仍按自身设置保留。");
        return out;
    }

    /** KEEP is the default/reset state; this API never records it as a new explicit wardrobe instruction. */
    public Map<String,Object> planningIntent(CanvasView view){
        var replacements=view.elements().stream().filter(e->"REPLACE".equals(e.action())).map(e->{
            var item=new LinkedHashMap<String,Object>();item.put("elementId",e.element().id());item.put("type",e.element().type());
            item.put("scope",replacementScope(e));item.put("assetIds",e.replacement()==null?List.of():e.replacement().assetIds());
            item.put("text",e.replacement()==null?null:e.replacement().text());return item;
        }).toList();
        return Map.of("replacements",replacements,"keepStateMeaning","DEFAULT_OR_RESET_NOT_A_NEW_EXPLICIT_APPEARANCE_INSTRUCTION",
                "authorityOrder",List.of("用户本轮明确指令和单独指定的元素替换","人物或场景替换素材的完整固有外观","与替换兼容的独立KEEP元素","原片观察描述"),
                "wholeAppearanceRule","CHARACTER替换覆盖人物身份、发型、体态和素材中自带服装；SCENE替换覆盖空间、背景、布景与固有装饰。旧描述仅作源证据。"
                        +"默认KEEP不是重新指定原服装或原装饰：这些附属原外观与整体替换冲突时让位于替换素材，不要把原外观再强加到新素材。"
                        +"用户明确要求另用服装／装饰，或单独REPLACE的商品，按明确要求处理；清楚作为独立展示／售卖对象的KEEP商品继续保留，不能把全部商品一概删掉。"
                        +"素材未看图时仅写按该素材完整外观，不凭原分析或文件名补造新外观；原动作顺序、镜头节奏和安全的运动目标仍保留。",
                "frozenIntent","本清单按当前画布动作及素材ID冻结；参考描述、历史错误方案和验收意见不是新的用户选择，不能改写这些动作或素材ID。");
    }
    private static String replacementScope(ElementView view){
        if(!"REPLACE".equals(view.action()))return "PRESERVE_COMPATIBLE_INDEPENDENT_ELEMENT";
        return switch(view.element().type()){case "CHARACTER","SCENE"->"WHOLE_INTRINSIC_APPEARANCE";default->"EXPLICIT_ELEMENT_REPLACEMENT";};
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

    /** 合成只能读取当前画布来源、元素类型与分析版本都匹配的设置。 */
    public List<ElementBindingRow> effectiveBindings(long userId, long projectId) {
        ProjectRow project = projects.get(userId, projectId);
        var source = sources.load(userId, project);
        Map<String, VideoElement> elements = source.elements().stream().collect(Collectors.toMap(VideoElement::id,
                Function.identity()));
        List<ElementBindingRow> effective=new ArrayList<>(mapper.list(projectId).stream().filter(b -> elements.containsKey(b.elementId()))
                .filter(b -> matchesSource(source, elements.get(b.elementId()), b))
                .filter(b -> Objects.equals(source.analysisId(), b.analysisId())).toList());
        Set<String> overridden=effective.stream().map(ElementBindingRow::elementId).collect(Collectors.toSet());
        for(var entry:source.metadata().values()) {
            var element=entry.element();
            if(overridden.contains(element.id()) || !Set.of("VOICE","MUSIC","SFX").contains(element.type())) continue;
            for(var asset:entry.assets()) {
                if("TEXT".equals(asset.assetType())) continue;
                effective.add(new ElementBindingRow(projectId,element.id(),null,element.type(),"REPLACE",asset.id(),null,
                        element.description(),null));
            }
        }
        return List.copyOf(effective);
    }

    private static boolean matchesSource(ElementCanvasSourceService.Source source, VideoElement element,
            ElementBindingRow binding) {
        return element.type().equals(binding.elementType())
                && ("REFERENCE".equals(source.source()) ? binding.analysisId() != null : binding.analysisId() == null);
    }
}
