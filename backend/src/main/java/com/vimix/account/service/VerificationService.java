package com.vimix.account.service;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.PolicyRow;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.model.AuthModels.VerificationRow;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 验证码按通道＋标识＋用途隔离；只存摘要，不写日志。 */
@Service
public class VerificationService {

    public record SendResult(int resendSeconds, int ttlSeconds, String delivery) {
    }

    private final VerificationMapper mapper;
    private final MessageChannelService channels;
    private final Clock clock;

    public VerificationService(VerificationMapper mapper, MessageChannelService channels, Clock clock) {
        this.mapper = mapper;
        this.channels = channels;
        this.clock = clock;
    }

    @Transactional
    public SendResult send(Channel channel, String target, Purpose purpose, Long userId) {
        channels.require(channel);
        PolicyRow policy = mapper.policy();
        Instant now = clock.instant();
        Optional<VerificationRow> latest = mapper.latest(channel.name(), target, purpose.name());
        if (latest.isPresent() && latest.get().createdAt().plusSeconds(policy.resendSeconds()).isAfter(now)) {
            long wait = latest.get().createdAt().plusSeconds(policy.resendSeconds()).getEpochSecond() - now.getEpochSecond();
            throw new BusinessException(ErrorCode.CODE_TOO_FREQUENT, "请 " + Math.max(wait, 1) + " 秒后再发送");
        }
        mapper.invalidateOpen(channel.name(), target, purpose.name(), now);
        String code = Tokens.numericCode(policy.codeLength());
        mapper.insert(channel.name(), target, purpose.name(), userId, Tokens.sha256(code), now,
                now.plusSeconds(policy.ttlSeconds()));
        String delivery = channels.deliver(channel, target,
                "【Vimix】验证码 " + code + "，" + (policy.ttlSeconds() / 60) + " 分钟内有效，用途：" + label(purpose), code);
        return new SendResult(policy.resendSeconds(), policy.ttlSeconds(), delivery);
    }

    /** 校验并消费验证码；错误次数超限后失效。失败计数在独立事务中提交。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BusinessException.class)
    public void verify(Channel channel, String target, Purpose purpose, String code) {
        Instant now = clock.instant();
        VerificationRow row = mapper.latest(channel.name(), target, purpose.name())
                .filter(candidate -> candidate.usable(now))
                .orElseThrow(() -> new BusinessException(ErrorCode.CODE_INVALID));
        if (code == null || !Tokens.constantTimeEquals(Tokens.sha256(code.trim()), row.codeHash())) {
            mapper.recordFailure(row.id(), mapper.policy().maxAttempts(), now);
            throw new BusinessException(ErrorCode.CODE_INVALID);
        }
        if (mapper.consume(row.id(), now) != 1) {
            throw new BusinessException(ErrorCode.CODE_INVALID);
        }
    }

    private static String label(Purpose purpose) {
        return switch (purpose) {
            case REGISTER -> "注册";
            case LOGIN -> "登录";
            case BIND -> "绑定";
            case RECOVER -> "找回密码";
        };
    }
}
