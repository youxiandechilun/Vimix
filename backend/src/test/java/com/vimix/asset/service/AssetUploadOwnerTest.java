package com.vimix.asset.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AssetUploadOwnerTest {
    @Test
    void failedParentGuardCannotStartFileStreamingOrLeaveUploadReservation() {
        AssetMapper mapper = mock(AssetMapper.class);
        StorageService storage = mock(StorageService.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        TransactionStatus transaction = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(transaction);
        var service = new AssetService(mapper, storage, mock(CapacityService.class), new TransactionTemplate(manager), Clock.systemUTC());
        var input = new ByteArrayInputStream(new byte[] { 1 });
        var error = assertThrows(BusinessException.class,
                () -> service.upload(7, AssetType.IMAGE, new AssetService.UploadSource("测试.png", 1, input), "测试"));
        assertEquals(ErrorCode.NOT_FOUND, error.code());
        assertEquals(1, input.available());
        verifyNoInteractions(storage);
        verify(mapper, never()).finishUpload(anyLong(), anyString(), nullable(Long.class), nullable(String.class), any());
        verify(manager).rollback(transaction);
    }
}
