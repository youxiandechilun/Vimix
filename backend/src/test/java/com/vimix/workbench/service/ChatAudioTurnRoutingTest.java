package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.ProjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 在计费边界前停止：验证新旧请求分流，不创建任务、不调用模型或扣费。 */
class ChatAudioTurnRoutingTest {
    @Test void explicitPendingAudioIdsUseTheNewOverloadWhileOldRequestsKeepTheirOriginalContract() {
        var projects = mock(ProjectService.class); var rows = mock(ProjectMapper.class);
        var catalog = mock(ModelCatalogService.class); var billing = mock(BillingService.class);
        var audio = mock(ChatAudioService.class); var feedback = mock(CandidateFeedbackContextService.class);
        when(rows.messageByClientId(3, "turn")).thenReturn(Optional.empty());
        when(catalog.resolve(7, Kind.TEXT, 11L)).thenReturn(new Resolved(mock(ModelRow.class), null, "EXPLICIT"));
        when(feedback.prepare(7, 3, null, false)).thenReturn(CandidateFeedbackContextService.Context.none());
        var stop = new IllegalStateException("audio-routing-boundary");
        doThrow(stop).when(audio).prepare(anyLong(), anyLong());
        doThrow(stop).when(audio).prepare(anyLong(), anyLong(), nullable(String.class));
        doThrow(stop).when(audio).prepare(anyLong(), anyLong(), nullable(String.class), anyList());
        var service = new ChatService(projects, null, rows, null, catalog, billing, null, null, null, null,
                null, JsonMapper.builder().build(), Clock.systemUTC(), audio, Runnable::run, null, null, feedback, null, null);

        assertSame(stop, assertThrows(IllegalStateException.class, () -> service.send(7, 3,
                new ChatService.SendRequest("继续", "turn", 11L, null, 20L, null, List.of(), "TRANSCRIBE", List.of()))));
        verify(audio).prepare(7, 3, "TRANSCRIBE", List.of()); verifyNoMoreInteractions(audio);
        clearInvocations(audio);
        assertSame(stop, assertThrows(IllegalStateException.class, () -> service.send(7, 3,
                new ChatService.SendRequest("转写本轮附件", "turn", 11L, null, 20L, null, List.of(), "TRANSCRIBE", List.of(5L)))));
        verify(audio).prepare(7, 3, "TRANSCRIBE", List.of(5L)); verifyNoMoreInteractions(audio);
        clearInvocations(audio);
        assertSame(stop, assertThrows(IllegalStateException.class, () -> service.send(7, 3,
                new ChatService.SendRequest("旧客户端", "turn", 11L, null, 20L))));
        verify(audio).prepare(7, 3); verifyNoMoreInteractions(audio);
        clearInvocations(audio);
        assertSame(stop, assertThrows(IllegalStateException.class, () -> service.send(7, 3,
                new ChatService.SendRequest("旧用途客户端", "turn", 11L, null, 20L, null, List.of(), "ARRANGE"))));
        verify(audio).prepare(7, 3, "ARRANGE"); verifyNoMoreInteractions(audio);
        verifyNoInteractions(billing);
    }
}
