package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReferenceServiceTitleSearchTest {
    private final ReferenceMapper mapper = mock(ReferenceMapper.class);
    private final ReferenceService service = new ReferenceService(mapper, mock(CreatorMapper.class), mock(SourceClient.class),
            mock(SourceConnectionService.class), mock(SourceMediaService.class), Clock.systemUTC());

    @Test
    void titleKeywordIsTrimmedAndEscapedBeforeBothPaginationAndCount() {
        when(mapper.listFiltered(7, 8L, "NONE", "系列", "作者", "进度!%!_!!", "likes", 2, 2)).thenReturn(List.of());
        when(mapper.countFiltered(7, 8L, "NONE", "系列", "作者", "进度!%!_!!")).thenReturn(4L);
        var result = service.list(7, 8L, "NONE", "系列", " 作者 ", " 进度%_! ", "likes", 2, 2);
        assertEquals(4, result.total());
        assertEquals(2, result.page());
        assertEquals(2, result.pageSize());
        verify(mapper).listFiltered(7, 8L, "NONE", "系列", "作者", "进度!%!_!!", "likes", 2, 2);
        verify(mapper).countFiltered(7, 8L, "NONE", "系列", "作者", "进度!%!_!!");
    }

    @Test
    void blankTitleAndLegacyCallsPreserveTheExistingKeywordSearch() {
        when(mapper.listFiltered(7, null, null, null, "作者%", null, "time", 20, 0)).thenReturn(List.of());
        service.list(7, null, null, null, "作者%", "   ", "time", 1, 20);
        service.list(7, null, null, null, " 作者% ", "time", 1, 20);
        verify(mapper, times(2)).listFiltered(7, null, null, null, "作者%", null, "time", 20, 0);
        verify(mapper, times(2)).countFiltered(7, null, null, null, "作者%", null);
    }

    @Test
    void titleLengthAndPageOverflowFailBeforeAnyQuery() {
        var error = assertThrows(BusinessException.class,
                () -> service.list(7, null, null, null, null, "题".repeat(301), "time", 1, 20));
        assertEquals(ErrorCode.BAD_REQUEST, error.code());
        assertThrows(BusinessException.class,
                () -> service.list(7, null, null, null, null, "标题", "time", Integer.MAX_VALUE, 100));
        verifyNoInteractions(mapper);
        String maxTitle = "题".repeat(300);
        when(mapper.listFiltered(7, null, null, null, null, maxTitle, "time", 100, 0)).thenReturn(List.of());
        assertEquals(100, service.list(7, null, null, null, null, maxTitle, "time", 1, 500).pageSize());
    }
}
