package com.vimix.account.service;

import com.vimix.account.mapper.UserMapper;
import com.vimix.account.mapper.UserSettingMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.model.UserRow;
import com.vimix.account.model.UserSettingRow;
import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.membership.service.MembershipService;
import com.vimix.membership.service.MembershipService.Effective;
import java.io.InputStream;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 账号资料、绑定、密码与通用设置。 */
@Service
public class AccountService {

    public record MembershipBadge(String planName, int levelRank, boolean isMember, String badgeColor, Instant endsAt) {
    }

    public record Profile(long id, String nickname, String avatarUrl, String accountName, String email,
            boolean emailVerified, String phone, boolean phoneVerified, boolean hasPassword, MembershipBadge membership,
            String displayTimezone, boolean isDev, Instant createdAt) {
    }

    private final UserMapper userMapper;
    private final UserSettingMapper settingMapper;
    private final VerificationService verificationService;
    private final MembershipService membershipService;
    private final StorageService storage;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public AccountService(UserMapper userMapper, UserSettingMapper settingMapper,
            VerificationService verificationService, MembershipService membershipService, StorageService storage,
            PasswordEncoder passwordEncoder, Clock clock) {
        this.userMapper = userMapper;
        this.settingMapper = settingMapper;
        this.verificationService = verificationService;
        this.membershipService = membershipService;
        this.storage = storage;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    public Profile profile(long userId) {
        UserRow user = user(userId);
        Effective effective = membershipService.effective(userId);
        MembershipBadge badge = new MembershipBadge(effective.plan().planName(), effective.plan().levelRank(),
                effective.isMember(), effective.plan().badgeColor(),
                effective.isMember() ? effective.entitlement().endsAt() : null);
        UserSettingRow setting = settingMapper.find(userId);
        return new Profile(user.id(), user.nickname(), storage.signedUrl(user.avatarObjectId()), user.accountName(),
                mask(user.email(), true), user.hasVerifiedEmail(), mask(user.phone(), false), user.hasVerifiedPhone(),
                user.hasPassword(), badge, setting == null ? null : setting.displayTimezone(), user.isDev(),
                user.createdAt());
    }

    public Profile updateNickname(long userId, String nickname) {
        String value = nickname == null ? "" : nickname.trim();
        if (value.isEmpty() || value.length() > 32) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "昵称需为 1—32 个字符");
        }
        UserRow user = user(userId);
        userMapper.updateProfile(userId, value, user.avatarObjectId(), clock.instant());
        return profile(userId);
    }

    @Transactional
    public Profile updateAvatar(long userId, InputStream input) {
        StorageService.Staged staged = storage.stage(input, 5L * 1024 * 1024);
        if (staged.probe().kind() != MediaKind.IMAGE) {
            storage.discard(staged.path());
            throw new BusinessException(ErrorCode.FILE_REJECTED, "头像仅支持 JPEG、PNG 或 WebP 图片");
        }
        ObjectRow object = storage.commit(userId, Scope.PERSISTENT, staged);
        UserRow user = user(userId);
        userMapper.updateProfile(userId, user.nickname(), object.id(), clock.instant());
        if (user.avatarObjectId() != null && user.avatarObjectId() != object.id()) {
            storage.deleteIfUnreferenced(user.avatarObjectId());
        }
        return profile(userId);
    }

    public VerificationService.SendResult sendBindCode(long userId, Channel channel, String rawTarget) {
        String target = AuthService.normalize(channel, rawTarget);
        ensureNotTaken(userId, channel, target);
        return verificationService.send(channel, target, Purpose.BIND, userId);
    }

    @Transactional
    public Profile bind(long userId, Channel channel, String rawTarget, String code) {
        String target = AuthService.normalize(channel, rawTarget);
        ensureNotTaken(userId, channel, target);
        verificationService.verify(channel, target, Purpose.BIND, code);
        Instant now = clock.instant();
        if (channel == Channel.EMAIL) {
            userMapper.updateEmail(userId, target, now, now);
        } else {
            userMapper.updatePhone(userId, target, now, now);
        }
        return profile(userId);
    }

    @Transactional
    public Profile unbind(long userId, Channel channel) {
        UserRow user = user(userId);
        boolean bound = channel == Channel.EMAIL ? user.hasVerifiedEmail() : user.hasVerifiedPhone();
        if (!bound) {
            return profile(userId);
        }
        boolean otherCodeLogin = channel == Channel.EMAIL ? user.hasVerifiedPhone() : user.hasVerifiedEmail();
        boolean passwordLogin = user.hasPassword() && (user.accountName() != null || otherCodeLogin);
        if (!otherCodeLogin && !passwordLogin) {
            throw new BusinessException(ErrorCode.LAST_LOGIN_METHOD);
        }
        Instant now = clock.instant();
        if (channel == Channel.EMAIL) {
            userMapper.updateEmail(userId, null, null, now);
        } else {
            userMapper.updatePhone(userId, null, null, now);
        }
        return profile(userId);
    }

    public void changePassword(long userId, String oldPassword, String newPassword) {
        UserRow user = user(userId);
        if (user.hasPassword() && (oldPassword == null || !passwordEncoder.matches(oldPassword, user.passwordHash()))) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED, "原密码不正确");
        }
        AuthService.validatePassword(newPassword);
        userMapper.updatePassword(userId, passwordEncoder.encode(newPassword), clock.instant());
    }

    public UserSettingRow settings(long userId) {
        return settingMapper.find(userId);
    }

    public UserSettingRow updateSettings(long userId, UserSettingRow update) {
        if (update.displayTimezone() != null && !update.displayTimezone().isBlank()) {
            try {
                ZoneId.of(update.displayTimezone());
            } catch (DateTimeException ex) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "时区无效");
            }
        }
        if (update.cacheLimitMb() < 256 || update.cacheLimitMb() > 102400) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "缓存上限需在 256MB—100GB 之间");
        }
        settingMapper.update(userId, update, clock.instant());
        return settingMapper.find(userId);
    }

    private void ensureNotTaken(long userId, Channel channel, String target) {
        var owner = channel == Channel.EMAIL ? userMapper.findByEmail(target) : userMapper.findByPhone(target);
        if (owner.isPresent() && owner.get().id() != userId) {
            throw new BusinessException(ErrorCode.IDENTITY_CONFLICT, "该标识已绑定其他账号，不会自动合并");
        }
    }

    private UserRow user(long userId) {
        return userMapper.findById(userId).orElseThrow(BusinessException::notFound);
    }

    static String mask(String value, boolean email) {
        if (value == null) {
            return null;
        }
        if (email) {
            int at = value.indexOf('@');
            return at <= 1 ? "*" + value.substring(Math.max(at, 0)) : value.charAt(0) + "***" + value.substring(at);
        }
        return value.length() <= 7 ? "****" : value.substring(0, 3) + "****" + value.substring(value.length() - 4);
    }
}
