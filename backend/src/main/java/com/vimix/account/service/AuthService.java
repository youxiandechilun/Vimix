package com.vimix.account.service;

import com.vimix.account.mapper.UserMapper;
import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.MethodRow;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.model.AuthModels.RegistrationMethod;
import com.vimix.account.model.UserRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.CreditAccountService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 三种注册登录方式；登录不隐式注册，注册开关只限制新注册。 */
@Service
public class AuthService {

    public record AuthOptions(List<String> registrationMethods, boolean emailLoginAvailable,
            boolean phoneLoginAvailable, boolean emailDevChannel, boolean phoneDevChannel) {
    }

    public record LoginResult(String token, long userId) {
    }

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,180}\\.[^@\\s]{2,}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9]{6,15}$");
    private static final Pattern ACCOUNT = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{3,31}$");

    private final UserMapper userMapper;
    private final VerificationMapper verificationMapper;
    private final VerificationService verificationService;
    private final MessageChannelService channels;
    private final SessionService sessionService;
    private final CreditAccountService creditAccountService;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public AuthService(UserMapper userMapper, VerificationMapper verificationMapper,
            VerificationService verificationService, MessageChannelService channels,
            SessionService sessionService, CreditAccountService creditAccountService,
            PasswordEncoder passwordEncoder, Clock clock) {
        this.userMapper = userMapper;
        this.verificationMapper = verificationMapper;
        this.verificationService = verificationService;
        this.channels = channels;
        this.sessionService = sessionService;
        this.creditAccountService = creditAccountService;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    public AuthOptions options() {
        boolean email = channels.available(Channel.EMAIL);
        boolean sms = channels.available(Channel.SMS);
        List<String> methods = verificationMapper.methods().stream()
                .filter(MethodRow::enabled)
                .map(MethodRow::method)
                .filter(m -> !m.equals("EMAIL") || email)
                .filter(m -> !m.equals("PHONE") || sms)
                .toList();
        // 后台“登录注册方式”开关同时控制对应的验证码注册与验证码登录；账号密码登录始终可用（避免已有账号无法登录）
        boolean emailLogin = email && methodOpen(RegistrationMethod.EMAIL);
        boolean phoneLogin = sms && methodOpen(RegistrationMethod.PHONE);
        return new AuthOptions(methods, emailLogin, phoneLogin, email && devChannel(Channel.EMAIL), sms && devChannel(Channel.SMS));
    }

    public VerificationService.SendResult sendCode(Channel channel, String rawTarget, Purpose purpose) {
        String target = normalize(channel, rawTarget);
        Optional<UserRow> existing = findByTarget(channel, target);
        switch (purpose) {
            case REGISTER -> {
                requireMethodOpen(channel == Channel.EMAIL ? RegistrationMethod.EMAIL : RegistrationMethod.PHONE);
                if (existing.isPresent()) {
                    throw new BusinessException(ErrorCode.IDENTITY_CONFLICT, "该标识已注册，请直接登录");
                }
            }
            case LOGIN, RECOVER -> {
                if (purpose == Purpose.LOGIN) {
                    requireCodeLoginOpen(channel);
                }
                if (existing.isEmpty()) {
                    throw new BusinessException(ErrorCode.ACCOUNT_NOT_REGISTERED);
                }
            }
            case BIND -> throw new BusinessException(ErrorCode.BAD_REQUEST, "绑定验证码需登录后发送");
        }
        return verificationService.send(channel, target, purpose, existing.map(UserRow::id).orElse(null));
    }

    @Transactional
    public LoginResult registerPassword(String accountName, String password, String nickname) {
        requireMethodOpen(RegistrationMethod.PASSWORD);
        if (accountName == null || !ACCOUNT.matcher(accountName).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "账号需以字母开头，4—32 位字母、数字或下划线");
        }
        validatePassword(password);
        if (userMapper.findByAccountName(accountName).isPresent()) {
            throw new BusinessException(ErrorCode.IDENTITY_CONFLICT, "该账号已被使用");
        }
        long userId = createUser(accountName, passwordEncoder.encode(password), nickname, null, null);
        return new LoginResult(sessionService.open(userId), userId);
    }

    @Transactional
    public LoginResult registerWithCode(Channel channel, String rawTarget, String code, String password, String nickname) {
        requireMethodOpen(channel == Channel.EMAIL ? RegistrationMethod.EMAIL : RegistrationMethod.PHONE);
        String target = normalize(channel, rawTarget);
        if (findByTarget(channel, target).isPresent()) {
            throw new BusinessException(ErrorCode.IDENTITY_CONFLICT, "该标识已注册，请直接登录");
        }
        String hash = null;
        if (password != null && !password.isEmpty()) {
            validatePassword(password);
            hash = passwordEncoder.encode(password);
        }
        verificationService.verify(channel, target, Purpose.REGISTER, code);
        long userId = channel == Channel.EMAIL
                ? createUser(null, hash, nickname, target, null)
                : createUser(null, hash, nickname, null, target);
        return new LoginResult(sessionService.open(userId), userId);
    }

    @Transactional
    public LoginResult loginPassword(String identifier, String password) {
        String value = identifier == null ? "" : identifier.trim();
        Optional<UserRow> user = userMapper.findByAccountName(value);
        if (user.isEmpty() && EMAIL.matcher(value.toLowerCase(Locale.ROOT)).matches()) {
            user = userMapper.findByEmail(value.toLowerCase(Locale.ROOT)).filter(UserRow::hasVerifiedEmail);
        }
        if (user.isEmpty() && PHONE.matcher(value).matches()) {
            user = userMapper.findByPhone(value).filter(UserRow::hasVerifiedPhone);
        }
        // 与密码重置串行：等待账号行锁后重新读取密码，避免旧密码校验后补建会话。
        UserRow row = user.flatMap(candidate -> userMapper.findByIdForUpdate(candidate.id()))
                .filter(UserRow::hasPassword)
                .filter(u -> password != null && passwordEncoder.matches(password, u.passwordHash()))
                .orElseThrow(() -> new BusinessException(ErrorCode.LOGIN_FAILED));
        requireActive(row);
        return new LoginResult(sessionService.open(row.id()), row.id());
    }

    public LoginResult loginWithCode(Channel channel, String rawTarget, String code) {
        requireCodeLoginOpen(channel);
        String target = normalize(channel, rawTarget);
        UserRow row = findByTarget(channel, target)
                .filter(u -> channel == Channel.EMAIL ? u.hasVerifiedEmail() : u.hasVerifiedPhone())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCOUNT_NOT_REGISTERED));
        verificationService.verify(channel, target, Purpose.LOGIN, code);
        requireActive(row);
        return new LoginResult(sessionService.open(row.id()), row.id());
    }

    @Transactional
    public void recover(Channel channel, String rawTarget, String code, String newPassword) {
        String target = normalize(channel, rawTarget);
        validatePassword(newPassword);
        UserRow row = findByTarget(channel, target)
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCOUNT_NOT_REGISTERED));
        verificationService.verify(channel, target, Purpose.RECOVER, code);
        userMapper.updatePassword(row.id(), passwordEncoder.encode(newPassword), clock.instant());
    }

    public static String normalize(Channel channel, String raw) {
        String value = raw == null ? "" : raw.trim();
        if (channel == Channel.EMAIL) {
            value = value.toLowerCase(Locale.ROOT);
            if (!EMAIL.matcher(value).matches()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "邮箱格式不正确");
            }
        } else {
            value = value.replace(" ", "").replace("-", "");
            if (!PHONE.matcher(value).matches()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "手机号格式不正确");
            }
        }
        return value;
    }

    public static void validatePassword(String password) {
        if (password == null || password.length() < 8 || password.length() > 64
                || !password.matches(".*[A-Za-z].*") || !password.matches(".*[0-9].*")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密码需 8—64 位，且同时包含字母和数字");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密码内容过长，请减少非英文字符");
        }
    }

    private long createUser(String accountName, String passwordHash, String nickname, String email, String phone) {
        Instant now = clock.instant();
        String name = nickname == null || nickname.isBlank() ? "Vimix 用户" : nickname.trim();
        if (name.length() > 32) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "昵称不能超过 32 个字符");
        }
        GeneratedId key = new GeneratedId();
        try {
            userMapper.insert(key, accountName, passwordHash, name, email, email == null ? null : now,
                    phone, phone == null ? null : now, now);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.IDENTITY_CONFLICT);
        }
        userMapper.insertSetting(key.value(), now);
        creditAccountService.openAccount(key.value());
        return key.value();
    }

    private Optional<UserRow> findByTarget(Channel channel, String target) {
        return channel == Channel.EMAIL ? userMapper.findByEmail(target) : userMapper.findByPhone(target);
    }

    private void requireMethodOpen(RegistrationMethod method) {
        if (!methodOpen(method)) {
            throw new BusinessException(ErrorCode.REGISTRATION_CLOSED);
        }
    }

    private boolean methodOpen(RegistrationMethod method) {
        return verificationMapper.methods().stream().anyMatch(row -> row.method().equals(method.name()) && row.enabled());
    }

    private void requireCodeLoginOpen(Channel channel) {
        if (!methodOpen(channel == Channel.EMAIL ? RegistrationMethod.EMAIL : RegistrationMethod.PHONE)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, (channel == Channel.EMAIL ? "邮箱" : "手机号") + "验证码登录已关闭，请使用账号密码登录");
        }
    }

    private void requireActive(UserRow row) {
        if (!"ACTIVE".equals(row.status())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "账号已停用，请联系管理员");
        }
    }

    private boolean devChannel(Channel channel) {
        var row = verificationMapper.channel(channel.name());
        return row != null && row.isDevMailbox();
    }
}
