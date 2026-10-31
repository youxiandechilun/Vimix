package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.ChatStreamModels.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ChatProcessServiceTest {
    private ChatShot shot(int number, String visual) {
        return new ChatShot(number, 6.0, visual, "动作", "原句", "字幕", "环境声", "WRITING");
    }
    private ChatProcess process(List<ChatActivity> activities, ChatDraft draft) { return new ChatProcess(activities, draft); }
    private ChatDraft draft(List<ChatShot> shots) { return new ChatDraft("方案", 7200.0, 0, 0, false, shots); }
    private ChatActivity event(String id, String label, long elapsed) { return new ChatActivity(id, label, "RUNNING", elapsed); }

    @Test void oldPayloadsAndNullProcessRemainCompatibleAndOnlyThePublicProjectionIsRead() {
        var service = new ChatProcessService(null, mock(TaskMapper.class), JsonMapper.builder().build());
        assertNull(service.stored(null)); assertNull(service.stored("{}")); assertNull(service.stored("{\"chatProcess\":null}"));
        ChatProcessService.validate(null);
        var original = process(List.of(event("activity-1", "正在连接模型", 0)), null);
        var raw = "{\"chatProcess\":" + ChatProcessService.serialize(original) + ",\"privateOtherField\":\"never exported\"}";
        assertEquals(original, service.stored(raw));
        assertFalse(ChatProcessService.serialize(service.stored(raw)).contains("never exported"));
        assertNull(service.stored("{\"chatProcess\":{\"activities\":[{\"id\":\"a\",\"label\":\"tool secret rawargs\",\"status\":\"RUNNING\",\"elapsedMs\":0}]}}"));
    }

    @Test void exactBoundariesAreAcceptedAndIdsStatesLabelsAndNumbersAreStrict() {
        var events = new ArrayList<ChatActivity>();
        for (int i = 0; i < 64; i++) events.add(event("event-" + i, "正在编写分镜（未保存）", 86_400_000));
        var shots = new ArrayList<ChatShot>();
        for (int i = 1; i <= 120; i++) shots.add(shot(i, ""));
        assertDoesNotThrow(() -> ChatProcessService.validate(process(events, draft(shots))));
        var tooMany = new ArrayList<>(events); tooMany.add(event("extra", "正在连接模型", 0));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(tooMany, null)));
        for (var invalid : List.of(event("x", "正在执行：vimix_plan_save_batch", 0), event("x", "正在思考", -1),
                event("x", "正在思考", 86_400_001), event("x".repeat(101), "正在思考", 0),
                new ChatActivity("x", "正在思考", "UNKNOWN", 0)))
            assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(invalid), null)));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(events.getFirst(), events.getFirst()), null)));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(), draft(List.of(shot(0, ""))))));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(), draft(List.of(shot(121, ""))))));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(), draft(List.of(shot(1, ""), shot(1, ""))))));
        for (Double duration : List.of(0.0, 60.001, Double.NaN, Double.POSITIVE_INFINITY)) {
            var invalid = new ChatShot(1, duration, "", "", "", "", "", "WRITING");
            assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(), draft(List.of(invalid)))));
        }
        var boundary = new ChatShot(1, null, "v".repeat(1000), "a".repeat(1000), "c".repeat(1000), "s".repeat(500), "n".repeat(500), "WRITING");
        assertDoesNotThrow(() -> ChatProcessService.validate(process(List.of(), new ChatDraft("t".repeat(100), 7200.0, 120, 7200, true, List.of(boundary)))));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(), draft(List.of(shot(1, "x".repeat(1001)))))));
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(process(List.of(), new ChatDraft("t".repeat(101), 1.0, 0, 0, false, List.of()))));
    }

    @Test void serializedEscapingCountsAgainstThePublicProcessBudget() {
        var rows = new ArrayList<ChatShot>();
        for (int i = 1; i <= 120; i++) rows.add(shot(i, "\u0001".repeat(200)));
        var value = process(List.of(), draft(rows));
        assertTrue(ChatProcessService.serializedChars(value) > ChatProcessService.MAX_JSON_CHARS);
        assertThrows(BusinessException.class, () -> ChatProcessService.validate(value));
    }
}
