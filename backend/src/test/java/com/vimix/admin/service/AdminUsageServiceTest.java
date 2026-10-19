package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminUsageMapper;
import com.vimix.admin.mapper.AdminUsageMapper.SummaryRow;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AdminUsageServiceTest {
    private final AdminUsageMapper mapper = mock(AdminUsageMapper.class);
    private final AdminUsageService service = new AdminUsageService(mapper);
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("credits"));

    @Test
    void permissionsAreRequiredForListAndDetailBeforeQueries() {
        var denied = new AdminPrincipal(2, "无计费权限", Set.of("users"));
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException.class,
                () -> service.search(denied, null, null, null, 1, 20)).code());
        assertThrows(BusinessException.class, () -> service.detail(denied, 1));
        verifyNoInteractions(mapper);
    }

    @Test
    void filtersValidateAndLiteralWildcardsUseTheSameCountConditions() {
        assertThrows(BusinessException.class, () -> service.search(admin, "INVALID", null, null, 1, 20));
        assertThrows(BusinessException.class, () -> service.search(admin, null, null, "INVALID", 1, 20));
        assertThrows(BusinessException.class, () -> service.search(admin, null, null, null, Integer.MAX_VALUE, 100));
        when(mapper.searchByDate("TEXT", "demo!%!!!_", "SETTLED", null, null, 100, 100)).thenReturn(List.of());
        when(mapper.countByDate("TEXT", "demo!%!!!_", "SETTLED", null, null)).thenReturn(0L);
        var page = service.search(admin, " TEXT ", " demo%!_ ", "SETTLED", 2, 200);
        assertEquals(100, page.pageSize());
        assertEquals(2, page.page());
        verify(mapper).searchByDate("TEXT", "demo!%!!!_", "SETTLED", null, null, 100, 100);
        verify(mapper).countByDate("TEXT", "demo!%!!!_", "SETTLED", null, null);
    }

    @Test
    void microAmountsRemainExactStringsAndMissingUsageRemainsNull() {
        var row = new SummaryRow(1, 2, "昵称", "demo", "TEXT", "ANALYSIS", "文字模型", "test", "SETTLED",
                0, 9007199254740993L, 2, 9007199254740995L, true, Instant.EPOCH);
        when(mapper.searchByDate(isNull(), isNull(), isNull(), isNull(), isNull(), eq(20), eq(0))).thenReturn(List.of(row));
        when(mapper.usageStats(List.of(1L))).thenReturn(List.of(new AdminUsageMapper.UsageStatsRow(1, 1, null, 1)));
        when(mapper.mediaStats(List.of(1L))).thenReturn(List.of());
        when(mapper.countByDate(null, null, null, null, null)).thenReturn(1L);
        var item = service.search(admin, "", "", "", 1, 20).list().getFirst();
        assertEquals("9007199254740995", item.consumedMicro());
        assertNull(item.textTokens());
        assertEquals("TEXT", item.contentType());
        assertEquals("ANALYSIS", item.purpose());
    }

    @Test
    void missingDetailsDoNotQueryUnrelatedData() {
        assertThrows(BusinessException.class, () -> service.detail(admin, 0));
        when(mapper.find(99)).thenReturn(null);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> service.detail(admin, 99)).code());
        verify(mapper).find(99);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void datesUseBeijingDaysForBothThePageAndTheCount() {
        Instant start = Instant.parse("2026-10-18T16:00:00Z");
        Instant end = Instant.parse("2026-10-19T16:00:00Z");
        when(mapper.searchByDate("TEXT", null, "SETTLED", start, end, 20, 0)).thenReturn(List.of());
        when(mapper.countByDate("TEXT", null, "SETTLED", start, end)).thenReturn(0L);
        service.search(admin, "TEXT", null, "SETTLED", 1, 20, LocalDate.of(2026, 10, 19), LocalDate.of(2026, 10, 19));
        verify(mapper).searchByDate("TEXT", null, "SETTLED", start, end, 20, 0);
        verify(mapper).countByDate("TEXT", null, "SETTLED", start, end);
    }

    @Test
    void reversedDatesAreRejectedBeforeDatabaseAccess() {
        BusinessException error = assertThrows(BusinessException.class, () -> service.search(admin, null, null, null,
                1, 20, LocalDate.of(2026, 10, 20), LocalDate.of(2026, 10, 19)));
        assertEquals(ErrorCode.BAD_REQUEST, error.code());
        verifyNoInteractions(mapper);
    }

    @Test
    void detailDeduplicatesBothTaskSourcesAndSortsByTaskId() {
        when(mapper.find(1)).thenReturn(new SummaryRow(1, 2, "昵称", "demo", "IMAGE", "GENERATION", "图片模型", "test",
                "SETTLED", 2, 0, 1000000, 1000000, false, Instant.EPOCH));
        when(mapper.usageStats(List.of(1L))).thenReturn(List.of());
        when(mapper.mediaStats(List.of(1L))).thenReturn(List.of());
        when(mapper.calls(1)).thenReturn(List.of());
        when(mapper.media(1)).thenReturn(List.of());
        var earlier = new AdminUsageMapper.TaskRow(7, "GENERATE", "FAILED", "MEDIA_ERROR", "生成失败", Instant.EPOCH, Instant.EPOCH);
        var later = new AdminUsageMapper.TaskRow(9, "GENERATE", "SUCCEEDED", null, null, Instant.EPOCH, Instant.EPOCH);
        var linkedOnly = new AdminUsageMapper.TaskRow(10, "GENERATE", "RUNNING", null, null, Instant.EPOCH, Instant.EPOCH);
        when(mapper.directTasks(1)).thenReturn(List.of(later, earlier));
        when(mapper.linkedTasks(1)).thenReturn(List.of(linkedOnly, earlier));
        var detail = service.detail(admin, 1);
        assertEquals(List.of(7L, 9L, 10L), detail.tasks().stream().map(t -> t.id()).toList());
        assertEquals("生成失败", detail.tasks().getFirst().errorMessage());
        verify(mapper).directTasks(1);
        verify(mapper).linkedTasks(1);
    }
}
