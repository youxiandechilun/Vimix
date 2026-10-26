package com.vimix.workbench.service;

import com.vimix.audio.service.AudioTimelineService;
import com.vimix.workbench.mapper.CreativeStateMapper;
import com.vimix.workbench.model.CreativeStateModels.CopyBlock;
import com.vimix.workbench.model.CreativeStateModels.State;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Agent读取与用量估算共享的业务上下文；不复制SDK内部会话、运行草稿或失败结果。 */
@Service
public class ProjectAgentContextService {
    public record Turn(long messageId, String role, String text, boolean truncated) {}
    public record Conversation(List<Turn> turns, boolean truncated, int characterCount) {}
    public record CanvasContext(long projectId, String source, Long planId, String revision,
            List<ElementCanvasService.ElementView> elements, State creativeState,
            List<ElementCanvasService.SelectedMaterial> selectedMaterials) {}
    private static final int MAX_TURNS = 12;
    private static final int MAX_HISTORY_CHARACTERS = 24_000;
    private final ProjectBriefService briefs;
    private final PlanService plans;
    private final ElementCanvasService canvas;
    private final AudioTimelineService audio;
    private final CreativeStateMapper messages;
    private final JsonMapper json;

    public ProjectAgentContextService(ProjectBriefService briefs, PlanService plans, ElementCanvasService canvas,
            AudioTimelineService audio, CreativeStateMapper messages, JsonMapper json) {
        this.briefs = briefs; this.plans = plans; this.canvas = canvas; this.audio = audio; this.messages = messages; this.json = json;
    }

    @Transactional(readOnly = true)
    public ObjectNode context(long userId, long projectId, String excludeClientMessageId) {
        ObjectNode result = json.valueToTree(briefs.brief(userId, projectId));
        var latest = plans.latest(projectId);
        if (latest != null) result.set("latestPlanDetail", json.valueToTree(plans.detail(userId, latest.id())));
        var view = canvas.view(userId, projectId);
        if (view.elements().stream().anyMatch(ElementCanvasService.ElementView::stale)) {
            result.put("elementCanvasNeedsReview", true);
        } else {
            var elementBrief = canvas.brief(view);
            if (elementBrief != null) result.set("elementCanvas", json.valueToTree(elementBrief));
        }
        result.set("canvas", json.valueToTree(new CanvasContext(projectId, view.source(), view.planId(), view.revision(),
                view.elements(), limited(view.creativeState()),view.selectedMaterials())));
        result.set("audioTimeline", json.valueToTree(audio.get(userId, projectId)));
        result.set("conversation", json.valueToTree(conversation(projectId, excludeClientMessageId)));
        result.put("contextPolicy", "conversation是最近已完成的业务对话资料；truncated表示历史或单条文字被裁切。"
                + "明确引用对象优先，以本轮请求中的完整引用为准。图片设计与候选清单有界，不能声称列出了全部历史。");
        return result;
    }

    private Conversation conversation(long projectId, String excludeClientId) {
        var rows = messages.conversation(projectId, excludeClientId);
        List<Turn> turns = new ArrayList<>();
        int remaining = MAX_HISTORY_CHARACTERS;
        boolean truncated = rows.size() > MAX_TURNS;
        for (var message : rows.stream().limit(MAX_TURNS).toList()) {
            if (remaining == 0) { truncated = true; break; }
            String content = message.content();
            boolean cut = content.length() > remaining;
            String text = cut ? content.substring(0, remaining) : content;
            turns.add(new Turn(message.id(), message.role(), text, cut));
            remaining -= text.length(); truncated |= cut;
        }
        Collections.reverse(turns);
        return new Conversation(List.copyOf(turns), truncated, MAX_HISTORY_CHARACTERS - remaining);
    }

    private static State limited(State state) {
        List<CopyBlock> copies = state.copyBlocks().stream().limit(12).map(copy -> new CopyBlock(copy.messageId(), copy.title(),
                copy.text().length() > 2000 ? copy.text().substring(0, 2000) + "（文案已截断）" : copy.text(), copy.createdAt())).toList();
        boolean copiesCut = state.copyBlocksTruncated() || state.copyBlocks().size() > 12
                || state.copyBlocks().stream().limit(12).anyMatch(copy -> copy.text().length() > 2000);
        return new State(null, copies, state.candidates().stream().limit(50).toList(), state.designs().stream().limit(10).toList(),
                copiesCut, state.candidatesTruncated() || state.candidates().size() > 50, state.designsTruncated() || state.designs().size() > 10);
    }
}
