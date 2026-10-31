package com.vimix.workbench.service;

import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class ChatPreparationFailureTest {
    @Test void lostHostAcknowledgementDoesNotReleaseBudgetOrOverwriteReceivedContent() {
        var tasks = mock(TaskMapper.class); var billing = mock(BillingService.class);
        var messages = mock(ProjectMapper.class); var streams = mock(ChatStreamService.class);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        var task = mock(TaskRow.class);
        when(task.id()).thenReturn(31L); when(task.authorizationId()).thenReturn(100L);
        when(task.status()).thenReturn("RUNNING"); when(task.sdkUnitId()).thenReturn("original-unit");
        when(tasks.lockTask(31)).thenReturn(Optional.of(task)); when(tasks.find(31)).thenReturn(Optional.of(task));
        var service = new ChatService(null, null, messages, tasks, null, billing, null, null, null,
                new TransactionTemplate(manager), null, null, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                null, null, null, streams, null, null, null);
        ReflectionTestUtils.invokeMethod(service, "failed", task, 51L, new BusinessException(ErrorCode.AGENT_UNAVAILABLE));
        verify(tasks).updateStatus(31, "UNKNOWN", "UNIT_START_UNKNOWN", "正在核实原文字任务，已收到内容和授权记录保留", Instant.EPOCH);
        verify(billing, never()).releaseUnused(anyLong());
        verify(messages, never()).updateMessage(anyLong(), anyString(), anyString(), any());
        verify(tasks, never()).updateStep(anyLong(), anyString(), any(), any(), any(), any());
    }
}
