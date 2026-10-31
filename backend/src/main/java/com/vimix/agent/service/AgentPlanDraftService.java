package com.vimix.agent.service;

import com.vimix.agent.mapper.AgentPlanDraftMapper;
import com.vimix.agent.model.AgentModels.ToolReply;
import com.vimix.agent.service.AgentToolService.PlanArgs;
import com.vimix.agent.service.AgentToolService.ShotArgs;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.service.ElementCanvasService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Durable ordered pages; only a validated final page publishes one complete plan. */
@Service
public class AgentPlanDraftService {
    private static final List<String> METADATA = List.of("title", "topic", "script", "voicePlan", "subtitlePlan",
            "keepNotes", "changeNotes", "aspectRatio", "targetDurationSec", "expectedCanvasRevision");
    private final AgentPlanDraftMapper drafts;
    private final ProjectMapper projects;
    private final TaskMapper tasks;
    private final ElementCanvasService canvas;
    private final JsonMapper json;
    private com.vimix.workbench.mapper.AutomaticVideoRepairMapper automaticRepairs;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void configureAutomaticRepairs(com.vimix.workbench.mapper.AutomaticVideoRepairMapper automaticRepairs) {
        this.automaticRepairs=automaticRepairs;
    }

    public AgentPlanDraftService(AgentPlanDraftMapper drafts, ProjectMapper projects, TaskMapper tasks,
            ElementCanvasService canvas, JsonMapper json) {
        this.drafts = drafts; this.projects = projects; this.tasks = tasks; this.canvas = canvas; this.json = json;
    }

    @Transactional
    public ToolReply save(AgentUnitRow supplied, JsonNode input, Function<PlanArgs, ToolReply> finalizePlan) {
        if (!"CHAT".equals(supplied.purpose()) || supplied.projectId() == null) throw bad("分批方案仅用于当前项目聊天");
        projects.lock(supplied.projectId()).filter(project -> project.userId() == supplied.userId())
                .orElseThrow(BusinessException::notFound);
        var task = tasks.lockTask(supplied.taskId()).orElseThrow(BusinessException::notFound);
        var unit = tasks.lockUnit(supplied.unitId()).orElseThrow(BusinessException::notFound);
        if (unit.userId() != supplied.userId() || unit.taskId() != task.id()
                || !Objects.equals(unit.projectId(), supplied.projectId()) || !"CHAT".equals(unit.purpose())
                || task.userId() != unit.userId() || !Objects.equals(task.projectId(), unit.projectId())
                || !"CHAT".equals(task.taskType()) || !"RUNNING".equals(task.status())
                || !List.of("STARTING", "RUNNING").contains(unit.status()))
            throw bad("本轮已停止或项目不符，不能继续写入方案草稿");
        if (input == null || !input.isObject() || !input.path("startShot").isIntegralNumber()
                || !input.path("finalBatch").isBoolean()) throw bad("分批方案需填写startShot和finalBatch");
        int start = input.path("startShot").asInt();
        boolean last = input.path("finalBatch").asBoolean();
        String frozenRepair=automaticRepairs==null ? null : automaticRepairs.contextForPlanTask(task.id());
        JsonNode repair=frozenRepair==null ? null : json.readTree(frozenRepair);
        if(repair!=null) {
            int limit=repair.path("maxShots").asInt();
            if(limit<1 || limit>120 || repair.path("targetDurationMs").asLong()<1000
                    || repair.path("maxShotDurationMs").asLong()<1000)
                throw bad("自动修复约束不完整，不能另建付费镜头");
            if(input.hasNonNull("resumeFromUnitId") || input.hasNonNull("elements"))
                throw bad("自动修复须按已确认画布重新保存完整方案，不能恢复旧草稿或改写画布元素");
            if(limit<=12 && (start!=1 || !last))
                throw bad("本次自动修复最多"+limit+"镜，须从startShot=1且finalBatch=true一次保存完整方案");
            if(!repair.path("expectedCanvasRevision").asString().equals(canvas.view(unit.userId(),unit.projectId()).revision()))
                throw bad("自动修复期间画布已变化，请重新确认；不能使用旧授权覆盖新设定");
        }
        if (start < 1 || start > 120) throw bad("startShot需为1至120的连续镜头序号");
        String resumeFrom = input.hasNonNull("resumeFromUnitId") ? input.path("resumeFromUnitId").asString() : null;
        if (resumeFrom != null && (!input.path("resumeFromUnitId").isString()
                || !resumeFrom.matches("[A-Za-z0-9_-]{8,64}"))) throw bad("恢复来源单元无效");
        var raw = ((ObjectNode) input).deepCopy(); raw.remove("startShot"); raw.remove("finalBatch"); raw.remove("resumeFromUnitId");
        PlanArgs parsed = json.treeToValue(raw, PlanArgs.class);
        if (parsed.shots() == null || parsed.shots().isEmpty() || parsed.shots().size() > 12)
            throw bad("每批需包含1至12个完整镜头");
        List<ShotArgs> page = parsed.shots().stream().map(AgentPlanDraftService::normalize).toList();
        page.forEach(AgentPlanDraftService::validate);
        Double normalizedTarget = parsed.targetDurationSec();
        if (normalizedTarget != null && Double.isFinite(normalizedTarget))
            normalizedTarget = Math.round(normalizedTarget * 1000) / 1000.0;
        PlanArgs normalized = new PlanArgs(parsed.title(), parsed.topic(), parsed.script(), parsed.voicePlan(),
                parsed.subtitlePlan(), parsed.keepNotes(), parsed.changeNotes(), page, parsed.aspectRatio(),
                normalizedTarget, parsed.expectedCanvasRevision(), parsed.elements());
        ObjectNode request = json.valueToTree(normalized);
        request.put("startShot", start); request.put("finalBatch", last);
        String stored = drafts.find(unit.unitId(), unit.userId());
        ObjectNode state = stored == null ? null : (ObjectNode) json.readTree(stored);
        if (state == null && resumeFrom != null) {
            state = resumable(unit.userId(), unit.projectId(), resumeFrom).deepCopy();
            int next = shots(state).size() + 1;
            if (start != next) throw bad("恢复方案须从startShot=" + next + "继续，不能重写已保存镜头");
            state.put("resumedFromUnitId", resumeFrom);
        } else if (state != null && resumeFrom != null
                && !resumeFrom.equals(state.path("resumedFromUnitId").asString())) {
            throw bad("本轮已有方案草稿，不能更换恢复来源");
        }
        if (state != null) {
            for (JsonNode previous : state.path("pages")) {
                if (previous.path("startShot").asInt() != start) continue;
                if (!previous.equals(request)) throw bad("该镜头批次已保存但内容不同，请保留原批次并从nextStartShot继续");
                return reply(unit, state, state.path("complete").asBoolean());
            }
            if (state.path("complete").asBoolean()) throw bad("完整方案已经保存，不再追加镜头");
        }
        if (state == null) {
            if (start != 1) throw bad("第一批须从startShot=1开始");
            if (parsed.title() == null || parsed.title().isBlank()) throw bad("第一批须填写方案标题");
            if (parsed.targetDurationSec() == null || !Double.isFinite(parsed.targetDurationSec())
                    || parsed.targetDurationSec() < 1 || parsed.targetDurationSec() > 7200)
                throw bad("第一批须填写完整目标总时长targetDurationSec（1至7200秒）");
            var view = canvas.view(unit.userId(), unit.projectId());
            if (parsed.expectedCanvasRevision() != null && !parsed.expectedCanvasRevision().equals(view.revision()))
                throw bad("画布已更新，请读取最新项目后从第一批重新准备");
            state = json.createObjectNode(); state.put("version", 1); state.put("complete", false);
            var metadata = request.deepCopy(); metadata.remove("shots"); metadata.remove("startShot"); metadata.remove("finalBatch");
            metadata.put("expectedCanvasRevision", view.revision());
            state.set("metadata", metadata); state.putArray("pages");
        } else {
            for (String key : METADATA) {
                JsonNode value = request.get(key);
                if (value != null && !value.isNull() && !value.equals(state.path("metadata").path(key)))
                    throw bad("首批方案信息已冻结，后续批次请省略" + key + "（首批为空也不能改写）；仅提交后续镜头");
            }
            if (!last && request.hasNonNull("elements")
                    && !request.path("elements").equals(state.path("metadata").path("elements")))
                throw bad("完整画布元素与镜头映射请在最后一批一次提交，不能在中间批次更改");
        }
        List<ShotArgs> all = shots(state);
        if (start != all.size() + 1) throw bad("镜头批次必须连续，请从startShot=" + (all.size() + 1) + "继续");
        all.addAll(page);
        if(repair!=null) validateRepair(repair,normalized,all,last);
        if (all.size() > 120) throw bad("完整方案最多120个镜头");
        long millis = millis(all);
        long target = Math.round(state.path("metadata").path("targetDurationSec").asDouble() * 1000);
        if (millis > target) throw bad("已保存镜头总时长将超过完整目标，请修正本批时长后重试");
        if (millis == target && !last) throw bad("本批已覆盖完整目标，请将本批finalBatch设为true后重试");
        ((ArrayNode) state.path("pages")).add(request);
        if (last) {
            if (millis != target) throw bad("最后一批不能保存半案：各镜时长之和必须精确覆盖targetDurationSec");
            if (!state.path("metadata").path("expectedCanvasRevision").asString()
                    .equals(canvas.view(unit.userId(), unit.projectId()).revision()))
                throw bad("画布在分批编排期间已更新，草稿保留；请按最新设置重新准备方案，不能覆盖新画布");
            var full = ((ObjectNode) state.path("metadata")).deepCopy();
            full.set("shots", json.valueToTree(all));
            if (parsed.elements() != null) full.set("elements", json.valueToTree(parsed.elements()));
            if (!full.hasNonNull("script") || full.path("script").asString().isBlank())
                full.put("script", String.join("\n", all.stream().map(ShotArgs::copy)
                        .filter(value -> value != null && !value.isBlank()).toList()));
            ToolReply result = finalizePlan.apply(json.treeToValue(full, PlanArgs.class));
            if (result.isError()) throw bad(result.content().isEmpty() ? "完整方案未通过保存校验" : result.content().getFirst().text());
            state.put("complete", true);
        }
        if (drafts.save(unit.unitId(), unit.userId(), json.writeValueAsString(state)) != 1)
            throw bad("分镜草稿未能保存，本轮可能已停止");
        return reply(unit, state, last);
    }

    /** A bounded continuation hint, never all old pages or an automatic new authorization. */
    @Transactional(readOnly = true)
    public ObjectNode resumeContext(long userId, long projectId) {
        projects.find(userId, projectId).orElseThrow(BusinessException::notFound);
        String source = drafts.latestIncomplete(userId, projectId);
        if (source == null) return null;
        ObjectNode state;
        try { state = resumable(userId, projectId, source); }
        catch (BusinessException stale) { return null; }
        List<ShotArgs> all = shots(state);
        var result = json.createObjectNode(); result.put("unitId", source);
        result.set("metadata", state.path("metadata").deepCopy());
        result.put("savedShots", all.size()); result.put("durationSec", BigDecimal.valueOf(millis(all), 3));
        exactTimeline(result, state, all);
        result.put("nextStartShot", all.size() + 1);
        result.set("lastShots", json.valueToTree(all.subList(Math.max(0, all.size() - 2), all.size())));
        return result;
    }

    private ObjectNode resumable(long userId, long projectId, String sourceId) {
        var source = tasks.unit(sourceId).filter(unit -> unit.userId() == userId && "CHAT".equals(unit.purpose())
                && Objects.equals(unit.projectId(), projectId)).orElseThrow(() -> bad("恢复来源不属于当前用户和项目"));
        var sourceTask = tasks.find(source.taskId()).orElseThrow(BusinessException::notFound);
        if (sourceTask.userId() != userId || !Objects.equals(sourceTask.projectId(), projectId)
                || !"CHAT".equals(sourceTask.taskType()) || !List.of("FAILED", "CANCELLED").contains(sourceTask.status()))
            throw bad("原方案任务尚未结束，不能另建恢复链");
        String raw = drafts.find(sourceId, userId);
        if (raw == null) throw bad("原任务没有可恢复的分镜草稿");
        var state = (ObjectNode) json.readTree(raw);
        if (state.path("complete").asBoolean() || shots(state).isEmpty()) throw bad("原方案已完成或没有已保存镜头");
        if (!state.path("metadata").path("expectedCanvasRevision").asString()
                .equals(canvas.view(userId, projectId).revision()))
            throw bad("原草稿的画布已变化，请依据当前设置重新准备方案");
        return state;
    }

    private ToolReply reply(AgentUnitRow unit, ObjectNode state, boolean complete) {
        List<ShotArgs> all = shots(state);
        long duration = millis(all);
        var result = json.createObjectNode(); result.put("draftSaved", true); result.put("savedShots", all.size());
        result.put("durationSec", BigDecimal.valueOf(duration, 3));
        result.set("targetDurationSec", state.path("metadata").path("targetDurationSec"));
        exactTimeline(result, state, all);
        result.put("nextStartShot", all.size() + 1); result.put("complete", complete);
        String message = complete ? "完整方案已保存，正在整理结果…"
                : "已保存 " + all.size() + " 个分镜 · " + number(duration) + " / "
                        + number(Math.round(state.path("metadata").path("targetDurationSec").asDouble() * 1000))
                        + " 秒，正在继续…";
        result.put("message", message); tasks.unitProgress(unit.unitId(), message);
        return ToolReply.ok(json.writeValueAsString(result));
    }

    /** Reuse the same integer timeline as final validation, avoiding float subtraction while continuing long plans. */
    private static void exactTimeline(ObjectNode result, ObjectNode state, List<ShotArgs> all) {
        long saved = millis(all);
        long target = Math.round(state.path("metadata").path("targetDurationSec").asDouble() * 1000);
        result.put("savedDurationMs", saved); result.put("targetDurationMs", target);
        result.put("remainingDurationMs", Math.max(0, target - saved));
    }

    private List<ShotArgs> shots(ObjectNode state) {
        List<ShotArgs> result = new ArrayList<>();
        for (JsonNode page : state.path("pages")) for (JsonNode shot : page.path("shots"))
            result.add(json.treeToValue(shot, ShotArgs.class));
        return result;
    }

    private static ShotArgs normalize(ShotArgs shot) {
        if (shot == null) throw bad("镜头不能为空");
        var execution = shot.execution();
        String copy = shot.copy();
        if (copy == null && execution != null && !execution.speech().isEmpty())
            copy = String.join("", execution.speech().stream().map(cue -> cue == null ? "" : cue.text()).toList());
        String audio = shot.audioNote();
        if (audio == null && execution != null && !execution.speech().isEmpty())
            audio = String.join("；", execution.speech().stream().map(cue -> cue == null ? "" : cue.speaker() + " "
                    + cue.source() + " " + cue.startMs() + "—" + cue.endMs() + "ms").toList());
        return new ShotArgs(shot.durationSec(), shot.visual() == null && execution != null ? execution.firstFramePrompt() : shot.visual(),
                copy, shot.subtitle(), audio, shot.method() == null ? "IMAGE_TO_VIDEO" : shot.method(), shot.prompt(),
                shot.sourceRange(), shot.assetIds(), execution);
    }

    private static void validate(ShotArgs shot) {
        if (!Double.isFinite(shot.durationSec()) || shot.durationSec() < 1 || shot.durationSec() > 60)
            throw bad("每镜时长须为1至60秒，并遵守所选模型的更短限制");
        if (!com.vimix.workbench.service.PlanService.METHODS.contains(shot.method())) throw bad("镜头生成方式无效");
        var e = shot.execution();
        if (e == null || blank(e.scene()) || blank(e.camera()) || blank(e.firstFramePrompt()) || blank(e.startState())
                || blank(e.endState()) || e.acceptance().isEmpty() || blank(shot.prompt()))
            throw bad("每镜须填写完整execution的场景、机位、静态首帧、动作起止与验收要求，以及prompt");
        if (!blank(shot.copy()) && e.speech().isEmpty()) throw bad("对白须填写execution.speech的原句与镜内时码");
        e.validate((int) Math.round(shot.durationSec() * 1000), shot.copy());
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static void validateRepair(JsonNode repair,PlanArgs input,List<ShotArgs> all,boolean last) {
        int limit=repair.path("maxShots").asInt();
        if(all.size()>limit) throw bad("自动修复最多"+limit+"个视频片段；连续动作阶段和证据帧不能各自拆成收费任务，请合并后重试");
        if(input.expectedCanvasRevision()!=null && !input.expectedCanvasRevision().equals(repair.path("expectedCanvasRevision").asString()))
            throw bad("自动修复的画布版本与原确认不一致");
        long target=repair.path("targetDurationMs").asLong();
        if(input.targetDurationSec()!=null && Math.round(input.targetDurationSec()*1000)!=target)
            throw bad("自动修复必须保留原确认完整时长，不得缩短或扩展原片");
        long boundary=0;
        var ends=new java.util.HashSet<Long>();
        for(var shot:all) {
            long duration=Math.round(shot.durationSec()*1000);
            if(duration>repair.path("maxShotDurationMs").asLong())
                throw bad("自动修复镜头超出原视频模型的单段时长上限");
            boundary+=duration; ends.add(boundary);
        }
        if(boundary>target || last && boundary!=target) throw bad("自动修复须精确覆盖原确认的完整时长");
        if(last) for(JsonNode cut:repair.path("physicalCutEndsMs"))
            if(cut.asLong()>0 && cut.asLong()<target && !ends.contains(cut.asLong()))
                throw bad("自动修复必须保留原参考真实切镜边界 "+cut.asLong()+"ms，不能将换镜画面合并成一次连续生成");
    }
    private static long millis(List<ShotArgs> shots) { return shots.stream().mapToLong(shot -> Math.round(shot.durationSec() * 1000)).sum(); }
    private static String number(long millis) { return BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString(); }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
