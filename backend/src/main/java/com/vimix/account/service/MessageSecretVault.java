package com.vimix.account.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** 消息通道密钥只以 AES-256-GCM 密文入库；AAD 绑定通道，主密钥不取环境变量。 */
@Component
public class MessageSecretVault {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PREFIX = "c1:";
    private final MessageMasterKey keys;

    public MessageSecretVault(VimixProperties properties) {
        keys = new MessageMasterKey(properties.dataPath());
    }

    /** 数据库已有密文时禁止重新创建主密钥，避免丢失文件后默默覆盖。 */
    public String encrypt(String channel, String plain, boolean hasStoredSecrets) {
        byte[] key = keys.load(!hasStoredSecrets);
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, channel, key, iv);
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                    .put(iv).put(encrypted).array());
        } catch (GeneralSecurityException ex) {
            throw failure();
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public String decrypt(String channel, String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "请在消息通道配置中重新填写密码或 API Key并保存");
        }
        byte[] key = keys.load(false);
        try {
            if (!encoded.startsWith(PREFIX)) throw failure();
            byte[] bytes = Base64.getDecoder().decode(encoded.substring(PREFIX.length()));
            if (bytes.length < 29) throw failure();
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, channel, key, Arrays.copyOf(bytes, 12));
            return new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw failure();
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static Cipher cipher(int mode, String channel, byte[] key, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(channel.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private static BusinessException failure() {
        return new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "消息通道密钥无法使用，请检查主密钥备份或重新配置密码或 API Key");
    }
}
