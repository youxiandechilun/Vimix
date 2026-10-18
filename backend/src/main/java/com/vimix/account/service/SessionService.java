package com.vimix.account.service;

import com.vimix.account.mapper.SessionMapper;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.Tokens;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 用户登录会话：不透明令牌，库内只存摘要。 */
@Service
public class SessionService {

    private final SessionMapper sessionMapper;
    private final VimixProperties properties;
    private final Clock clock;

    public SessionService(SessionMapper sessionMapper, VimixProperties properties, Clock clock) {
        this.sessionMapper = sessionMapper;
        this.properties = properties;
        this.clock = clock;
    }

    public String open(long userId) {
        String token = Tokens.newToken();
        Instant now = clock.instant();
        sessionMapper.insert(Tokens.sha256(token), userId, now,
                now.plus(Duration.ofHours(properties.sessionTtlHours())));
        return token;
    }

    public CurrentUser authenticate(String token) {
        Instant now = clock.instant();
        String hash = Tokens.sha256(token);
        long userId = sessionMapper.findActiveUser(hash, now)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        sessionMapper.touch(hash, now);
        return new CurrentUser(userId);
    }

    public void close(String token) {
        sessionMapper.delete(Tokens.sha256(token));
    }

    public void closeOthers(long userId, String keepToken) {
        sessionMapper.deleteOthers(userId, Tokens.sha256(keepToken));
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 60_000L)
    public void purgeExpired() {
        sessionMapper.deleteExpired(clock.instant());
    }
}
