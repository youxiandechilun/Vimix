package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.ChatStreamModels.ChatFinished;
import com.vimix.workbench.model.ChatStreamModels.ChatSnapshot;
import com.vimix.workbench.model.ChatStreamModels.UnitChatSnapshot;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 宿主草稿只按已认证单元的业务关联映射，浏览器只能订阅本人项目。 */
@Service
public class ChatStreamService {
    private final ProjectMapper projects;
    private final TaskMapper tasks;
    private final ChatStreamHub hub;
    private ChatProcessService processes;
    private final ConcurrentHashMap<String, Long> lastPersisted = new ConcurrentHashMap<>();

    public ChatStreamService(ProjectMapper projects, TaskMapper tasks, ChatStreamHub hub) {
        this.projects = projects; this.tasks = tasks; this.hub = hub;
        this.processes = new ChatProcessService(null, tasks, tools.jackson.databind.json.JsonMapper.builder().build());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void configureProcesses(ChatProcessService processes) { this.processes = processes; }

    public SseEmitter subscribe(long userId, long projectId) {
        projects.find(userId, projectId).orElseThrow(BusinessException::notFound);
        return hub.subscribe(userId, projectId);
    }

    public void snapshot(AgentUnitRow unit, UnitChatSnapshot update) {
        validate(update);
        if (!"CHAT".equals(unit.purpose()) || unit.projectId() == null || unit.agentMessageId() == null) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前单元没有可预览的聊天消息");
        }
        TaskRow task = tasks.find(unit.taskId()).filter(t -> t.userId() == unit.userId()
                && "CHAT".equals(t.taskType()) && java.util.Objects.equals(t.projectId(), unit.projectId())
                && java.util.Objects.equals(t.messageId(), unit.agentMessageId())
                && java.util.Objects.equals(t.sdkUnitId(), unit.unitId())).orElseThrow(BusinessException::notFound);
        var message = projects.message(unit.agentMessageId()).filter(m -> m.projectId() == unit.projectId()
                && "AGENT".equals(m.role()) && "TEXT".equals(m.kind())).orElseThrow(BusinessException::notFound);
        projects.find(unit.userId(), unit.projectId()).orElseThrow(BusinessException::notFound);
        if (!"RUNNING".equals(task.status()) || !"RUNNING".equals(message.status())
                || !List.of("STARTING", "RUNNING").contains(unit.status())) return;
        String content = update.messages().stream().map(m -> m.text()).filter(t -> !t.isEmpty())
                .collect(java.util.stream.Collectors.joining("\n\n"));
        if (content.isEmpty()) content = hub.current(unit.unitId(), unit.userId()).map(ChatSnapshot::content)
                .filter(value -> !value.isEmpty()).orElse(message.content());
        String progress = ChatProgressText.safe(update.progressText());
        var previous = hub.current(unit.unitId(), unit.userId()).map(ChatSnapshot::process)
                .orElseGet(() -> processes.stored(message.payloadJson()));
        var process = update.process() == null ? processes.refresh(unit, previous) : processes.merge(unit, update.process());
        hub.publish(unit.unitId(), unit.userId(), new ChatSnapshot(unit.projectId(), unit.taskId(), unit.agentMessageId(),
                update.sequence(), content, progress == null ? ChatProgressText.GENERATING : progress, process));
        hub.current(unit.unitId(), unit.userId()).filter(current -> current.revision() == update.sequence())
                .ifPresent(current -> persist(unit, current, false));
    }

    /** Flush the last received text before completing a unit; no task state or billing state is changed. */
    public void flush(AgentUnitRow unit) {
        if (!"CHAT".equals(unit.purpose()) || unit.projectId() == null || unit.agentMessageId() == null) return;
        var current = hub.current(unit.unitId(), unit.userId()).orElseGet(() -> projects.message(unit.agentMessageId())
                .filter(m -> m.projectId() == unit.projectId() && "AGENT".equals(m.role()) && "TEXT".equals(m.kind()))
                .map(m -> new ChatSnapshot(unit.projectId(), unit.taskId(), m.id(), 0, m.content(),
                        ChatProgressText.GENERATING, processes.stored(m.payloadJson()))).orElse(null));
        if (current != null) persist(unit,
                new ChatSnapshot(current.projectId(), current.taskId(), current.messageId(), current.revision(), current.content(),
                        current.progressText(), processes.refresh(unit, current.process())), true);
    }

    private void persist(AgentUnitRow unit, ChatSnapshot snapshot, boolean force) {
        if (snapshot.content().isEmpty() && snapshot.process() == null) return;
        // At most one durable write per second per running unit, plus an explicit final flush.
        lastPersisted.compute(unit.unitId(), (id, previous) -> {
            long now = System.nanoTime();
            if (force || previous == null || now - previous >= 1_000_000_000L) {
                projects.updateRunningChatPreview(id, unit.taskId(), snapshot.messageId(), snapshot.projectId(), unit.userId(), snapshot.content(),
                        snapshot.process() == null ? null : ChatProcessService.serialize(snapshot.process()));
                return now;
            }
            return previous;
        });
    }

    /** 调用方只在业务事务成功提交后通知；SSE 预览不参与计费和正式结果发布。 */
    public void finished(TaskRow task) {
        if (!"CHAT".equals(task.taskType()) || task.projectId() == null || task.messageId() == null
                || List.of("QUEUED", "RUNNING", "CANCEL_REQUESTED").contains(task.status())) return;
        if (task.sdkUnitId() != null) lastPersisted.remove(task.sdkUnitId());
        hub.finish(task.sdkUnitId(), task.userId(), new ChatFinished(task.projectId(), task.id(), task.messageId(), task.status()));
    }

    private static void validate(UnitChatSnapshot update) {
        if (update == null || update.sequence() <= 0 || update.sequence() > 9_007_199_254_740_991L
                || update.messages() == null || update.messages().size() > 64
                || update.progressText() != null && update.progressText().length() > 200) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "聊天预览格式不正确");
        }
        var ids = new HashSet<String>(); int length = 0;
        for (var message : update.messages()) {
            if (message == null || message.sdkMessageId() == null || message.sdkMessageId().isBlank()
                    || message.sdkMessageId().length() > 200 || !ids.add(message.sdkMessageId())
                    || message.text() == null || message.text().length() > 65_536) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "聊天预览消息格式不正确");
            }
            length += message.text().length();
        }
        if (length > 262_144) throw new BusinessException(ErrorCode.BAD_REQUEST, "聊天预览内容超过允许长度");
        ChatProcessService.validate(update.process());
    }
}
