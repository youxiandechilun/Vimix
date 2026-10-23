package com.vimix.account.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

import com.sun.net.httpserver.HttpServer;
import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.account.mapper.VerificationMapper;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** 通用邮件／短信发送：HTTP 短信模板填充与成功判定、SMTP 投递（本地假服务）。 */
class MessageSendersTest {

    @TempDir
    Path dir;

    @Test
    void httpSmsFillsTemplateAndChecksSuccessMarker() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> auth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sms", ex -> {
            body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] out = "{\"code\":\"OK\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/sms";
            String config = "{\"url\":\"" + url + "\",\"method\":\"POST\",\"contentType\":\"JSON\","
                    + "\"headers\":{\"Authorization\":\"Bearer {secret}\"},"
                    + "\"body\":\"{\\\"to\\\":\\\"{phone}\\\",\\\"code\\\":\\\"{code}\\\",\\\"sign\\\":\\\"{sender}\\\"}\","
                    + "\"successContains\":\"\\\"OK\\\"\"}";
            String cipher = new MessageSecretVault(properties()).encrypt("SMS", "sms-secret", false);
            ChannelRow row = new ChannelRow("SMS", "HTTP_SMS", "UNVERIFIED", "Vimix", null, config, null, null, cipher, 1);
            senders().sendSms(row, "13800000000", "123456", "【Vimix】验证码 123456");
            assertEquals("{\"to\":\"13800000000\",\"code\":\"123456\",\"sign\":\"Vimix\"}", body.get());
            assertEquals("Bearer sms-secret", auth.get());

            ChannelRow failing = new ChannelRow("SMS", "HTTP_SMS", "UNVERIFIED", "Vimix", null,
                    config.replace("\\\"OK\\\"", "\\\"SENT\\\""), null, null, cipher, 1);
            assertThrows(BusinessException.class, () -> senders().sendSms(failing, "13800000000", "1", "x"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void smtpDeliversMessageWithPlainSession() throws Exception {
        AtomicReference<String> received = new AtomicReference<>("");
        try (ServerSocket ss = new ServerSocket(0)) {
            Thread smtp = new Thread(() -> serveOnce(ss, received));
            smtp.start();
            String config = "{\"host\":\"127.0.0.1\",\"port\":" + ss.getLocalPort() + ",\"security\":\"NONE\",\"fromName\":\"Vimix\"}";
            ChannelRow row = new ChannelRow("EMAIL", "SMTP", "UNVERIFIED", "noreply@vimix.test", null, config, null, null, null, 1);
            senders().sendMail(row, "user@vimix.test", "【Vimix】验证码", "【Vimix】验证码 654321");
            smtp.join(5000);
        }
        String data = received.get();
        assertTrue(data.contains("RCPT TO:<user@vimix.test>"), data);
        assertTrue(data.contains("MAIL FROM:<noreply@vimix.test>"), data);
    }

    private VimixProperties properties() {
        return new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s",
                "http://b", null, 0);
    }

    private MessageSenders senders() {
        return new MessageSenders(JsonMapper.builder().build(), new MessageChannelCredentials(
                mock(VerificationMapper.class), new MessageSecretVault(properties()), new SecretResolver(properties())));
    }

    @Test
    void smsFailureNeverEchoesProviderBodyOrSecret() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sms", ex -> {
            byte[] out = "rejected secret=sms-private-key code=123456".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(403, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            String config = "{\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/sms\","
                    + "\"headers\":{\"Authorization\":\"Bearer {secret}\"}}";
            String cipher = new MessageSecretVault(properties()).encrypt("SMS", "sms-private-key", false);
            ChannelRow row = new ChannelRow("SMS", "HTTP_SMS", "UNVERIFIED", "Vimix", null, config, null, null, cipher, 1);
            BusinessException error = assertThrows(BusinessException.class, () -> senders().sendSms(row, "13800000000", "123456", "test"));
            assertTrue(error.getMessage().contains("403"));
            assertFalse(error.getMessage().contains("sms-private-key"));
            assertFalse(error.getMessage().contains("123456"));
        } finally { server.stop(0); }
    }

    /** 最小 SMTP 会话：记录命令，DATA 段读到“.”为止。 */
    private static void serveOnce(ServerSocket ss, AtomicReference<String> received) {
        try (Socket s = ss.accept()) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            StringBuilder log = new StringBuilder();
            write(out, "220 fake ESMTP");
            String line;
            boolean data = false;
            while ((line = in.readLine()) != null) {
                log.append(line).append('\n');
                if (data) {
                    if (".".equals(line)) {
                        data = false;
                        write(out, "250 queued");
                    }
                    continue;
                }
                String cmd = line.toUpperCase();
                if (cmd.startsWith("EHLO") || cmd.startsWith("HELO")) {
                    write(out, "250 fake");
                } else if (cmd.startsWith("DATA")) {
                    data = true;
                    write(out, "354 end with .");
                } else if (cmd.startsWith("QUIT")) {
                    write(out, "221 bye");
                    break;
                } else {
                    write(out, "250 ok");
                }
            }
            received.set(log.toString());
        } catch (Exception ignored) {
            // 测试结束
        }
    }

    private static void write(OutputStream out, String line) throws java.io.IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
