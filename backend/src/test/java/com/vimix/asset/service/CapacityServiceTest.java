package com.vimix.asset.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.CapacityMapper;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.membership.service.MembershipService;
import org.junit.jupiter.api.Test;

class CapacityServiceTest {
    @Test
    void deletedUserCannotReserveCreatorOrUploadCapacity() {
        CapacityMapper mapper = mock(CapacityMapper.class);
        when(mapper.lockUser(7)).thenReturn(null);
        MembershipService membership = mock(MembershipService.class);
        CapacityService service = new CapacityService(mapper, membership);
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.requireCreatorSlot(7)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.requireAssetSlot(7, AssetType.IMAGE, 10, null, true)).code());
        verify(mapper, times(2)).lockUser(7);
        verifyNoMoreInteractions(mapper);
        verifyNoInteractions(membership);
    }
}
