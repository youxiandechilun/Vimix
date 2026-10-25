package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.CapacityService;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.model.CreatorRows.*;
import com.vimix.creator.model.SourceDtos.*;
import com.vimix.creator.service.SourceClient.SourceFailure;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CreatorSyncServiceTest {
    private final CreatorMapper mapper = mock(CreatorMapper.class);
    private final SourceClient source = mock(SourceClient.class);
    private final SourceConnectionService accounts = mock(SourceConnectionService.class);
    private final ReferenceService references = mock(ReferenceService.class);
    private final SourceMediaService media = mock(SourceMediaService.class);
    private final SourceSession session = new SourceSession("sessionid=test", "agent", 1L, 3L);
    private final CreatorRow creator = new CreatorRow(7, 1, "douyin", "creator", "博主", "简介", "https://www.douyin.com/user/creator",
            null, 100L, 100L, null, "PARTIAL", null, false, Instant.EPOCH);

    @BeforeEach void prepare() {
        when(mapper.find(1, 7)).thenReturn(Optional.of(creator));
        when(mapper.jobs(7, 1)).thenReturn(List.of());
        doAnswer(call -> { call.getArgument(0, GeneratedId.class).setId(99L); return 1; })
                .when(mapper).insertJob(any(), eq(7L), eq(1L), anyInt(), anyString(), any(), nullable(Long.class));
        when(mapper.job(99)).thenReturn(Optional.of(job("0", null)));
        when(accounts.session(1)).thenReturn(Optional.of(session));
        when(accounts.accountSession(1, 3)).thenReturn(session);
        when(accounts.accounts(1)).thenReturn(new SourceConnectionService.AccountPool(List.of(
                new SourceConnectionService.AccountView(3, "采集账号", "CONNECTED", true, Instant.EPOCH, Instant.EPOCH, null, null, null)),
                new SourceConnectionService.PolicyView("ROUND_ROBIN", null, null), 1));
        profileCount(5);
        storedCount(5);
        when(references.upsert(eq(1L), eq(7L), any())).thenAnswer(call -> {
            VideoItem item = call.getArgument(2);
            ReferenceRow row = mock(ReferenceRow.class);
            when(row.coverObjectId()).thenReturn(42L);
            when(row.publishedAt()).thenReturn(Instant.ofEpochSecond(item.createTime()));
            return new ReferenceService.Upserted(row, true);
        });
    }

    private CreatorSyncService service() { return service(Runnable::run); }
    private CreatorSyncService service(Executor executor) {
        return new CreatorSyncService(mapper, source, accounts, references, mock(CapacityService.class), executor,
                Clock.fixed(Instant.parse("2026-10-19T00:00:00Z"), ZoneOffset.UTC), media);
    }
    private void profileCount(long count) {
        when(source.profile("creator", session)).thenReturn(new CreatorProfile("creator", "博主", "简介", null, 100L, count, false));
    }
    private void storedCount(long count) {
        when(references.list(1, 7L, null, null, null, "time", 1, 1)).thenReturn(new PageResult<>(List.of(), count, 1, 1));
    }
    private SyncJobRow job(String cursor, Long accountId) {
        return new SyncJobRow(98, 7, 1, 3, "PARTIAL", 3, 3, null, null, cursor, true,
                "COMPLETED_RANGE", null, "f2", Instant.EPOCH, Instant.EPOCH, accountId);
    }
    private PostPage page(String video, long cursor, boolean more) {
        return new PostPage(List.of(new VideoItem(video, "creator", "博主", video, 100L, 1000L,
                1L, 1L, 1L, 1L, null, null, 0, List.of())), cursor, more, true, false);
    }
    private void fivePages() {
        for (int i = 0; i < 5; i++) when(source.posts("creator", i * 100L, 18, session))
                .thenReturn(page("v" + i, (i + 1) * 100L, i < 4));
    }
    private SyncJobRow finished() {
        var updates = ArgumentCaptor.forClass(SyncJobRow.class);
        verify(mapper, atLeastOnce()).updateJob(updates.capture());
        return updates.getAllValues().getLast();
    }

    @Test void normalUpdateContinuesPastTheThirdPageUntilTheUpstreamEnd() {
        fivePages();
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        verify(source).posts("creator", 400, 18, session);
        assertEquals(5, finished().newCount());
        assertEquals("DONE", finished().status());
        assertEquals("NO_MORE", finished().stopReason());
    }

    @Test void pageBudgetPreservesTheNextCursorAndRemainsPartialWhenThereIsMore() {
        fivePages();
        service().start(1, 7, 3);
        var result = finished();
        assertEquals("PARTIAL", result.status());
        assertEquals("COMPLETED_RANGE", result.stopReason());
        assertEquals("300", result.nextCursor());
        assertTrue(result.hasMore());
        assertEquals(3L, result.sourceAccountId());
        verify(source, never()).posts("creator", 300, 18, session);
    }

    @Test void continuationUsesTheSavedCursorAndItsOriginalAccount() {
        when(mapper.jobs(7, 1)).thenReturn(List.of(job("300", 3L)));
        when(source.posts("creator", 300, 18, session)).thenReturn(page("older", 400, false));
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        verify(accounts).accountSession(1, 3);
        verify(accounts).requireUsable(session);
        verify(accounts, never()).session(anyLong());
        verify(source).posts("creator", 300, 18, session);
        verify(source, never()).posts("creator", 0, 18, session);
        assertEquals(1, finished().newCount());
    }

    @Test void legacyCursorWithoutAnAccountRestartsUsingTheNowLoggedInAccount() {
        when(mapper.jobs(7, 1)).thenReturn(List.of(job("300", null)));
        when(source.posts("creator", 0, 18, session)).thenReturn(page("new", 100, false));
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        verify(accounts).session(1);
        verify(source).posts("creator", 0, 18, session);
        verify(source, never()).posts("creator", 300, 18, session);
    }

    @Test void authenticatedEarlyEndDoesNotClaimAllHomepageWorksWereRetrieved() {
        profileCount(128);
        storedCount(55);
        when(source.posts("creator", 0, 18, session)).thenReturn(page("visible", 100, false));
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        assertEquals("PARTIAL", finished().status());
        assertEquals("UPSTREAM_LIMITED", finished().stopReason());
        assertFalse(finished().hasMore());
    }

    @Test void removingTheOriginalAccountRestartsInsteadOfReusingItsCursor() {
        when(mapper.jobs(7, 1)).thenReturn(List.of(job("300", 3L)));
        when(accounts.accounts(1)).thenReturn(new SourceConnectionService.AccountPool(List.of(),
                new SourceConnectionService.PolicyView("ROUND_ROBIN", null, null), 0));
        when(source.posts("creator", 0, 18, session)).thenReturn(page("first", 100, false));
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        verify(accounts).session(1);
        verify(accounts, never()).accountSession(anyLong(), anyLong());
        verify(source).posts("creator", 0, 18, session);
    }

    @Test void continuationDoesNotIgnoreTheAccountPoolsRateLimitPause() {
        when(mapper.jobs(7, 1)).thenReturn(List.of(job("300", 3L)));
        when(accounts.accounts(1)).thenReturn(new SourceConnectionService.AccountPool(List.of(
                new SourceConnectionService.AccountView(3, "采集账号", "CONNECTED", true, Instant.EPOCH, Instant.EPOCH, null, null, null)),
                new SourceConnectionService.PolicyView("ROUND_ROBIN", null, Instant.parse("2026-10-19T00:01:00Z")), 1));
        assertThrows(com.vimix.common.web.BusinessException.class, () -> service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT));
        verifyNoInteractions(source);
        verify(mapper, never()).insertJob(any(), anyLong(), anyLong(), anyInt(), anyString(), any(), nullable(Long.class));
    }

    @Test void rateLimitKeepsProgressAndDoesNotRotateOrReplayTheRequest() {
        when(source.posts("creator", 0, 18, session)).thenReturn(page("first", 100, true));
        when(source.posts("creator", 100, 18, session)).thenThrow(new SourceFailure("RATE_LIMITED", "请求受限", false));
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        assertEquals("RATE_LIMITED", finished().stopReason());
        assertEquals("100", finished().nextCursor());
        assertEquals("PARTIAL", finished().status());
        assertEquals(1, finished().newCount());
        verify(accounts, times(1)).session(1);
        verify(source, times(1)).posts("creator", 100, 18, session);
    }

    @Test void cyclicUpstreamCursorStopsWithoutLoopingForever() {
        when(source.posts("creator", 0, 18, session)).thenReturn(page("first", 100, true));
        when(source.posts("creator", 100, 18, session)).thenReturn(page("second", 200, true));
        when(source.posts("creator", 200, 18, session)).thenReturn(page("third", 100, true));
        service().start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        assertEquals("CURSOR_STALLED", finished().stopReason());
        assertEquals("200", finished().nextCursor());
        verify(source, times(3)).posts(anyString(), anyLong(), anyInt(), same(session));
    }

    @Test void fullMediaQueueDoesNotAbortCatalogPagination() {
        fivePages();
        when(references.upsert(eq(1L), eq(7L), any())).thenAnswer(call -> {
            ReferenceRow row = mock(ReferenceRow.class);
            when(row.coverObjectId()).thenReturn(null);
            return new ReferenceService.Upserted(row, true);
        });
        var submissions = new AtomicInteger();
        service(task -> {
            if (submissions.getAndIncrement() == 0) task.run();
            else throw new RejectedExecutionException("test queue full");
        }).start(1, 7, CreatorSyncService.DEFAULT_PAGE_LIMIT);
        assertEquals("DONE", finished().status());
        assertEquals(5, finished().newCount());
    }
}
