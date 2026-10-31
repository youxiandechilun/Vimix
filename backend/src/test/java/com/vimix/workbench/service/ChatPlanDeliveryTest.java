package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 方案入口按已保存的真实产物完成，不能把一段聊天文本当成可生成的分镜。 */
class ChatPlanDeliveryTest {
    private final ProjectMapper messages = mock(ProjectMapper.class);
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final PlanService plans = mock(PlanService.class);
    private final TaskRow task = mock(TaskRow.class);
    private final AgentUnitRow unit = mock(AgentUnitRow.class);
    private ChatService service;

    @BeforeEach
    void setUp() {
        service = new ChatService(null, null, messages, tasks, null, null, null, null, null,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), null, JsonMapper.builder().build(),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), null, null, null, null, null, null, plans);
        when(task.id()).thenReturn(300L);
        when(task.projectId()).thenReturn(3L);
        when(unit.projectId()).thenReturn(3L);
        when(unit.agentMessageId()).thenReturn(102L);
        when(unit.savedPlanId()).thenReturn(null);
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400, 300, 1, "PLAN_SAVE", null, "RUNNING",
                null, null, null, null, Instant.EPOCH, null)));
    }

    @Test
    void completedTextWithoutRequiredPlanIsRecoverableFailure() {
        service.complete(unit, task, result("completed", "先给出方案骨架，尚未保存", null));

        verify(tasks).updateStatus(eq(300L), eq("FAILED"), eq("PLAN_NOT_SAVED"), contains("未保存可编辑分镜方案"), any());
        verify(tasks).updateStep(eq(400L), eq("FAILED"), isNull(), eq("PLAN_NOT_SAVED"), anyString(), any());
        verify(tasks).updateProgress(300, 0, 1, Instant.EPOCH);
        verify(messages).updateMessage(eq(102L), contains("生成方案"), eq("FAILED"), isNull());
        verify(messages, never()).insertMessage(any(), anyLong(), anyString(), eq("PLAN"), anyString(), any(), any(), anyString(), any());
        verifyNoInteractions(plans);
    }

    @Test
    void ordinaryQuestionDoesNotRequireAPlanArtifact() {
        when(tasks.steps(300)).thenReturn(List.of());
        service.complete(unit, task, result("completed", "可以在画布修改场景。", null));

        verify(tasks).updateStatus(300, "SUCCEEDED", null, null, Instant.EPOCH);
        verify(messages).updateMessage(102, "可以在画布修改场景。", "DONE", null);
        verify(tasks, never()).updateProgress(anyLong(), anyInt(), anyInt(), any());
    }

    @Test void incompletePlanRuntimeLimitHasReadableReasonAndStillRequiresARealArtifact() {
        service.complete(unit,task,result("failed","","Run time limit reached"));
        verify(tasks).updateStatus(eq(300L),eq("FAILED"),eq("PLAN_NOT_SAVED"),contains("已达到本轮运行时限"),any());
        var text=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(messages).updateMessage(eq(102L),text.capture(),eq("FAILED"),isNull());
        assertTrue(text.getValue().contains("已达到本轮运行时限"));
        assertFalse(text.getValue().contains("Run time limit reached"));
        verify(messages,never()).insertMessage(any(),anyLong(),anyString(),eq("PLAN"),anyString(),any(),any(),anyString(),any());
    }

    @Test
    void failedModelKeepsPreviouslyReceivedTextInTerminalMessage() {
        when(tasks.steps(300)).thenReturn(List.of());
        when(messages.message(102L)).thenReturn(Optional.of(new MessageRow(102, 3, "AGENT", "TEXT",
                "已经收到的具体内容", null, null, "RUNNING", Instant.EPOCH)));
        service.complete(unit, task, result("failed", "", "模型连接中断"));
        var content = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(messages).updateMessage(eq(102L), content.capture(), eq("FAILED"), isNull());
        assertTrue(content.getValue().startsWith("已经收到的具体内容\n\n本段输出未完成。"));
        assertTrue(content.getValue().contains("模型连接中断"));
        verify(tasks).updateStatus(300, "FAILED", "UNIT_FAILED", "模型连接中断", Instant.EPOCH);
    }

    @Test void interruptedUpstreamStreamHasChineseReasonWithoutChangingPlanFailureOrDiscardingPublicText() {
        when(messages.message(102L)).thenReturn(Optional.of(new MessageRow(102,3,"AGENT","TEXT",
                "已收到的方案段落",null,null,"RUNNING",Instant.EPOCH)));
        service.complete(unit,task,result("failed","","Upstream response stream was interrupted"));
        var content=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(messages).updateMessage(eq(102L),content.capture(),eq("FAILED"),isNull());
        assertTrue(content.getValue().startsWith("已收到的方案段落"));
        assertTrue(content.getValue().contains("模型服务的回复传输中断"));
        assertFalse(content.getValue().contains("Upstream response"));
        verify(tasks).updateStatus(eq(300L),eq("FAILED"),eq("PLAN_NOT_SAVED"),contains("模型服务的回复传输中断"),any());
        verify(messages,never()).insertMessage(any(),anyLong(),anyString(),eq("PLAN"),anyString(),any(),any(),anyString(),any());
    }

    @Test void interruptedStreamDiagnosticSuffixIsNeverExposedAsPublicFailure() {
        when(tasks.steps(300)).thenReturn(List.of());
        service.complete(unit,task,result("failed","","Upstream response stream was interrupted: private-provider-url sdk-internal"));
        var content=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(messages).updateMessage(eq(102L),content.capture(),eq("FAILED"),isNull());
        assertTrue(content.getValue().contains("模型服务的回复传输中断"));
        assertFalse(content.getValue().contains("private-provider-url"));assertFalse(content.getValue().contains("sdk-internal"));
        verify(tasks).updateStatus(eq(300L),eq("FAILED"),eq("UNIT_FAILED"),contains("模型服务的回复传输中断"),any());
    }
    @Test void authenticationFailureIsNotHiddenBehindTheMissingPlanCategory() {
        service.complete(unit,task,result("failed","","UPSTREAM_AUTH_FAILED"));
        verify(tasks).updateStatus(eq(300L),eq("FAILED"),eq("UPSTREAM_AUTH_FAILED"),contains("凭据无效"),any());
        verify(messages).updateMessage(eq(102L),contains("凭据无效"),eq("FAILED"),isNull());
    }
    @Test void refusedRecoveryBudgetIsNotHiddenBehindTheMissingPlanCategory() {
        service.complete(unit,task,result("failed","","TEXT_BUDGET_EXHAUSTED"));
        verify(tasks).updateStatus(eq(300L),eq("FAILED"),eq("TEXT_BUDGET_EXHAUSTED"),contains("调整预算重新授权"),any());
        verify(messages).updateMessage(eq(102L),contains("调整预算重新授权"),eq("FAILED"),isNull());
        verify(messages,never()).insertMessage(any(),anyLong(),anyString(),eq("PLAN"),anyString(),any(),any(),anyString(),any());
    }

    @Test
    void successfulFinalReplyKeepsEarlierPublicRepliesAndTheirProcess() {
        when(tasks.steps(300)).thenReturn(List.of());
        String process = "{\"chatProcess\":{\"activities\":[],\"draft\":null}}";
        when(messages.message(102L)).thenReturn(Optional.of(new MessageRow(102, 3, "AGENT", "TEXT",
                "先保存本批分镜。\n\n正式完成", process, null, "RUNNING", Instant.EPOCH)));
        service.complete(unit, task, result("completed", "正式完成的回复", null));
        verify(messages).updateMessage(102L, "先保存本批分镜。\n\n正式完成的回复", "DONE", process);
    }

    @Test void finalTextAlreadyInThePublicStreamIsNotDuplicated() {
        when(tasks.steps(300)).thenReturn(List.of());
        when(messages.message(102L)).thenReturn(Optional.of(new MessageRow(102, 3, "AGENT", "TEXT",
                "第一批已保存。\n\n全案完成。", null, null, "RUNNING", Instant.EPOCH)));
        service.complete(unit, task, result("completed", "全案完成。", null));
        verify(messages).updateMessage(102L, "第一批已保存。\n\n全案完成。", "DONE", null);
    }

    @Test void completedToolOnlyRunKeepsPublicTextInsteadOfAddingANoReplyPlaceholder() {
        when(tasks.steps(300)).thenReturn(List.of());
        when(messages.message(102L)).thenReturn(Optional.of(new MessageRow(102, 3, "AGENT", "TEXT",
                "已读取到这些资料。", null, null, "RUNNING", Instant.EPOCH)));
        service.complete(unit, task, result("completed", "", null));
        verify(messages).updateMessage(102L, "已读取到这些资料。", "DONE", null);
    }

    @Test void finalFailureRetainsThePublicProcessPayloadAndMarksAnEarlierDiscardedSegmentAsPast() {
        when(tasks.steps(300)).thenReturn(List.of());
        String process = "{\"chatProcess\":{\"activities\":[],\"draft\":null}}";
        String earlier = "早先的公开回复\n\n（本段输出未完成，已保留收到的文字；正在继续原任务。）";
        when(messages.message(102L)).thenReturn(Optional.of(new MessageRow(102, 3, "AGENT", "TEXT",
                earlier, process, null, "RUNNING", Instant.EPOCH)));
        service.complete(unit, task, result("failed", "", "连接中断"));
        var value = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(messages).updateMessage(eq(102L), value.capture(), eq("FAILED"), eq(process));
        assertTrue(value.getValue().contains("早先的公开回复"));
        assertFalse(value.getValue().contains("正在继续原任务"));
    }

    @Test
    void savedPlanSurvivesFailureOfFinalExplanationStream() {
        savedPlan("VIDEO", 3);
        service.complete(unit, task, result("failed", "分镜已整理", "upstream stream interrupted"));

        verify(tasks).updateStatus(300, "SUCCEEDED", null, null, Instant.EPOCH);
        verify(tasks).updateStep(400, "SUCCEEDED", null, null, null, Instant.EPOCH);
        verify(tasks).updateProgress(300, 1, 1, Instant.EPOCH);
        verify(messages).updateMessage(eq(102L), contains("可编辑方案已保存"), eq("DONE"), isNull());
        verify(messages).insertMessage(any(), eq(3L), eq("AGENT"), eq("PLAN"), eq("文案与分镜已准备好"),
                eq("{\"planVersionId\":50}"), isNull(), eq("DONE"), eq(Instant.EPOCH));
    }

    @Test
    void savedImageDesignDoesNotSatisfyAVideoPlanRequest() {
        savedPlan("POSTER", 3);
        service.complete(unit, task, result("completed", "图片设计已保存", null));

        verify(tasks).updateStatus(eq(300L), eq("FAILED"), eq("PLAN_NOT_SAVED"), anyString(), any());
        verify(messages).insertMessage(any(), eq(3L), eq("AGENT"), eq("PLAN"), contains("图片设计"),
                anyString(), isNull(), eq("DONE"), any());
    }

    @Test
    void cancellationKeepsItsStatusAndAlreadySavedPlanRemainsVisible() {
        savedPlan("VIDEO", 3);
        service.complete(unit, task, result("cancelled", null, "用户停止"));

        verify(tasks).updateStatus(300, "CANCELLED", "UNIT_CANCELLED", "用户停止", Instant.EPOCH);
        verify(tasks).updateStep(400, "SUCCEEDED", null, null, null, Instant.EPOCH);
        verify(messages).insertMessage(any(), eq(3L), eq("AGENT"), eq("PLAN"), anyString(), anyString(),
                isNull(), eq("DONE"), any());
    }

    @Test
    void artifactFromAnotherProjectCannotCompleteThisChat() {
        savedPlan("VIDEO", 9);
        assertThrows(BusinessException.class, () -> service.complete(unit, task, result("completed", "已保存", null)));
        verify(messages, never()).updateMessage(anyLong(), anyString(), anyString(), any());
        verify(tasks, never()).updateStatus(anyLong(), anyString(), any(), any(), any());
    }

    private void savedPlan(String kind, long projectId) {
        when(unit.savedPlanId()).thenReturn(50L);
        when(plans.planRow(50)).thenReturn(new PlanRow(50, projectId, 1, "DRAFT", "可编辑方案", null, "剧本",
                null, null, null, null, "AGENT", false, Instant.EPOCH, null, kind));
    }

    private static UnitResult result(String status, String text, String error) {
        return new UnitResult("unit", status, text, error, "run", true);
    }
}
