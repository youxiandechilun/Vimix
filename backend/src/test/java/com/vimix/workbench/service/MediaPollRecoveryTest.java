package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.workbench.service.media.MediaAdapter;
import org.junit.jupiter.api.Test;

class MediaPollRecoveryTest {
    @Test void transientQueriesRecoverTheSameJobWithoutSubmittingOrChangingTerminalResults() {
        var adapter=mock(MediaAdapter.class);
        var complete=new MediaAdapter.Poll("SUCCEEDED",null,null);
        when(adapter.poll(isNull(),eq("original-job")))
                .thenThrow(new MediaAdapter.UnknownResultException("temporary private upstream detail", "original-job"))
                .thenThrow(new MediaAdapter.RejectedException("PROVIDER_UNAVAILABLE","temporary",true)).thenReturn(complete);
        var recovery=new MediaPollRecovery("original-job");
        assertEquals("AUTO_QUERY_RECOVERY",recovery.poll(adapter,null).errorCode());
        assertEquals("RUNNING",recovery.poll(adapter,null).status());
        assertSame(complete,recovery.poll(adapter,null));
        verify(adapter,times(3)).poll(null,"original-job");
        verify(adapter,never()).submit(any());
    }
    @Test void retryBudgetAndInterruptionAreBoundedAndNeverHidePermanentFailures() {
        var adapter=mock(MediaAdapter.class);
        var error=new MediaAdapter.UnknownResultException("temporary",null);
        when(adapter.poll(isNull(),eq("job"))).thenThrow(error);
        var recovery=new MediaPollRecovery("job");
        for(int i=0;i<3;i++) assertEquals("RUNNING",recovery.poll(adapter,null).status());
        assertSame(error,assertThrows(MediaAdapter.UnknownResultException.class,()->recovery.poll(adapter,null)));
        Thread.currentThread().interrupt();
        try { assertSame(error,assertThrows(MediaAdapter.UnknownResultException.class,()->new MediaPollRecovery("job").poll(adapter,null))); }
        finally { Thread.interrupted(); }
        verify(adapter,never()).submit(any());
    }
    @Test void definitiveRejectionOrForeignJobIsNotReinterpretedAsTemporary() {
        var adapter=mock(MediaAdapter.class);
        var rejected=new MediaAdapter.RejectedException("CONTENT_REJECTED","definitive");
        when(adapter.poll(isNull(),eq("job"))).thenThrow(rejected);
        assertSame(rejected,assertThrows(MediaAdapter.RejectedException.class,()->new MediaPollRecovery("job").poll(adapter,null)));
        var foreign=new MediaAdapter.UnknownResultException("foreign job","other-job");
        when(adapter.poll(isNull(),eq("job"))).thenThrow(foreign);
        assertSame(foreign,assertThrows(MediaAdapter.UnknownResultException.class,()->new MediaPollRecovery("job").poll(adapter,null)));
        verify(adapter,never()).submit(any());
    }
}
