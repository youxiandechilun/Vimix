package com.vimix.account.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.PolicyRow;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.model.AuthModels.VerificationRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class VerificationServiceTest {
    private final VerificationMapper mapper = mock(VerificationMapper.class);
    private final MessageChannelService channels = mock(MessageChannelService.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionStatus transaction = mock(TransactionStatus.class);
    private final Instant now = Instant.parse("2026-10-20T00:00:00Z");
    private final VerificationService service = new VerificationService(mapper, channels, Clock.fixed(now, ZoneOffset.UTC),
            new TransactionTemplate(manager));

    @BeforeEach
    void fixture() {
        when(manager.getTransaction(any())).thenReturn(transaction);
        when(mapper.policy()).thenReturn(new PolicyRow(6, 300, 60, 5));
        when(mapper.lockUser(7)).thenReturn(Optional.of(7L));
        when(mapper.lockLatest(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
        when(mapper.insert(any(), anyString(), anyString(), anyString(), nullable(Long.class), anyString(), any(), any()))
                .thenAnswer(invocation -> {
                    GeneratedId id = invocation.getArgument(0);
                    id.setId(42L);
                    return 1;
                });
        when(channels.deliver(any(), anyString(), anyString(), anyString())).thenReturn("SMTP");
    }

    @Test
    void commitsShortDatabaseTransactionBeforeExternalDelivery() {
        var result = service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L);
        assertEquals("SMTP", result.delivery());
        var order = inOrder(mapper, manager, channels);
        order.verify(mapper).insert(any(), eq("EMAIL"), eq("example@example.test"), eq("BIND"), eq(7L), anyString(), eq(now), eq(now.plusSeconds(300)));
        order.verify(manager).commit(transaction);
        order.verify(channels).deliver(eq(Channel.EMAIL), eq("example@example.test"), anyString(), matches("[0-9]{6}"));
    }

    @Test
    void vanishedUserRollsBackAndDoesNotDeliver() {
        when(mapper.lockUser(7)).thenReturn(Optional.empty());
        var error = assertThrows(BusinessException.class,
                () -> service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L));
        assertEquals(ErrorCode.NOT_FOUND, error.code());
        verify(manager).rollback(transaction);
        verify(channels, never()).deliver(any(), anyString(), anyString(), anyString());
    }

    @Test
    void zeroRowAtomicInsertAlsoRejectsTheWriteWithoutDelivering() {
        doReturn(0).when(mapper).insert(any(), anyString(), anyString(), anyString(), nullable(Long.class), anyString(), any(), any());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L)).code());
        verify(manager).rollback(transaction);
        verify(channels, never()).deliver(any(), anyString(), anyString(), anyString());
    }

    @Test
    void failedDeliveryRemovesOnlyItsOwnCodeAndAllowsImmediateRetry() {
        when(channels.deliver(any(), anyString(), anyString(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE)).thenReturn("SMTP");
        assertEquals(ErrorCode.CHANNEL_UNAVAILABLE, assertThrows(BusinessException.class,
                () -> service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L)).code());
        verify(mapper).deleteFailedDelivery(42);
        assertEquals("SMTP", service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L).delivery());
        verify(mapper, times(1)).deleteFailedDelivery(anyLong());
    }

    @Test
    void successfulRecentSendKeepsExistingResendLimitAndNeverDeliversAgain() {
        when(mapper.lockLatest("EMAIL", "example@example.test", "BIND")).thenReturn(Optional.of(new VerificationRow(1,
                "EMAIL", "example@example.test", "BIND", 7L, "hash", 0, now.minusSeconds(10), now.plusSeconds(100), null, null)));
        assertEquals(ErrorCode.CODE_TOO_FREQUENT, assertThrows(BusinessException.class,
                () -> service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L)).code());
        verify(mapper, never()).insert(any(), anyString(), anyString(), anyString(), nullable(Long.class), anyString(), any(), any());
        verify(channels, never()).deliver(any(), anyString(), anyString(), anyString());
    }

    @Test
    void anonymousRegistrationStillCreatesCodeWithoutAnExistingUser() {
        assertEquals("SMTP", service.send(Channel.EMAIL, "new@example.test", Purpose.REGISTER, null).delivery());
        verify(mapper).insert(any(), eq("EMAIL"), eq("new@example.test"), eq("REGISTER"), isNull(), anyString(), any(), any());
    }

    @Test
    void failedResendRestoresOnlyThePreviouslyUsableCodeAfterDeletingItsOwnLatestCode() {
        VerificationRow previous = row(11, now.minusSeconds(61), null, null);
        VerificationRow current = row(42, now, null, null);
        when(mapper.lockLatest("EMAIL", "example@example.test", "BIND"))
                .thenReturn(Optional.of(previous), Optional.of(current));
        when(mapper.deleteFailedDelivery(42)).thenReturn(1);
        when(channels.deliver(any(), anyString(), anyString(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE));
        assertThrows(BusinessException.class,
                () -> service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L));
        var order = inOrder(mapper);
        order.verify(mapper).lockUser(7);
        order.verify(mapper).lockLatest("EMAIL", "example@example.test", "BIND");
        order.verify(mapper).invalidateOpen("EMAIL", "example@example.test", "BIND", now);
        order.verify(mapper).lockUser(7);
        order.verify(mapper).lockLatest("EMAIL", "example@example.test", "BIND");
        order.verify(mapper).deleteFailedDelivery(42);
        order.verify(mapper).restoreAfterFailedDelivery(11, now, now);
    }

    @Test
    void laterRequestOrAlreadyConsumedNewCodeCannotReenableOldCode() {
        VerificationRow previous = row(11, now.minusSeconds(61), null, null);
        when(mapper.lockLatest("EMAIL", "example@example.test", "BIND"))
                .thenReturn(Optional.of(previous), Optional.of(row(43, now, null, null)),
                        Optional.of(previous), Optional.of(row(42, now, now, null)));
        when(mapper.deleteFailedDelivery(42)).thenReturn(1, 0);
        when(channels.deliver(any(), anyString(), anyString(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE));
        for (int i = 0; i < 2; i++) {
            assertThrows(BusinessException.class,
                    () -> service.send(Channel.EMAIL, "example@example.test", Purpose.BIND, 7L));
        }
        verify(mapper, never()).restoreAfterFailedDelivery(anyLong(), any(), any());
    }

    private VerificationRow row(long id, Instant createdAt, Instant consumedAt, Instant invalidatedAt) {
        return new VerificationRow(id, "EMAIL", "example@example.test", "BIND", 7L, "hash", 0, createdAt,
                now.plusSeconds(200), consumedAt, invalidatedAt);
    }
}
