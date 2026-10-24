package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.account.mapper.SessionMapper;
import com.vimix.account.mapper.UserMapper;
import com.vimix.account.model.UserRow;
import com.vimix.account.service.AuthService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AdminUserPasswordServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-24T00:00:00Z");
    private final UserMapper users = mock(UserMapper.class);
    private final SessionMapper sessions = mock(SessionMapper.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final AdminAuthService audit = mock(AdminAuthService.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionStatus transaction = mock(TransactionStatus.class);
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("users"));
    private final AdminUserPasswordService service = new AdminUserPasswordService(users, sessions, passwords,
            audit, Clock.fixed(NOW, ZoneOffset.UTC), new TransactionTemplate(manager));

    @BeforeEach
    void fixture() {
        when(manager.getTransaction(any())).thenReturn(transaction);
        when(users.findById(7)).thenReturn(Optional.of(new UserRow(7, "test-user", "old-hash", "测试用户", null,
                null, null, null, null, "DISABLED", false, NOW)));
        when(passwords.encode("Changed123")).thenReturn("new-encoded-hash");
        when(users.updatePassword(7, "new-encoded-hash", NOW)).thenReturn(1);
    }

    @Test
    void permissionsAndInvalidInputNeverReachDatabaseOrEncoder() {
        var restricted = new AdminPrincipal(2, "只读", Set.of("models"));
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException.class,
                () -> service.resetPassword(restricted, 7, "Changed123", "协助找回账号")).code());
        for (long id : new long[] { 0, -1 }) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> service.resetPassword(admin, id, "Changed123", "协助找回账号")).code());
        }
        for (String password : new String[] { null, "", "Abc1234", "a".repeat(65), "abcdefgh", "12345678",
                "中".repeat(24) + "Ab1" }) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> service.resetPassword(admin, 7, password, "协助找回账号")).code());
        }
        for (String reason : new String[] { null, "  ", "长".repeat(501) }) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> service.resetPassword(admin, 7, "Changed123", reason)).code());
        }
        verifyNoInteractions(users, sessions, passwords, audit, manager);
    }

    @Test
    void passwordValidationAcceptsTheCharacterAndUtf8ByteBoundaries() {
        assertDoesNotThrow(() -> AuthService.validatePassword("Abc12345"));
        assertDoesNotThrow(() -> AuthService.validatePassword("a".repeat(63) + "1"));
        assertDoesNotThrow(() -> AuthService.validatePassword("中".repeat(23) + "Ab1"));
    }

    @Test
    void hashUpdateSessionRevocationAndSanitizedAuditCommitInOrderWithoutEnablingUser() {
        service.resetPassword(admin, 7, "Changed123", "  协助找回账号  ");
        var order = inOrder(users, passwords, sessions, audit, manager);
        order.verify(users).findById(7);
        order.verify(passwords).encode("Changed123");
        order.verify(users).updatePassword(7, "new-encoded-hash", NOW);
        order.verify(sessions).deleteByUserId(7);
        order.verify(audit).audit(1L, "USER_PASSWORD_RESET", "user", "7", "协助找回账号",
                "已重置用户密码并撤销全部已有登录会话");
        order.verify(manager).commit(transaction);
        verify(users, never()).updateStatus(anyLong(), anyString(), any());
        verify(manager, never()).rollback(any());
    }

    @Test
    void aPasswordAccidentallyIncludedInReasonIsRedactedFromAudit() {
        service.resetPassword(admin, 7, "Changed123", "协助找回 Changed123 账号");
        verify(audit).audit(eq(1L), eq("USER_PASSWORD_RESET"), eq("user"), eq("7"),
                eq("协助找回 [密码已隐藏] 账号"), eq("已重置用户密码并撤销全部已有登录会话"));
    }

    @Test
    void auditReasonLengthIsCheckedAfterTrimming() {
        service.resetPassword(admin, 7, "Changed123", "  " + "原".repeat(500) + "  ");
        verify(audit).audit(eq(1L), eq("USER_PASSWORD_RESET"), eq("user"), eq("7"),
                eq("原".repeat(500)), anyString());
    }

    @Test
    void auditRedactsPasswordsWithTrailingWhitespaceBeforeTrimmingTheReason() {
        when(passwords.encode("Changed123 ")).thenReturn("new-encoded-hash");
        service.resetPassword(admin, 7, "Changed123 ", "  帮助用户重置为 Changed123 ");
        verify(audit).audit(eq(1L), eq("USER_PASSWORD_RESET"), eq("user"), eq("7"),
                eq("帮助用户重置为 [密码已隐藏]"), anyString());
    }

    @Test
    void missingUserDoesNotUpdatePasswordOrRevokeSessions() {
        when(users.findById(7)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.resetPassword(admin, 7, "Changed123", "协助找回账号")).code());
        verify(users).findById(7);
        verifyNoMoreInteractions(users);
        verifyNoInteractions(passwords, sessions, audit);
        verify(manager).rollback(transaction);
    }

    @Test
    void unexpectedAffectedRowsRollBackAndNeverReportSuccess() {
        when(users.updatePassword(7, "new-encoded-hash", NOW)).thenReturn(0, 2);
        for (int i = 0; i < 2; i++) {
            assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                    () -> service.resetPassword(admin, 7, "Changed123", "协助找回账号")).code());
        }
        verifyNoInteractions(sessions, audit);
        verify(manager, times(2)).rollback(transaction);
        verify(manager, never()).commit(any());
    }

    @Test
    void auditOrSessionFailureRollsBackInsteadOfCommittingPartialReset() {
        doThrow(new IllegalStateException("审计不可写")).when(audit)
                .audit(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThrows(IllegalStateException.class,
                () -> service.resetPassword(admin, 7, "Changed123", "协助找回账号"));
        when(sessions.deleteByUserId(7)).thenThrow(new IllegalStateException("会话不可写"));
        assertThrows(IllegalStateException.class,
                () -> service.resetPassword(admin, 7, "Changed123", "协助找回账号"));
        verify(manager, times(2)).rollback(transaction);
        verify(manager, never()).commit(any());
    }

    @Test
    void lockFailureReturnsConflictWithoutDatabaseDetails() {
        when(users.updatePassword(7, "new-encoded-hash", NOW))
                .thenThrow(new PessimisticLockingFailureException("SQL private_table"));
        var error = assertThrows(BusinessException.class,
                () -> service.resetPassword(admin, 7, "Changed123", "协助找回账号"));
        assertEquals(ErrorCode.CONFLICT, error.code());
        assertFalse(error.getMessage().contains("SQL"));
        verifyNoInteractions(sessions, audit);
        verify(manager).rollback(transaction);
    }
}
