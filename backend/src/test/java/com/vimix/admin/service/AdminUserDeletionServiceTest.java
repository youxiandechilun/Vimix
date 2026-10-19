package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminUserDeletionMapper;
import com.vimix.admin.mapper.AdminUserDeletionMapper.CreditBalance;
import com.vimix.admin.mapper.AdminUserDeletionMapper.References;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AdminUserDeletionServiceTest {
    private final AdminUserDeletionMapper mapper = mock(AdminUserDeletionMapper.class);
    private final AdminAuthService audit = mock(AdminAuthService.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionStatus transaction = mock(TransactionStatus.class);
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("users"));
    private final AdminUserDeletionService service = new AdminUserDeletionService(mapper, audit,
            new TransactionTemplate(manager));

    @BeforeEach
    void fixture() {
        when(manager.getTransaction(any())).thenReturn(transaction);
        when(mapper.lockUser(7)).thenReturn(Optional.of(7L));
        when(mapper.lockCreditAccount(7)).thenReturn(Optional.of(new CreditBalance(0, 0, 0)));
        when(mapper.references(7)).thenReturn(new References(false, false, false, false, false, false, false));
        when(mapper.deleteEmptyCreditAccount(7)).thenReturn(1);
        when(mapper.deleteUser(7)).thenReturn(1);
    }

    @Test
    void permissionsAndRequiredReasonAreValidatedBeforeDatabaseAccess() {
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException.class,
                () -> service.delete(new AdminPrincipal(2, "只读", Set.of("models")), 7, "清理测试用户")).code());
        for (String reason : new String[] { null, " ", "长".repeat(501) }) {
            assertEquals(ErrorCode.BAD_REQUEST,
                    assertThrows(BusinessException.class, () -> service.delete(admin, 7, reason)).code());
        }
        assertEquals(ErrorCode.BAD_REQUEST,
                assertThrows(BusinessException.class, () -> service.delete(admin, 0, "清理测试用户")).code());
        verifyNoInteractions(mapper, audit, manager);
    }

    @Test
    void newUserWithDefaultEmptyCreditAccountCanBePhysicallyDeletedAndAudited() {
        service.delete(admin, 7, "  清理测试用户  ");
        var order = inOrder(mapper, audit, manager);
        order.verify(mapper).lockUser(7);
        order.verify(mapper).lockCreditAccount(7);
        order.verify(mapper).references(7);
        order.verify(mapper).deleteEmptyCreditAccount(7);
        order.verify(mapper).deleteSourcePolicy(7);
        order.verify(mapper).deleteSourceConnections(7);
        order.verify(mapper).deleteVerificationCodes(7);
        order.verify(mapper).deleteNotifications(7);
        order.verify(mapper).deleteCreatorTags(7);
        order.verify(mapper).deleteUser(7);
        order.verify(audit).audit(eq(1L), eq("USER_DELETE"), eq("user"), eq("7"), eq("清理测试用户"), anyString());
        order.verify(manager).commit(transaction);
        verify(manager, never()).rollback(any());
    }

    @Test
    void userWithoutAnAccountRowAlsoCanBeDeleted() {
        when(mapper.lockCreditAccount(7)).thenReturn(Optional.empty());
        service.delete(admin, 7, "清理不完整测试用户");
        verify(mapper, never()).deleteEmptyCreditAccount(anyLong());
        verify(mapper).deleteUser(7);
        verify(manager).commit(transaction);
    }

    @Test
    void allBusinessReferenceCategoriesHaveAccurateChineseConflictsAndRemainUntouched() {
        when(mapper.references(7)).thenReturn(new References(true, true, true, true, true, true, true));
        BusinessException error = assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
        assertEquals(ErrorCode.CONFLICT, error.code());
        for (String label : new String[] { "订单", "会员权益", "账本", "计费", "作品", "素材", "参考视频", "停用" }) {
            assertTrue(error.getMessage().contains(label));
        }
        verify(mapper, never()).deleteEmptyCreditAccount(anyLong());
        verify(mapper, never()).deleteUser(anyLong());
        verifyNoInteractions(audit);
        verify(manager).rollback(transaction);
    }

    @Test
    void nonZeroAccountIsProtectedEvenWithoutAnyRecordedHistory() {
        when(mapper.lockCreditAccount(7)).thenReturn(Optional.of(new CreditBalance(100, 20, 10)));
        var error = assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
        assertEquals(ErrorCode.CONFLICT, error.code());
        assertTrue(error.getMessage().contains("冻结资金"));
        verify(mapper, never()).deleteUser(anyLong());
        verify(manager).rollback(transaction);
    }

    @Test
    void missingUserIsNotFoundAndDoesNotInspectOrCleanDependencies() {
        when(mapper.lockUser(7)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理")).code());
        verify(mapper).lockUser(7);
        verifyNoMoreInteractions(mapper);
        verifyNoInteractions(audit);
    }

    @Test
    void concurrentReferencesAndLockFailuresBecomeChineseConflictWithoutSql() {
        when(mapper.deleteUser(7)).thenThrow(new DataIntegrityViolationException("SQL secret table"))
                .thenThrow(new PessimisticLockingFailureException("SQL lock timeout"));
        for (int i = 0; i < 2; i++) {
            var error = assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
            assertEquals(ErrorCode.CONFLICT, error.code());
            assertFalse(error.getMessage().contains("SQL"));
        }
        verify(manager, times(2)).rollback(transaction);
        verifyNoInteractions(audit);
    }

    @Test
    void conditionalDeleteAndAuditFailuresRollBackInsteadOfReportingSuccess() {
        when(mapper.deleteEmptyCreditAccount(7)).thenReturn(0);
        assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
        verify(mapper, never()).deleteUser(anyLong());
        when(mapper.deleteEmptyCreditAccount(7)).thenReturn(1);
        doThrow(new IllegalStateException("审计不可写")).when(audit).audit(anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString());
        assertThrows(IllegalStateException.class, () -> service.delete(admin, 7, "清理"));
        verify(manager, times(2)).rollback(transaction);
        verify(manager, never()).commit(any());
    }
}
