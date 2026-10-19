package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CreatorTagOwnerTest {
    @Test
    void vanishedTagOwnerProducesNotFoundAndRollsBackWithoutNullUnboxing() {
        CreatorMapper mapper = mock(CreatorMapper.class);
        when(mapper.find(7, 9)).thenReturn(Optional.of(mock(CreatorRow.class)));
        when(mapper.tagId(7, "标签")).thenReturn(null);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        TransactionStatus transaction = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(transaction);
        var service = new CreatorService(mapper, mock(ReferenceMapper.class), mock(SourceClient.class),
                mock(SourceConnectionService.class), mock(SourceMediaService.class), mock(CapacityService.class),
                mock(CreatorSyncService.class), new TransactionTemplate(manager), Clock.systemUTC(), mock(StorageService.class));
        var error = assertThrows(BusinessException.class, () -> service.updateTags(7, 9, List.of("标签"), null));
        assertEquals(ErrorCode.NOT_FOUND, error.code());
        verify(mapper, never()).linkTag(anyLong(), anyLong());
        verify(manager).rollback(transaction);
    }
}
