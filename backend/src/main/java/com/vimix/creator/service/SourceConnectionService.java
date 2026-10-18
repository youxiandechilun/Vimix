package com.vimix.creator.service;

import com.vimix.common.auth.CredentialCipher;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.model.CreatorRows.ConnectionRow;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户自己的抖音采集会话：由 Electron 隔离登录窗口交接，按用户加密保存；Agent 与渲染层只见状态。
 * 未连接时使用访客身份，覆盖范围受限且如实显示。
 */
@Service
public class SourceConnectionService {

    public static final String PLATFORM = "douyin";

    /** status: NONE / CONNECTED / NEEDS_RELOGIN */
    public record ConnectionStatus(String status, Instant connectedAt, Instant verifiedAt) {
    }

    private final CreatorMapper mapper;
    private final CredentialCipher cipher;
    private final Clock clock;

    public SourceConnectionService(CreatorMapper mapper, CredentialCipher cipher, Clock clock) {
        this.mapper = mapper;
        this.cipher = cipher;
        this.clock = clock;
    }

    public ConnectionStatus status(long userId) {
        return mapper.activeConnection(userId, PLATFORM)
                .map(c -> new ConnectionStatus(c.status(), c.createdAt(), c.verifiedAt()))
                .orElse(new ConnectionStatus("NONE", null, null));
    }

    @Transactional
    public ConnectionStatus connect(long userId, String cookie, String userAgent) {
        if (cookie == null || cookie.isBlank() || cookie.length() > 16_000 || !cookie.contains("=")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "未取得有效的抖音登录会话");
        }
        Instant now = clock.instant();
        mapper.updateConnectionStatus(userId, PLATFORM, "REVOKED", now);
        mapper.insertConnection(userId, PLATFORM, cipher.encrypt(cookie),
                userAgent == null ? null : userAgent.substring(0, Math.min(userAgent.length(), 300)), now);
        return status(userId);
    }

    public void revoke(long userId) {
        mapper.updateConnectionStatus(userId, PLATFORM, "REVOKED", clock.instant());
    }

    public void markNeedsRelogin(long userId) {
        mapper.updateConnectionStatus(userId, PLATFORM, "NEEDS_RELOGIN", clock.instant());
    }

    /** 仅供后端适配层调用；返回空表示使用访客身份。 */
    public Optional<SourceSession> session(long userId) {
        Optional<ConnectionRow> row = mapper.activeConnection(userId, PLATFORM).filter(c -> "CONNECTED".equals(c.status()));
        return row.map(c -> new SourceSession(cipher.decrypt(c.credentialCipher()), c.userAgent()));
    }
}
