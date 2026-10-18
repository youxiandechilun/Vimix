package com.vimix.account.service;

import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通用邮件／短信发送：
 * <ul>
 * <li>SMTP：任意标准 SMTP 服务（QQ、163、阿里云、腾讯企业邮等），配置主机、端口、加密方式、账号；密码按 secretEnv 解析。</li>
 * <li>HTTP_SMS：任意 HTTP 短信网关，按模板填充 URL、请求头和请求体；占位符 {phone} {code} {content} {sender} {secret}。</li>
 * </ul>
 * 发送成功仅表示服务商已受理，不代表已送达；日志不记录验证码、密钥与手机号全文。
 */
@Component
public class MessageSenders {

    private static final Logger log = LoggerFactory.getLogger(MessageSenders.class);

    public record SmtpConfig(String host, Integer port, String security, String username, String fromName) {
    }

    /** contentType：JSON（默认）／FORM／NONE；successContains 为空时只看 HTTP 2xx。 */
    public record SmsConfig(String url, String method, String contentType, Map<String, String> headers, String body,
            String successContains) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final JsonMapper json;
    private final SecretResolver secrets;

    public MessageSenders(JsonMapper json, SecretResolver secrets) {
        this.json = json;
        this.secrets = secrets;
    }

    public SmtpConfig smtp(ChannelRow row) {
        return parse(row.configJson(), SmtpConfig.class);
    }

    public SmsConfig sms(ChannelRow row) {
        return parse(row.configJson(), SmsConfig.class);
    }

    public void sendMail(ChannelRow row, String to, String subject, String text) {
        SmtpConfig c = smtp(row);
        if (c == null || blank(c.host()) || blank(row.sender())) {
            throw unavailable("邮件通道缺少 SMTP 主机或发件地址");
        }
        String security = c.security() == null ? "SSL" : c.security().toUpperCase();
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(c.host());
        sender.setPort(c.port() != null ? c.port() : "SSL".equals(security) ? 465 : "STARTTLS".equals(security) ? 587 : 25);
        sender.setDefaultEncoding("UTF-8");
        Properties props = sender.getJavaMailProperties();
        props.put("mail.smtp.connectiontimeout", "10000");
        props.put("mail.smtp.timeout", "15000");
        props.put("mail.smtp.writetimeout", "15000");
        if ("SSL".equals(security)) {
            props.put("mail.smtp.ssl.enable", "true");
        } else if ("STARTTLS".equals(security)) {
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.starttls.required", "true");
        }
        if (!blank(c.username())) {
            sender.setUsername(c.username());
            sender.setPassword(secrets.resolve(row.secretEnv())
                    .orElseThrow(() -> unavailable("未配置 SMTP 密码（环境变量 " + row.secretEnv() + "）")));
            props.put("mail.smtp.auth", "true");
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(new InternetAddress(row.sender(), blank(c.fromName()) ? "Vimix" : c.fromName(), "UTF-8"));
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, false);
            sender.send(message);
        } catch (Exception ex) {
            log.warn("SMTP 发送失败 host={}：{}", c.host(), ex.getMessage());
            throw unavailable("邮件发送失败：" + rootMessage(ex));
        }
    }

    public void sendSms(ChannelRow row, String phone, String code, String content) {
        SmsConfig c = sms(row);
        if (c == null || blank(c.url())) {
            throw unavailable("短信通道缺少网关地址");
        }
        String secret = secrets.resolve(row.secretEnv()).orElse("");
        Map<String, String> values = new LinkedHashMap<>();
        values.put("phone", phone);
        values.put("code", code == null ? "" : code);
        values.put("content", content);
        values.put("sender", row.sender() == null ? "" : row.sender());
        values.put("secret", secret);
        String type = c.contentType() == null ? "JSON" : c.contentType().toUpperCase();
        String method = c.method() == null ? "POST" : c.method().toUpperCase();
        String url = fill(c.url(), values, v -> URLEncoder.encode(v, StandardCharsets.UTF_8));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
        if (c.headers() != null) {
            c.headers().forEach((k, v) -> request.header(k, fill(v, values, UnaryOperator.identity())));
        }
        if ("GET".equals(method) || "NONE".equals(type) || blank(c.body())) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            String body = "FORM".equals(type)
                    ? fill(c.body(), values, v -> URLEncoder.encode(v, StandardCharsets.UTF_8))
                    : fill(c.body(), values, MessageSenders::jsonEscape);
            request.header("Content-Type", "FORM".equals(type) ? "application/x-www-form-urlencoded; charset=UTF-8"
                    : "application/json; charset=UTF-8");
            request.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw unavailable("短信网关不可达：" + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable("短信发送被中断");
        }
        String body = response.body() == null ? "" : response.body();
        if (response.statusCode() / 100 != 2 || (!blank(c.successContains()) && !body.contains(c.successContains()))) {
            log.warn("短信网关拒绝 status={} body={}", response.statusCode(), body.substring(0, Math.min(body.length(), 200)));
            throw unavailable("短信网关返回失败（HTTP " + response.statusCode() + "）：" + body.substring(0, Math.min(body.length(), 120)));
        }
    }

    /** 占位符替换；值按目标位置编码（URL、JSON 或原样）。 */
    static String fill(String template, Map<String, String> values, UnaryOperator<String> encode) {
        String out = template;
        for (Map.Entry<String, String> e : values.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", encode.apply(e.getValue()));
        }
        return out;
    }

    static String jsonEscape(String value) {
        StringBuilder sb = new StringBuilder();
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }

    private <T> T parse(String text, Class<T> type) {
        if (blank(text)) {
            return null;
        }
        try {
            return json.readValue(text, type);
        } catch (RuntimeException ex) {
            throw unavailable("通道配置格式错误");
        }
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        return m.substring(0, Math.min(m.length(), 160));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static BusinessException unavailable(String message) {
        return new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, message);
    }
}
