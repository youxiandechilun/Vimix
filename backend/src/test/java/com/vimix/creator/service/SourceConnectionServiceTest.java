package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.common.auth.CredentialCipher;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.mapper.SourceAccountMapper;
import com.vimix.creator.mapper.SourceAccountMapper.Account;
import com.vimix.creator.mapper.SourceAccountMapper.Policy;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SourceConnectionServiceTest {
    private final Instant now=Instant.parse("2026-10-19T00:00:00Z");
    private final SourceAccountMapper mapper=mock(SourceAccountMapper.class);
    private final CredentialCipher cipher;
    private final SourceConnectionService service;
    SourceConnectionServiceTest() {
        var props=mock(VimixProperties.class); when(props.credentialKey()).thenReturn("test-only-key");
        cipher=new CredentialCipher(props);
        service=new SourceConnectionService(mapper,cipher,Clock.fixed(now,ZoneOffset.UTC));
    }
    private Account row(long id,String status,boolean enabled) {
        return new Account(id,7,"douyin",status,cipher.encrypt("sessionid=test-"+id),"test-agent",now,now,"账号"+id,enabled,null,null,null,null);
    }
    @Test void roundRobinIsFairEvenWithTheSameTimestampAndSkipsUnavailableAccounts() {
        var policy=new AtomicReference<>(new Policy(7,"ROUND_ROBIN",null,null,now,null));
        when(mapper.lockPolicy(7)).thenAnswer(x -> policy.get());
        when(mapper.list(7)).thenReturn(List.of(row(1,"CONNECTED",true),row(2,"CONNECTED",false),row(3,"NEEDS_VERIFY",true),row(4,"CONNECTED",true)));
        doAnswer(x -> { var p=policy.get(); policy.set(new Policy(7,p.strategy(),p.preferredAccountId(),null,now,x.getArgument(1))); return 1; }).when(mapper).selected(eq(7L),anyLong());
        assertEquals(List.of(1L,4L,1L,4L),java.util.stream.IntStream.range(0,4).mapToObj(i -> service.session(7).orElseThrow().accountId()).toList());
    }
    @Test void fixedPolicyNeverSelectsAnotherAccount() {
        when(mapper.lockPolicy(7)).thenReturn(new Policy(7,"FIXED",4L,null,now,null));
        when(mapper.list(7)).thenReturn(List.of(row(1,"CONNECTED",true),row(4,"NEEDS_RELOGIN",true)));
        assertThrows(BusinessException.class,() -> service.session(7));
        verify(mapper,never()).used(anyLong(),anyLong(),any());
    }
    @Test void rateLimitPausesThePoolWithoutReplayingOnAnotherAccount() {
        Account a=row(1,"CONNECTED",true); when(mapper.find(7,1)).thenReturn(Optional.of(a));
        SourceSession session=new SourceSession(cipher.decrypt(a.credentialCipher()),"test-agent",7L,1L);
        service.recordFailure(session,"RATE_LIMITED","upstream",null);
        verify(mapper).state(eq(7L),eq(1L),eq("COOLDOWN"),anyString(),isNull());
        verify(mapper).pause(7,now.plusSeconds(60),now);
        when(mapper.lockPolicy(7)).thenReturn(new Policy(7,"ROUND_ROBIN",null,now.plusSeconds(60),now,null));
        assertThrows(BusinessException.class,() -> service.session(7));
        verify(mapper,never()).selected(anyLong(),anyLong());
    }
    @Test void anotherUsersAccountCannotBeReadOrUsed() {
        when(mapper.find(8,1)).thenReturn(Optional.empty());
        assertThrows(BusinessException.class,() -> service.accountSession(8,1));
        assertThrows(BusinessException.class,() -> service.edit(8,1,"changed",true));
        verify(mapper,never()).edit(anyLong(),anyLong(),anyString(),anyBoolean());
    }
    @Test void verificationUrlsRequireAnExactOfficialHostAndCredentialsAreRedacted() {
        assertEquals("https://verify.snssdk.com/captcha/test",SourceConnectionService.officialVerificationUrl("https://verify.snssdk.com/captcha/test"));
        for(String url:List.of("https://douyin.com.evil.test/verify","https://evil.test/?next=https://douyin.com","javascript:alert(1)","http://www.douyin.com/verify","https://user:pass@douyin.com/verify"))
            assertNull(SourceConnectionService.officialVerificationUrl(url));
        assertFalse(new SourceSession("sessionid=private","agent",7L,1L).toString().contains("private"));
    }
    @Test void anOldInFlightFailureCannotInvalidateANewLogin() {
        when(mapper.find(7,1)).thenReturn(Optional.of(row(1,"CONNECTED",true)));
        service.recordFailure(new SourceSession("sessionid=old","agent",7L,1L),"LOGIN_REQUIRED","expired",null);
        verify(mapper,never()).state(anyLong(),anyLong(),anyString(),anyString(),nullable(String.class));
    }
}
