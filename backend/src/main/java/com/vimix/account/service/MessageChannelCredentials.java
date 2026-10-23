package com.vimix.account.service;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** 通道凭据只在服务端解析；空输入保留，旧环境配置首次编辑时迁入密文。 */
@Service
public class MessageChannelCredentials {
    private final VerificationMapper mapper;
    private final MessageSecretVault vault;
    private final SecretResolver legacy;

    public MessageChannelCredentials(VerificationMapper mapper, MessageSecretVault vault, SecretResolver legacy) {
        this.mapper = mapper;
        this.vault = vault;
        this.legacy = legacy;
    }

    public Optional<String> resolve(ChannelRow row) {
        if (hasCipher(row)) return Optional.of(vault.decrypt(row.channel(), row.secretCiphertext()));
        return legacy.resolve(row.secretEnv());
    }

    public boolean hasSecret(ChannelRow row) {
        return hasCipher(row) || legacy.resolve(row.secretEnv()).isPresent();
    }

    public String save(ChannelRow previous, String supplied, String provider, boolean required) {
        if ("NONE".equals(provider) || "DEV_MAILBOX".equals(provider)) return null;
        if (supplied != null && !supplied.isBlank()) {
            if (supplied.length() > 4096 || supplied.chars().anyMatch(Character::isISOControl)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "密码或 API Key 不能超过 4096 个字符，不能含控制字符");
            }
            return vault.encrypt(previous.channel(), supplied, mapper.configuredChannelSecrets() > 0);
        }
        if (hasCipher(previous)) {
            vault.decrypt(previous.channel(), previous.secretCiphertext());
            return previous.secretCiphertext();
        }
        Optional<String> old = legacy.resolve(previous.secretEnv());
        if (old.isPresent()) return vault.encrypt(previous.channel(), old.get(), mapper.configuredChannelSecrets() > 0);
        if (required) throw new BusinessException(ErrorCode.BAD_REQUEST,
                "EMAIL".equals(previous.channel()) ? "请填写邮箱密码或授权码" : "请填写短信服务 API Key");
        return null;
    }

    /** 审计自由文本不能包含新旧凭据；旧密文不可读时不保存未经检查的原因。 */
    public String auditReason(ChannelRow previous, String reason, String supplied, String ciphertext) {
        String safe = reason == null ? "" : reason;
        try {
            Optional<String> old = resolve(previous);
            if (old.isPresent()) safe = safe.replace(old.get(), "[凭据已隐藏]");
        } catch (BusinessException ex) {
            return "通道配置已更新；原凭据不可用，修改原因已隐藏";
        }
        if (supplied != null && !supplied.isEmpty()) safe = safe.replace(supplied, "[凭据已隐藏]");
        if (previous.secretCiphertext() != null) safe = safe.replace(previous.secretCiphertext(), "[凭据已隐藏]");
        if (ciphertext != null) safe = safe.replace(ciphertext, "[凭据已隐藏]");
        return safe;
    }

    private static boolean hasCipher(ChannelRow row) {
        return row.secretCiphertext() != null && !row.secretCiphertext().isBlank();
    }
}
