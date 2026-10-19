package com.vimix.account.service;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.PolicyRow;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.model.AuthModels.VerificationRow;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 验证码按通道＋标识＋用途隔离；只存摘要，不写日志。 */
@Service
public class VerificationService {
    private static final Logger log = LoggerFactory.getLogger(VerificationService.class);

    public record SendResult(int resendSeconds, int ttlSeconds, String delivery) {
    }

    private record PendingSend(long id, String code, PolicyRow policy, Long previousId, Instant invalidatedAt) {
    }

    private final VerificationMapper mapper;
    private final MessageChannelService channels;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public VerificationService(VerificationMapper mapper, MessageChannelService channels, Clock clock,
            TransactionTemplate transactions) {
        this.mapper = mapper;
        this.channels = channels;
        this.clock = clock;
        this.transactions = transactions;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SendResult send(Channel channel, String target, Purpose purpose, Long userId) {
        channels.require(channel);
        PendingSend pending = transactions.execute(status -> prepare(channel, target, purpose, userId));
        try {
            String delivery = channels.deliver(channel, target, "【Vimix】验证码 " + pending.code() + "，"
                    + (pending.policy().ttlSeconds() / 60) + " 分钟内有效，用途：" + label(purpose), pending.code());
            return new SendResult(pending.policy().resendSeconds(), pending.policy().ttlSeconds(), delivery);
        } catch (RuntimeException failure) {
            try {
                transactions.executeWithoutResult(status -> compensate(channel, target, purpose, userId, pending));
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
                log.warn("验证码投递失败记录未清理 verificationId={} type={}", pending.id(), cleanup.getClass().getSimpleName());
            }
            throw failure;
        }
    }

    /** 只在短事务内修改验证码；父用户共享锁在投递到外部通道前释放。 */
    private PendingSend prepare(Channel channel, String target, Purpose purpose, Long userId) {
        if (userId != null) {
            mapper.lockUser(userId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "用户已不存在，无法发送验证码"));
        }
        PolicyRow policy = mapper.policy();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Optional<VerificationRow> latest = mapper.lockLatest(channel.name(), target, purpose.name());
        if (latest.isPresent() && latest.get().createdAt().plusSeconds(policy.resendSeconds()).isAfter(now)) {
            long wait = latest.get().createdAt().plusSeconds(policy.resendSeconds()).getEpochSecond() - now.getEpochSecond();
            throw new BusinessException(ErrorCode.CODE_TOO_FREQUENT, "请 " + Math.max(wait, 1) + " 秒后再发送");
        }
        mapper.invalidateOpen(channel.name(), target, purpose.name(), now);
        String code = Tokens.numericCode(policy.codeLength());
        GeneratedId id = new GeneratedId();
        if (mapper.insert(id, channel.name(), target, purpose.name(), userId, Tokens.sha256(code), now,
                now.plusSeconds(policy.ttlSeconds())) != 1) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户已不存在，无法发送验证码");
        }
        Long previousId = latest.filter(previous -> previous.usable(now)).map(VerificationRow::id).orElse(null);
        return new PendingSend(id.value(), code, policy, previousId, now);
    }

    private void compensate(Channel channel, String target, Purpose purpose, Long userId, PendingSend pending) {
        if (userId != null && mapper.lockUser(userId).isEmpty()) return;
        Optional<VerificationRow> latest = mapper.lockLatest(channel.name(), target, purpose.name());
        boolean stillLatest = latest.isPresent() && latest.get().id() == pending.id();
        if (mapper.deleteFailedDelivery(pending.id()) == 1 && stillLatest && pending.previousId() != null) {
            mapper.restoreAfterFailedDelivery(pending.previousId(), pending.invalidatedAt(), clock.instant());
        }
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
