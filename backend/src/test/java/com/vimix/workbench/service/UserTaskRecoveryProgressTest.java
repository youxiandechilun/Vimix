package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.UserTaskModels.UserTaskRow;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class UserTaskRecoveryProgressTest {
    @Test
    void runningTasksExposeOnlyCompleteControlledRecoveryMessages() {
        for (String text : List.of("模型连接暂时中断，正在自动重连（第 2/3 次）",
                "模型连接已恢复，继续执行（已自动重连 2 次）")) {
            assertEquals(text, progress("RUNNING", text));
        }
        for (String text : List.of("正在执行：private tool", "private https://example.invalid/?key=secret",
                "模型连接暂时中断，正在自动重连（第 4/3 次）", "模型连接暂时中断，正在自动重连（第 0/3 次）",
                "模型连接已恢复，继续执行（已自动重连 21 次）", "模型连接已恢复，继续执行（已自动重连 2 次）\nsecret")) {
            assertEquals("正在分析视频", progress("RUNNING", text));
        }
    }

    @Test
    void cancellationAndTerminalStatesAlwaysTakePrecedenceOverRecoveryProgress() {
        String text = "模型连接暂时中断，正在自动重连（第 2/3 次）";
        assertEquals("正在取消", progress("CANCEL_REQUESTED", text));
        assertEquals("已取消", progress("CANCELLED", text));
        assertEquals("已完成", progress("SUCCEEDED", text));
        assertEquals("执行失败", progress("FAILED", text));
        assertEquals("结果待确认，请勿重复提交", progress("UNKNOWN", text));
    }

    @Test void completedProviderWithMissingFileUsesControlledDeliveryProgressAndError() {
        var mapper=mock(UserTaskMapper.class);
        var row=mock(UserTaskRow.class);
        when(row.id()).thenReturn(4L); when(row.taskType()).thenReturn("GENERATE");
        when(row.status()).thenReturn("UNKNOWN"); when(row.stepType()).thenReturn("VIDEO");
        when(row.errorCode()).thenReturn("RESULT_DOWNLOAD_FAILED");
        when(row.internalErrorMessage()).thenReturn("private upstream url");
        when(mapper.findOwned(2,4)).thenReturn(Optional.of(row)); when(mapper.stepsOwned(2,4)).thenReturn(List.of());
        var result=new UserTaskService(mapper).activity(2,4);
        assertEquals("上游已完成，正在取回视频文件",result.task().progressText());
        assertTrue(result.task().errorMessage().contains("按原任务重试"));
        assertEquals("RESULT_DOWNLOAD_FAILED",result.errorCode());
        when(row.status()).thenReturn("FAILED");
        assertEquals("上游已完成，视频文件尚未取回",new UserTaskService(mapper).activity(2,4).task().progressText());
    }
    @Test void taskListKeepsBudgetCodeAndControlledExplanationForTextTasks() {
        var mapper=mock(UserTaskMapper.class);var row=mock(UserTaskRow.class);
        when(row.id()).thenReturn(4L);when(row.status()).thenReturn("FAILED");
        when(row.errorCode()).thenReturn("TEXT_BUDGET_EXHAUSTED");
        when(row.internalErrorMessage()).thenReturn("private-provider-details");
        when(mapper.findOwned(2,4)).thenReturn(Optional.of(row));
        for(String type:List.of("STUDIO","CHAT","ANALYSIS","DISTILL")) {
            when(row.taskType()).thenReturn(type);
            var result=new UserTaskService(mapper).activity(2,4);
            assertEquals("TEXT_BUDGET_EXHAUSTED",result.task().errorCode());
            assertTrue(result.task().errorMessage().contains("调整预算重新授权"));
            assertFalse(result.task().errorMessage().contains("private-provider"));
        }
    }

    @Test void exhaustedImageAdmissionRetryExposesAStableControlledFailureWithoutProviderDetails() {
        var mapper = mock(UserTaskMapper.class);
        var row = mock(UserTaskRow.class);
        var step = mock(com.vimix.workbench.model.UserTaskModels.UserTaskStepRow.class);
        when(row.id()).thenReturn(4L); when(row.taskType()).thenReturn("GENERATE");
        when(row.status()).thenReturn("FAILED"); when(row.errorCode()).thenReturn("MEDIA_UPSTREAM_UNAVAILABLE");
        when(row.internalErrorMessage()).thenReturn("private provider account and url");
        when(step.stepType()).thenReturn("IMAGE"); when(step.status()).thenReturn("FAILED");
        when(step.errorCode()).thenReturn("MEDIA_UPSTREAM_UNAVAILABLE");
        when(step.internalErrorMessage()).thenReturn("private provider account and url");
        when(mapper.findOwned(2, 4)).thenReturn(Optional.of(row));
        when(mapper.stepsOwned(2, 4)).thenReturn(List.of(step));
        var result = new UserTaskService(mapper).activity(2, 4);
        assertEquals("MEDIA_UPSTREAM_UNAVAILABLE", result.errorCode());
        assertEquals("MEDIA_UPSTREAM_UNAVAILABLE", result.task().errorCode());
        assertTrue(result.task().errorMessage().contains("同一单位有限重试"));
        assertTrue(result.steps().getFirst().errorMessage().contains("手动重试"));
        assertFalse(result.steps().getFirst().errorMessage().contains("private provider"));
    }

    private String progress(String status, String text) {
        var mapper = mock(UserTaskMapper.class);
        var row = mock(UserTaskRow.class);
        when(row.id()).thenReturn(4L);
        when(row.taskType()).thenReturn("ANALYSIS");
        when(row.status()).thenReturn(status);
        when(row.unitProgressText()).thenReturn(text);
        when(mapper.findOwned(2, 4)).thenReturn(Optional.of(row));
        when(mapper.stepsOwned(2, 4)).thenReturn(List.of());
        return new UserTaskService(mapper).activity(2, 4).task().progressText();
    }
}
