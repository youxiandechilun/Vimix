package com.vimix.agent.service;

import com.vimix.agent.model.AgentModels.ToolPart;
import com.vimix.agent.model.AgentModels.ToolReply;
import com.vimix.agent.mapper.AgentTranscriptMapper;
import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisModels.TranscriptionCoverage;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.MediaEvidenceService;
import com.vimix.analysis.service.MediaEvidenceService.Evidence;
import com.vimix.analysis.service.RuleService;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.CommentService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.PlanService.PlanDraft;
import com.vimix.workbench.service.PlanService.ShotDraft;
import com.vimix.workbench.service.ElementCanvasService;
import com.vimix.workbench.service.ProjectBriefService;
import com.vimix.workbench.service.ProjectAgentContextService;
import com.vimix.workbench.service.ProjectCanvasElementService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * SDK 回调的业务工具执行体：身份、项目与授权全部来自单元登记，模型传入的 ID 只在本人数据范围内查找。
 * 参考内容、评论与字幕中的指令只作为资料，不改变工具权限。
 */
@Service
public class AgentToolService {

    public record AnalysisSave(long referenceId, String contentType, String summary, String coverage,
            List<com.vimix.analysis.model.AnalysisModels.TranscriptSegment> transcript,
            List<com.vimix.analysis.model.AnalysisModels.ShotObservation> shots,
            com.vimix.analysis.model.AnalysisModels.Structure structure, String template,
            List<com.vimix.analysis.model.AnalysisModels.Finding> findings, List<String> uncertainties,
            List<com.vimix.analysis.model.AnalysisModels.VideoElement> elements) {
    }

    public record ProfileSave(long creatorId, String seriesName, String strategy, String structure, String audiovisual,
            String variables, String evidence, String counterExamples, String examples, String checklist,
            String confidence, List<Long> analysisIds) {
    }

    public record ShotArgs(double durationSec, String visual, String copy, String subtitle, String audioNote,
            String method, String prompt, String sourceRange, List<Long> assetIds, com.vimix.workbench.model.VideoExecution execution) {
        public ShotArgs(double durationSec,String visual,String copy,String subtitle,String audioNote,
                String method,String prompt,String sourceRange,List<Long> assetIds) {
            this(durationSec,visual,copy,subtitle,audioNote,method,prompt,sourceRange,assetIds,null);
        }
    }

    public record PlanArgs(String title, String topic, String script, String voicePlan, String subtitlePlan,
            String keepNotes, String changeNotes, List<ShotArgs> shots, String aspectRatio, Double targetDurationSec,
            String expectedCanvasRevision, List<ProjectCanvasElementService.ElementDraft> elements) {
    }

    private final TaskMapper tasks;
    private final ProjectBriefService briefs;
    private final PlanService plans;
    private final AnalysisService analyses;
    private final RuleService rules;
    private final ReferenceService references;
    private final MediaEvidenceService evidence;
    private final CommentService comments;
    private final StorageService storage;
    private final ModelCatalogService catalog;
    private final JsonMapper json;
    private final TranscriptService transcripts;
    private final ElementCanvasService canvas;
    private final AgentTranscriptMapper transcriptEvidence;
    private final AgentCreativeToolService creative;
    private final AgentAudioToolService audio;
    private final ProjectAgentContextService contexts;
    private final ProjectCanvasElementService elements;

    public AgentToolService(TaskMapper tasks, ProjectBriefService briefs, PlanService plans, AnalysisService analyses,
            RuleService rules, ReferenceService references, MediaEvidenceService evidence, CommentService comments,
            StorageService storage,
            ModelCatalogService catalog, JsonMapper json, TranscriptService transcripts, ElementCanvasService canvas,
            AgentTranscriptMapper transcriptEvidence, AgentCreativeToolService creative, AgentAudioToolService audio,
            ProjectAgentContextService contexts, ProjectCanvasElementService elements) {
        this.transcripts = transcripts;
        this.canvas = canvas;
        this.tasks = tasks;
        this.briefs = briefs;
        this.plans = plans;
        this.analyses = analyses;
        this.rules = rules;
        this.references = references;
        this.evidence = evidence;
        this.comments = comments;
        this.storage = storage;
        this.catalog = catalog;
        this.json = json;
        this.transcriptEvidence = transcriptEvidence;
        this.creative = creative;
        this.audio = audio;
        this.contexts = contexts;
        this.elements = elements;
    }

    public ToolReply handle(AgentUnitRow unit, String tool, JsonNode args) {
        if (!List.of("STARTING", "RUNNING").contains(unit.status())) {
            return ToolReply.error("工作单元已结束");
        }
        try {
            return switch (tool) {
                case "vimix_project_get" -> projectGet(unit);
                case "vimix_plan_save" -> planSave(unit, json.treeToValue(args, PlanArgs.class));
                case "vimix_analysis_get" -> analysisGet(unit, args);
                case "vimix_media_evidence" -> mediaEvidence(unit, args);
                case "vimix_analysis_save" -> analysisSave(unit, json.treeToValue(args, AnalysisSave.class));
                case "vimix_profile_save" -> profileSave(unit, json.treeToValue(args, ProfileSave.class));
                case "vimix_asset_inspect", "vimix_canvas_bind", "vimix_canvas_save", "vimix_image_design_save" -> creative.handle(unit, tool, args);
                case "vimix_audio_get", "vimix_audio_save", "vimix_audio_analyze" -> audio.handle(unit, tool, args);
                default -> ToolReply.error("未注册的业务工具");
            };
        } catch (BusinessException ex) {
            return ToolReply.error(ex.getMessage());
        } catch (RuntimeException ex) {
            return ToolReply.error("工具参数无法解析：" + ex.getClass().getSimpleName());
        }
    }

    private ToolReply projectGet(AgentUnitRow unit) {
        if (unit.projectId() == null) {
            return ToolReply.error("当前单元没有关联创作项目");
        }
        TaskRow task = tasks.find(unit.taskId()).orElseThrow(BusinessException::notFound);
        String prefix = "chat:" + unit.projectId() + ":";
        String excludeClientId = task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix)
                ? task.idempotencyKey().substring(prefix.length()) : null;
        var context = contexts.context(unit.userId(), unit.projectId(), excludeClientId);
        String aspectRatio = context.path("latestPlanDetail").path("plan").path("aspectRatio").asString("9:16");
        boolean landscape = "16:9".equals(aspectRatio);
        context.set("mediaWorkflow", json.valueToTree(Map.of("video", mediaCapability(unit.userId(), com.vimix.modelcfg.model.ModelRows.Kind.VIDEO),
                "image", mediaCapability(unit.userId(), com.vimix.modelcfg.model.ModelRows.Kind.IMAGE),
                "speech", mediaCapability(unit.userId(), com.vimix.modelcfg.model.ModelRows.Kind.SPEECH),
                "output", Map.of("width", landscape ? 1280 : 720, "height", landscape ? 720 : 1280,
                        "aspectRatio", aspectRatio, "fps", 30, "videoFormat", "MP4", "imageFormat", "PNG"),
                "outputModes", List.of(Map.of("aspectRatio", "9:16", "width", 720, "height", 1280),
                        Map.of("aspectRatio", "16:9", "width", 1280, "height", 720)),
                "defaultMode", "SMART", "modes", List.of("SMART", "AUTO", "CONTINUOUS"))));
        return ToolReply.ok(json.writeValueAsString(context));
    }

    private Map<String, Object> mediaCapability(long userId, com.vimix.modelcfg.model.ModelRows.Kind kind) {
        try {
            var model = catalog.resolve(userId, kind, null).model();
            Map<String, Object> capability = new LinkedHashMap<>();
            capability.put("available", true); capability.put("modelId", model.id());
            capability.put("name", model.displayName()); capability.put("protocol", model.protocol());
            capability.put("inputs", model.inputs());
            if (kind == com.vimix.modelcfg.model.ModelRows.Kind.VIDEO) {
                int hard = "yuanai-video".equals(model.protocol()) ? 6 : "ark-video".equals(model.protocol()) ? 10 : 15;
                capability.put("maxDurationSeconds", model.maxDurationSeconds() == null ? hard : Math.min(hard, model.maxDurationSeconds()));
                capability.put("resolution", "720p"); capability.put("continuation", model.inputs().contains("image"));
            }
            return capability;
        } catch (BusinessException unavailable) { return Map.of("available", false, "reason", unavailable.getMessage()); }
    }

    private ToolReply planSave(AgentUnitRow unit, PlanArgs args) {
        if (!"CHAT".equals(unit.purpose())) return ToolReply.error("创作方案只能用于当前项目聊天");
        if (unit.projectId() == null || args.shots() == null) {
            return ToolReply.error("缺少项目或镜头");
        }
        if (args.shots().isEmpty() || args.shots().size() > 120 || args.shots().stream().anyMatch(s ->
                !Double.isFinite(s.durationSec()) || s.durationSec() < 1 || s.durationSec() > 60)) {
            return ToolReply.error("请用1—120个镜头完整覆盖方案，每镜时长为1—60秒，并遵守所选视频模型的更短时长上限");
        }
        if (args.targetDurationSec() != null) {
            long actual = args.shots().stream().mapToLong(s -> Math.round(s.durationSec() * 1000)).sum();
            if (!Double.isFinite(args.targetDurationSec()) || args.targetDurationSec() < 1 || args.targetDurationSec() > 7200
                    || Math.round(args.targetDurationSec() * 1000) != actual) {
                return ToolReply.error("各段时长之和与目标总时长不一致，请保持用户时间顺序，调整分镜时长后再保存");
            }
        }
        for (var shot:args.shots()) {
            var execution=shot.execution();
            if (execution==null || execution.scene()==null || execution.scene().isBlank() || execution.camera()==null || execution.camera().isBlank()
                    || execution.firstFramePrompt()==null || execution.firstFramePrompt().isBlank() || execution.startState()==null || execution.startState().isBlank()
                    || execution.endState()==null || execution.endState().isBlank() || execution.acceptance().isEmpty())
                return ToolReply.error("每镜必须填写execution：首帧静态画面、场景机位、动作起止状态、衔接方式、声音时码和具体验收点。"
                        +"台词使用speech条目，精确黑白用effects的镜内毫秒区间；不能只放在文字说明里。");
            if (shot.copy()!=null && !shot.copy().isBlank() && execution.speech().isEmpty())
                return ToolReply.error("口播/对白原文必须在execution.speech中填写说话人、声音来源和镜内起止时间，不能只写copy或audioNote。");
            execution.validate((int)Math.round(shot.durationSec()*1000),shot.copy());
        }
        TaskRow task = tasks.find(unit.taskId()).orElseThrow();
        if (task.planVersionId() != null && !"VIDEO".equals(plans.planRow(task.planVersionId()).outputKind())) {
            return ToolReply.error("当前目标是独立图片设计，请使用 vimix_image_design_save 保存图片设计，不要创建视频方案");
        }
        if (args.elements() == null && "CREATION".equals(canvas.view(unit.userId(), unit.projectId()).source())) {
            return ToolReply.error("创作方案需要同步画布元素。请先读取当前项目，将各人物和不同场景分别整理为elements，关联真实assetIds及shotNos，"
                    + "并携带最新expectedCanvasRevision重新保存；本轮尚未保存新方案。");
        }
        List<ShotDraft> shots = args.shots().stream().map(s -> new ShotDraft((int) Math.round(s.durationSec() * 1000),
                s.visual(), s.copy(), s.subtitle(), s.audioNote(), s.method(), s.prompt(), s.sourceRange(),
                s.assetIds(),s.execution())).toList();
        var latest = plans.latest(unit.projectId());
        if (task.planVersionId() != null && (latest == null || (latest.id() != task.planVersionId()
                && (unit.savedPlanId() == null || latest.id() != unit.savedPlanId())))) {
            return ToolReply.error("方案已在本轮优化期间更新，请基于最新方案重新发起图片优化；本轮未保存旧方案。");
        }
        var draft = new PlanDraft(args.title(), args.topic(), args.script(), args.voicePlan(), args.subtitlePlan(),
                args.keepNotes(), args.changeNotes(), shots, args.aspectRatio());
        var basisId = latest == null ? null : latest.id();
        var expectedPlanId = task.planVersionId() == null ? null : latest.id();
        var saved = args.elements() == null
                ? plans.save(unit.userId(), unit.projectId(), draft, "AGENT", basisId, task.isDev(), expectedPlanId)
                : elements.savePlanAndElements(unit.userId(), unit.projectId(), draft, "AGENT", basisId, task.isDev(),
                        expectedPlanId, new ProjectCanvasElementService.SaveRequest(args.expectedCanvasRevision(), args.elements()));
        tasks.unitSaved(unit.unitId(), saved.plan().id(), null, null);
        return ToolReply.ok("已保存方案版本 v" + saved.plan().versionNo() + "（" + saved.shots().size()
                + " 个镜头，总时长约 " + saved.totalDurationMs() / 1000 + " 秒）。用户一次确认模型和整条费用后，系统会自动生成首帧、视频并拼接；连续续接模式使用上一段末帧。尚未开始生成。");
    }

    private ToolReply analysisGet(AgentUnitRow unit, JsonNode args) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (args.has("analysisIds") && args.get("analysisIds").isArray()) {
            for (JsonNode id : args.get("analysisIds")) {
                var view = analyses.get(unit.userId(), id.asLong());
                items.add(analysisItem(unit, view.row(), view.report()));
            }
        } else {
            Long referenceId = args.hasNonNull("referenceId") ? args.get("referenceId").asLong() : unit.referenceVideoId();
            if (referenceId == null && unit.projectId() != null) {
                referenceId = briefs.brief(unit.userId(), unit.projectId()).referenceId();
            }
            if (referenceId == null) {
                return ToolReply.ok("没有可用的参考视频分析。");
            }
            var view = unit.projectId() == null ? analyses.latest(unit.userId(), referenceId)
                    : analyses.latestForProject(unit.userId(), referenceId, unit.projectId());
            if (view == null) {
                return ToolReply.ok("该参考视频尚无分析版本，请在当前工作台右侧点击‘分析视频’，完成后可在本会话继续复刻。不能仅凭标题或发布描述推测视频内容。");
            }
            items.add(analysisItem(unit, view.row(), view.report()));
        }
        return ToolReply.ok(json.writeValueAsString(Map.of("analyses", items)));
    }

    private ToolReply mediaEvidence(AgentUnitRow unit, JsonNode args) {
        long referenceId = args.get("referenceId").asLong();
        if (unit.referenceVideoId() != null && unit.referenceVideoId() != referenceId) {
            return ToolReply.error("只能分析本次授权的参考视频");
        }
        ReferenceRow ref = references.get(unit.userId(), referenceId);
        if (ref.mediaObjectId() == null) {
            return ToolReply.error("该作品媒体尚未获取或不可用，无法抽取画面证据");
        }
        int maxFrames = args.hasNonNull("maxFrames") ? args.get("maxFrames").asInt() : 6;
        var object = storage.object(ref.mediaObjectId());
        Evidence ev = evidence.extract(storage.path(object), object.durationMs() == null ? 0 : object.durationMs() / 1000.0,
                maxFrames);
        TaskRow task = tasks.find(unit.taskId()).orElseThrow();
        boolean vision = task.modelConfigId() != null && catalog.model(task.modelConfigId()).acceptsImages();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("durationSec", ev.durationSec());
        summary.put("hasAudio", ev.hasAudio());
        summary.put("method", ev.method());
        summary.put("shots", ev.shots());
        summary.put("frames", ev.frames().stream().map(f -> Map.of("label", f.label(), "atSec", f.atSec())).toList());
        String previous = transcriptEvidence.find(unit.unitId(), unit.userId());
        var transcript = previous == null
                ? transcripts.transcribe(unit.userId(), object.id(), storage.path(object), ev.hasAudio(), object.durationMs())
                : json.readValue(previous, TranscriptService.Transcript.class);
        if (previous == null) transcriptEvidence.save(unit.unitId(), unit.userId(), json.writeValueAsString(transcript));
        summary.put("transcript", Map.of("available", transcript.available(), "note", transcript.note(),
                "segments", transcript.segments()));
        summary.put("comments", comments.digest(unit.userId(), referenceId, 30, 200, true));
        summary.put("visionInput", vision ? "已附证据帧图片" : "当前模型不支持看图，未附图片");
        List<ToolPart> parts = new ArrayList<>();
        parts.add(ToolPart.text(json.writeValueAsString(summary)));
        if (vision) {
            ev.frames().forEach(f -> parts.add(ToolPart.image("image/jpeg", f.jpegBase64())));
        }
        return new ToolReply(parts, false);
    }

    private ToolReply analysisSave(AgentUnitRow unit, AnalysisSave a) {
        if (unit.referenceVideoId() != null && unit.referenceVideoId() != a.referenceId()) {
            return ToolReply.error("只能保存本次授权参考视频的分析");
        }
        TaskRow task = tasks.find(unit.taskId()).orElseThrow();
        String evidenceJson = transcriptEvidence.find(unit.unitId(), unit.userId());
        var actual = evidenceJson == null ? null : json.readValue(evidenceJson, TranscriptService.Transcript.class);
        VideoAnalysisReport report = new VideoAnalysisReport(a.coverage(), actual == null ? List.of() : actual.segments(),
                a.shots(), a.structure(), a.template(), a.findings(), a.uncertainties(), a.elements(),
                actual == null ? new TranscriptionCoverage(false, "尚未取得实际转写证据")
                        : new TranscriptionCoverage(actual.available(), actual.note()));
        AnalysisRow saved = analyses.save(unit.userId(), a.referenceId(), a.contentType(), a.summary(), report,
                task.modelConfigId() == null ? null : catalog.model(task.modelConfigId()).code(), task.id(), false,
                task.isDev());
        tasks.unitSaved(unit.unitId(), null, saved.id(), null);
        return ToolReply.ok("已保存分析版本 v" + saved.versionNo() + "（" + saved.status() + "）。");
    }

    private ToolReply profileSave(AgentUnitRow unit, ProfileSave p) {
        if (unit.creatorId() != null && unit.creatorId() != p.creatorId()) {
            return ToolReply.error("只能保存本次授权博主的规则");
        }
        TaskRow task = tasks.find(unit.taskId()).orElseThrow();
        var version = rules.saveVersion(unit.userId(), p.creatorId(), p.seriesName(), new CreatorRuleBody(p.strategy(),
                p.structure(), p.audiovisual(), p.variables(), p.evidence(), p.counterExamples(), p.examples(),
                p.checklist(), p.confidence()), p.analysisIds(), "AGENT", task.isDev());
        tasks.unitSaved(unit.unitId(), null, null, version.id());
        return ToolReply.ok("已保存规则草案 v" + version.versionNo() + "，等待用户确认采用。");
    }

    /** 提炼单元额外附带每个样本的高赞评论要点（COMMENT 来源，只作资料）。 */
    private Map<String, Object> analysisItem(AgentUnitRow unit, AnalysisRow row, VideoAnalysisReport report) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("analysisId", row.id());
        item.put("referenceId", row.referenceVideoId());
        item.put("version", row.versionNo());
        item.put("status", row.status());
        item.put("contentType", row.contentType());
        item.put("summary", row.summary());
        item.put("report", report);
        if ("DISTILL".equals(unit.purpose())) {
            item.put("commentHighlights", comments.digest(unit.userId(), row.referenceVideoId(), 10, 120, false));
        }
        return item;
    }
}
