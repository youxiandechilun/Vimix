package com.vimix.account.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class MessageCredentialsDeliveryTest {
    @TempDir Path directory;

    private VimixProperties properties() {
        return new VimixProperties("local", directory.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
    }

    private MessageSecretVault vault() { return new MessageSecretVault(properties()); }
    private MessageSenders senders() {
        return new MessageSenders(JsonMapper.builder().build(), new MessageChannelCredentials(
                mock(VerificationMapper.class), vault(), new SecretResolver(properties())));
    }

    private ChannelRow email(int port) {
        String config = "{\"host\":\"127.0.0.1\",\"port\":" + port
                + ",\"security\":\"NONE\",\"username\":\"sender@example.test\"}";
        return new ChannelRow("EMAIL", "SMTP", "UNVERIFIED", "sender@example.test", null, config, null, null,
                vault().encrypt("EMAIL", "smtp-private-password", false), 1);
    }

    @Test void encryptedPasswordAuthenticatesAgainstActualLocalSmtp() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<String> password = new CompletableFuture<>();
            Thread thread = new Thread(() -> smtp(server, password, false));
            thread.setDaemon(true);
            thread.start();
            senders().sendMail(email(server.getLocalPort()), "receiver@example.test", "本机测试", "测试内容");
            assertEquals("smtp-private-password", password.get(3, TimeUnit.SECONDS));
            thread.join(3000);
            assertFalse(thread.isAlive());
        }
    }

    @Test void smtpProviderErrorCannotEchoPasswordIntoApplicationError() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<String> password = new CompletableFuture<>();
            Thread thread = new Thread(() -> smtp(server, password, true));
            thread.setDaemon(true);
            thread.start();
            BusinessException error = assertThrows(BusinessException.class, () -> senders().sendMail(
                    email(server.getLocalPort()), "receiver@example.test", "本机测试", "测试内容"));
            assertFalse(error.getMessage().contains("smtp-private-password"));
            assertNull(error.getCause());
            thread.join(3000);
        }
    }

    @Test void invalidHeaderCredentialFailsBeforeNetworkWithoutEchoingSecret() {
        String secret = "test-key-中";
        String config = "{\"url\":\"http://127.0.0.1:1/sms\",\"headers\":{\"Authorization\":\"Bearer {secret}\"}}";
        ChannelRow row = new ChannelRow("SMS", "HTTP_SMS", "UNVERIFIED", "Vimix", null, config, null, null,
                vault().encrypt("SMS", secret, false), 1);
        BusinessException error = assertThrows(BusinessException.class, () -> senders().sendSms(row, "13800000000", "123456", "测试"));
        assertTrue(error.getMessage().contains("请求配置无效"));
        assertFalse(error.getMessage().contains(secret));
        assertNull(error.getCause());
    }

    @Test void channelBindingAndMissingMasterKeyFailWithoutReplacingKey() throws Exception {
        String encrypted = vault().encrypt("EMAIL", "private-password", false);
        assertThrows(BusinessException.class, () -> vault().decrypt("SMS", encrypted));
        Path key = directory.resolve("secrets/message-master.key");
        Files.delete(key);
        assertThrows(BusinessException.class, () -> vault().encrypt("SMS", "next-password", true));
        assertFalse(Files.exists(key));
    }

    private static void smtp(ServerSocket server, CompletableFuture<String> password, boolean reject) {
        try (var socket = server.accept()) {
            socket.setSoTimeout(20000);
            var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            OutputStream output = socket.getOutputStream();
            write(output, "220 local-test ESMTP");
            boolean data = false;
            int auth = 0;
            String line;
            while ((line = input.readLine()) != null) {
                if (auth == 1) { auth = 2; write(output, "334 UGFzc3dvcmQ6"); continue; }
                if (auth == 2) {
                    auth = 0;
                    String decoded = new String(Base64.getDecoder().decode(line), StandardCharsets.UTF_8);
                    password.complete(decoded);
                    write(output, reject ? "535 rejected smtp-private-password" : "235 authenticated");
                    continue;
                }
                if (data) {
                    if (".".equals(line)) { data = false; write(output, "250 queued"); }
                } else if (line.startsWith("EHLO")) {
                    write(output, "250-local-test");
                    write(output, "250 AUTH LOGIN");
                } else if (line.startsWith("AUTH LOGIN")) {
                    boolean initialUsername = line.length() > "AUTH LOGIN".length();
                    auth = initialUsername ? 2 : 1;
                    write(output, initialUsername ? "334 UGFzc3dvcmQ6" : "334 VXNlcm5hbWU6");
                } else if (line.startsWith("DATA")) {
                    data = true;
                    write(output, "354 end with dot");
                } else if (line.startsWith("QUIT")) {
                    write(output, "221 bye");
                    return;
                } else { write(output, "250 ok"); }
            }
        } catch (Exception error) { password.completeExceptionally(error); }
    }

    private static void write(OutputStream output, String line) throws java.io.IOException {
        output.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }
}
