package com.vimix.creator.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.model.SourceDtos.CommentPage;
import com.vimix.creator.model.SourceDtos.CreatorProfile;
import com.vimix.creator.model.SourceDtos.Download;
import com.vimix.creator.model.SourceDtos.ParsedLink;
import com.vimix.creator.model.SourceDtos.PostPage;
import com.vimix.creator.model.SourceDtos.SourceErrorBody;
import com.vimix.creator.model.SourceDtos.VideoItem;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 调用本机数据源 sidecar（F2）。会话 Cookie 只在本请求体内传递，不进入日志。 */
@Component
public class SourceClient {

    public static final String SOURCE_NAME = "f2";

    /** 数据源返回的结构化失败；code 例如 LINK_INVALID / NOT_FOUND / MEDIA_UNAVAILABLE / UPSTREAM_ERROR。 */
    public static class SourceFailure extends RuntimeException {
        private final String code;
        private final boolean retryable;

        public SourceFailure(String code, String message, boolean retryable) {
            this(code, message, retryable, null);
        }

        public SourceFailure(String code, String message, boolean retryable, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.retryable = retryable;
        }

        public String code() {
            return code;
        }

        public boolean retryable() {
            return retryable;
        }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY).build();
    private final JsonMapper json;
    private final VimixProperties properties;
    private final SourceConnectionService connections;

    public SourceClient(JsonMapper json, VimixProperties properties, SourceConnectionService connections) {
        this.json = json;
        this.properties = properties;
        this.connections = connections;
    }

    public ParsedLink parse(String url) {
        return call("/parse", Map.of("url", url), ParsedLink.class, null);
    }

    public CreatorProfile profile(String secUserId, SourceSession session) {
        return call("/creator/profile", Map.of("secUserId", secUserId), CreatorProfile.class, session);
    }

    public PostPage posts(String secUserId, long cursor, int count, SourceSession session) {
        return call("/creator/posts", Map.of("secUserId", secUserId, "cursor", cursor, "count", count), PostPage.class, session);
    }

    public VideoItem video(String awemeId, SourceSession session) {
        return call("/video/detail", Map.of("awemeId", awemeId), VideoItem.class, session);
    }

    public CommentPage comments(String awemeId, long cursor, int count, SourceSession session) {
        return call("/video/comments", Map.of("awemeId", awemeId, "cursor", cursor, "count", count), CommentPage.class, session);
    }

    public CommentPage replies(String awemeId, String commentId, long cursor, int count, SourceSession session) {
        return call("/video/replies", Map.of("awemeId", awemeId, "commentId", commentId, "cursor", cursor, "count", count),
                CommentPage.class, session);
    }

    public com.vimix.creator.model.SourceDtos.SessionCheck checkSession(SourceSession session) {
        return call("/session/check", Map.of(), com.vimix.creator.model.SourceDtos.SessionCheck.class, session);
    }

    /** 下载到 sidecar 的受控暂存目录，返回路径必须位于本机 data\temporary\source-downloads 内。 */
    public Path download(String url, SourceSession session) {
        return downloadUrls(List.of(url), session);
    }

    /** 同一作品、同一清晰度的源站备用地址，由 sidecar 有界尝试。 */
    public Path downloadUrls(List<String> urls, SourceSession session) {
        Download result = call("/media/download", Map.of("urls", urls), Download.class, session);
        Path root = properties.dataPath().resolve("temporary").resolve("source-downloads").normalize();
        Path path = Path.of(result.path()).toAbsolutePath().normalize();
        if (!path.startsWith(root)) {
            throw new SourceFailure("BAD_PATH", "数据源返回了非受控路径", false);
        }
        return path;
    }

    private <T> T call(String path, Map<String, Object> params, Class<T> type, SourceSession session) {
        if (!path.equals("/session/check")) connections.requireUsable(session);
        Map<String, Object> body = new LinkedHashMap<>(params);
        if (session != null) {
            body.put("cookie", session.cookie());
            if (session.userAgent() != null) {
                body.put("userAgent", session.userAgent());
            }
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.sourceServiceUrl() + path))
                .timeout(Duration.ofSeconds(path.equals("/media/download") ? 180 : 45))
                .header("Content-Type", "application/json")
                .header("X-Internal-Token", properties.internalToken())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "数据源服务未启动或不可达");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE);
        }
        JsonNode root = json.readTree(response.body());
        JsonNode error = root.get("error");
        if (error != null && !error.isNull()) {
            SourceErrorBody e = json.treeToValue(error, SourceErrorBody.class);
            connections.recordFailure(session, e.code(), e.message(), e.verificationUrl());
            throw new SourceFailure(e.code(), e.message(), Boolean.TRUE.equals(e.retryable()));
        }
        if (response.statusCode() != 200 || root.get("data") == null) {
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "数据源返回异常");
        }
        return json.treeToValue(root.get("data"), type);
    }

    /** 本次调用所用的采集会话（来自当前用户的连接）；为空时 sidecar 使用访客身份，覆盖受限。 */
    public record SourceSession(String cookie, String userAgent, Long userId, Long accountId) {
        public SourceSession(String cookie, String userAgent) { this(cookie, userAgent, null, null); }
        @Override public String toString() { return "SourceSession[accountId=" + accountId + "]"; }
    }
}
