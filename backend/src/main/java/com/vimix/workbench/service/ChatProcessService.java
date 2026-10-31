package com.vimix.workbench.service;

import com.vimix.agent.mapper.AgentPlanDraftMapper;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.ChatStreamModels.*;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Bounded public process projection. Only committed unit-owned plan pages may be marked SAVED. */
@Service
public class ChatProcessService {
    public static final int MAX_JSON_CHARS = 131_072;
    public static final Set<String> LABELS = Set.of("正在连接模型", "正在思考", "正在生成回复", "正在编写分镜（未保存）",
            "正在保存分镜", "正在保存总体方案", "正在读取项目信息", "正在读取视频分析", "正在查看素材", "正在整理人物与场景", "正在更新画布",
            "正在读取音轨", "正在分析音频", "正在保存音轨", "正在准备图片设计", "正在读取创作规则", "正在保存视频分析",
            "正在保存创作规则", "正在获取视频证据", "模型正在自动重连", "本批输出未完成，草稿未保存",
            "本批参数未通过校验，草稿未保存", "本轮已完成", "本轮未完成", "本轮已停止");
    private static final JsonMapper FRAME_JSON = JsonMapper.builder().build();
    private final AgentPlanDraftMapper drafts;
    private final TaskMapper tasks;
    private final JsonMapper json;
    private PlanMapper plans;
    private ProjectMapper projects;

    public ChatProcessService(AgentPlanDraftMapper drafts, TaskMapper tasks, JsonMapper json) {
        this.drafts = drafts; this.tasks = tasks; this.json = json;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void configurePlans(PlanMapper plans, ProjectMapper projects) { this.plans = plans; this.projects = projects; }

    public static int serializedChars(ChatProcess process) {
        return process == null ? 4 : FRAME_JSON.writeValueAsString(process).length();
    }
    public static String serialize(ChatProcess process) { return FRAME_JSON.writeValueAsString(process); }

    /** Reject malformed host data before it reaches SSE or durable payloads. */
    public static void validate(ChatProcess process) {
        if (process == null) return;
        if (process.activities() == null || process.activities().size() > 64) throw bad();
        var ids = new HashSet<String>();
        for (var activity : process.activities()) {
            if (activity == null || !text(activity.id(), 100) || activity.id().isBlank() || !ids.add(activity.id())
                    || !text(activity.label(), 160) || !LABELS.contains(activity.label())
                    || !Set.of("RUNNING", "DONE", "FAILED").contains(activity.status() == null ? "" : activity.status())
                    || activity.elapsedMs() < 0 || activity.elapsedMs() > 86_400_000) throw bad();
        }
        var draft = process.draft();
        if (draft != null) {
            if (draft.title() != null && !text(draft.title(), 100)
                    || !duration(draft.targetDurationSec(), 7200, true) || draft.savedShots() < 0 || draft.savedShots() > 120
                    || !Double.isFinite(draft.durationSec()) || draft.durationSec() < 0 || draft.durationSec() > 7200
                    || draft.shots() == null || draft.shots().size() > 120) throw bad();
            var numbers = new HashSet<Integer>();
            for (var shot : draft.shots()) {
                if (shot == null || shot.shotNo() < 1 || shot.shotNo() > 120 || !numbers.add(shot.shotNo())
                        || !duration(shot.durationSec(), 60, true) || !text(shot.visual(), 1000) || !text(shot.action(), 1000)
                        || !text(shot.copy(), 1000) || !text(shot.subtitle(), 500) || !text(shot.audioNote(), 500)
                        || !Set.of("WRITING", "SAVED").contains(shot.state() == null ? "" : shot.state())) throw bad();
            }
        }
        if (serializedChars(process) > MAX_JSON_CHARS) throw bad();
    }

    /** Host SAVED/complete receipts are not authority; overwrite them from the durable, normalized pages. */
    public ChatProcess merge(AgentUnitRow unit, ChatProcess host) {
        validate(host);
        return mergeTrusted(unit, writingOnly(host));
    }

    public ChatProcess stored(String payload) {
        if (payload == null || payload.length() > 2_000_000) return null;
        try {
            JsonNode raw = json.readTree(payload).get("chatProcess");
            if (raw == null || raw.isNull()) return null;
            ChatProcess process = json.treeToValue(raw, ChatProcess.class);
            validate(process); return process;
        } catch (RuntimeException invalid) { return null; }
    }

    /** The caller already owns the project; exact message/task/unit binding is still required for DB enrichment. */
    public ChatProcess message(MessageRow message, TaskRow task) {
        if (!"AGENT".equals(message.role()) || !"TEXT".equals(message.kind())) return null;
        ChatProcess previous = stored(message.payloadJson());
        if (task == null || task.sdkUnitId() == null || !"CHAT".equals(task.taskType())
                || !Objects.equals(task.projectId(), message.projectId()) || !Objects.equals(task.messageId(), message.id()))
            return terminal(previous, message.status());
        var unit = tasks.unit(task.sdkUnitId()).filter(u -> u.taskId() == task.id() && u.userId() == task.userId()
                && "CHAT".equals(u.purpose()) && Objects.equals(u.projectId(), message.projectId())
                && Objects.equals(u.agentMessageId(), message.id())).orElse(null);
        return terminal(unit == null ? previous : mergeTrusted(unit, previous), task.status());
    }

    /** Flush refreshes DB-backed saved pages even when no host snapshot was delivered after a successful save. */
    public ChatProcess refresh(AgentUnitRow unit, ChatProcess previous) {
        validate(previous);
        var current = tasks.unit(unit.unitId()).filter(u -> u.userId() == unit.userId() && u.taskId() == unit.taskId()
                && Objects.equals(u.projectId(), unit.projectId()) && Objects.equals(u.agentMessageId(), unit.agentMessageId())
                && "CHAT".equals(u.purpose())).orElse(unit);
        return mergeTrusted(current, previous);
    }

    private static ChatProcess terminal(ChatProcess process, String status) {
        if (process == null) return null;
        String activityStatus = Set.of("SUCCEEDED", "DONE").contains(status) ? "DONE"
                : Set.of("FAILED", "PARTIAL", "CANCELLED").contains(status) ? "FAILED" : null;
        if (activityStatus == null) return process;
        return new ChatProcess(process.activities().stream().map(a -> "RUNNING".equals(a.status())
                ? new ChatActivity(a.id(), a.label(), activityStatus, a.elapsedMs()) : a).toList(), process.draft());
    }

    private ChatProcess mergeTrusted(AgentUnitRow unit, ChatProcess previous) {
        ChatProcess completed = savedPlan(unit, previous);
        if (completed != null) return completed;
        if (drafts == null) return previous;
        String raw = drafts.find(unit.unitId(), unit.userId());
        if (raw == null) return previous;
        JsonNode state;
        try { state = json.readTree(raw); }
        catch (RuntimeException malformed) { return previous; }
        var pages = state.path("pages");
        if (!pages.isArray()) return previous;
        var shots = new TreeMap<Integer, ChatShot>();
        if (previous != null && previous.draft() != null)
            for (var shot : previous.draft().shots()) shots.put(shot.shotNo(), shot);
        int count = 0; long millis = 0;
        for (JsonNode page : pages) {
            int start = page.path("startShot").asInt();
            if (start != count + 1 || !page.path("shots").isArray()) return previous;
            for (JsonNode shot : page.path("shots")) {
                if (++count > 120) return previous;
                double seconds = shot.path("durationSec").asDouble();
                if (!duration(seconds, 60, false)) return previous;
                millis += Math.round(seconds * 1000);
                JsonNode execution = shot.path("execution");
                String visual = value(shot, "visual", value(execution, "firstFramePrompt", ""));
                String action = value(shot, "prompt", "");
                if (action.isBlank()) action = value(execution, "startState", "") + " → " + value(execution, "endState", "");
                String copy = value(shot, "copy", "");
                if (copy.isEmpty() && execution.path("speech").isArray())
                    for (JsonNode speech : execution.path("speech")) copy += value(speech, "text", "");
                shots.put(count, new ChatShot(count, seconds, clip(visual, 1000), clip(action, 1000), clip(copy, 1000),
                        clip(value(shot, "subtitle", ""), 500), clip(audio(value(shot, "audioNote", "")), 500), "SAVED"));
            }
        }
        if (count == 0 || millis > 7_200_000) return previous;
        if (state.path("complete").asBoolean()) shots.entrySet().removeIf(entry -> "WRITING".equals(entry.getValue().state()));
        JsonNode metadata = state.path("metadata");
        Double target = metadata.path("targetDurationSec").isNumber() ? metadata.path("targetDurationSec").asDouble() : null;
        if (!duration(target, 7200, true)) return previous;
        var draft = new ChatDraft(clip(value(metadata, "title", ""), 100), target, count, millis / 1000.0,
                state.path("complete").asBoolean(), new ArrayList<>(shots.values()));
        ChatProcess result = new ChatProcess(previous == null ? List.of() : previous.activities(), draft);
        return bounded(result);
    }

    private ChatProcess savedPlan(AgentUnitRow unit, ChatProcess previous) {
        if (plans == null || projects == null || unit.savedPlanId() == null || unit.projectId() == null
                || projects.find(unit.userId(), unit.projectId()).isEmpty()) return null;
        var plan = plans.find(unit.savedPlanId()).filter(p -> p.projectId() == unit.projectId() && "VIDEO".equals(p.outputKind())).orElse(null);
        if (plan == null) return null;
        var rows = plans.shots(plan.id());
        if (rows.isEmpty() || rows.size() > 120) return null;
        var shots = new ArrayList<ChatShot>(); long millis = 0;
        for (var row : rows) {
            if (row.shotNo() != shots.size() + 1 || !duration(row.durationMs() / 1000.0, 60, false)) return null;
            millis += row.durationMs();
            String action = nonNull(row.prompt());
            if (action.isBlank() && row.executionJson() != null) try {
                JsonNode execution = json.readTree(row.executionJson());
                action = value(execution, "startState", "") + " → " + value(execution, "endState", "");
            } catch (RuntimeException invalid) { /* Older saved shots may have no structured execution. */ }
            shots.add(new ChatShot(row.shotNo(), row.durationMs() / 1000.0, clip(nonNull(row.visual()), 1000), clip(action, 1000),
                    clip(nonNull(row.copyText()), 1000), clip(nonNull(row.subtitle()), 500), clip(audio(nonNull(row.audioNote())), 500), "SAVED"));
        }
        if (millis > 7_200_000) return null;
        double seconds = millis / 1000.0;
        return bounded(new ChatProcess(previous == null ? List.of() : previous.activities(),
                new ChatDraft(clip(nonNull(plan.title()), 100), seconds, shots.size(), seconds, true, shots)));
    }

    private static ChatProcess bounded(ChatProcess source) {
        ChatProcess result = source;
        ChatDraft draft = source.draft();
        Double target = draft.targetDurationSec(); int count = draft.savedShots();
        // Keep every saved row within the frame budget; writing-only rows may be dropped first.
        if (serializedChars(result) > MAX_JSON_CHARS) {
            var bounded = new ArrayList<>(draft.shots());
            while (serializedChars(result) > MAX_JSON_CHARS && bounded.stream().anyMatch(s -> "WRITING".equals(s.state()))) {
                for (int i = bounded.size() - 1; i >= 0; i--) if ("WRITING".equals(bounded.get(i).state())) { bounded.remove(i); break; }
                result = new ChatProcess(result.activities(), new ChatDraft(draft.title(), target, count, draft.durationSec(), draft.complete(), List.copyOf(bounded)));
            }
            // The full plan remains editable separately; a bounded excerpt of each saved row is enough for this chat preview.
            if (serializedChars(result) > MAX_JSON_CHARS) {
                for (int limit = 120; serializedChars(result) > MAX_JSON_CHARS; limit = Math.max(8, limit / 2)) {
                    final int chars = limit;
                    var compact = result.draft().shots().stream().map(s -> new ChatShot(s.shotNo(), s.durationSec(), clip(s.visual(), chars),
                            clip(s.action(), chars), clip(s.copy(), chars), clip(s.subtitle(), chars), clip(s.audioNote(), chars), s.state())).toList();
                    result = new ChatProcess(result.activities(), new ChatDraft(draft.title(), target, count, draft.durationSec(), draft.complete(), compact));
                    if (limit == 8) break;
                }
            }
        }
        return result;
    }

    private static ChatProcess writingOnly(ChatProcess source) {
        if (source == null || source.draft() == null) return source;
        var d = source.draft();
        var rows = d.shots().stream().map(s -> new ChatShot(s.shotNo(), s.durationSec(), s.visual(), s.action(), s.copy(),
                s.subtitle(), s.audioNote(), "WRITING")).toList();
        return new ChatProcess(source.activities(), new ChatDraft(d.title(), d.targetDurationSec(), 0, 0, false, rows));
    }
    private static String value(JsonNode node, String key, String fallback) {
        JsonNode value = node.get(key); return value != null && value.isString() ? value.asString() : fallback;
    }
    private static String clip(String text, int max) { return text.length() <= max ? text : text.substring(0, max - 1) + "…"; }
    private static String nonNull(String text) { return text == null ? "" : text; }
    private static String audio(String text) { return text.replaceAll("\\bNATIVE\\b", "视频原生对白").replaceAll("\\bSYNTHESIZED\\b", "独立配音"); }
    private static boolean text(String value, int max) { return value != null && value.length() <= max; }
    private static boolean duration(Double value, int max, boolean nullable) {
        return value == null ? nullable : Double.isFinite(value) && value >= 1 && value <= max;
    }
    private static BusinessException bad() { return new BusinessException(ErrorCode.BAD_REQUEST, "聊天过程格式或长度不正确"); }
}
