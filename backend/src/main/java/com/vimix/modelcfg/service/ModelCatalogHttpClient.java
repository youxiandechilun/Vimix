package com.vimix.modelcfg.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.TraceIdFilter;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InterruptedIOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.PortUnreachableException;
import java.net.SocketException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLProtocolException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 有界读取 OpenAI / Anthropic 模型目录；永不跟随重定向，避免转发管理员凭据。 */
@Component
public class ModelCatalogHttpClient {
    public record DiscoveredModel(String modelId, String displayName) { }
    public record DiscoveryResult(List<DiscoveredModel> models, boolean truncated) { }
    private static final int MAX_MODELS = 2000;
    private static final int MAX_PAGES = 10;
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(ModelCatalogHttpClient.class);
    private final JsonMapper json;
    private final HttpClient http;
    private final Duration timeout;

    @Autowired
    public ModelCatalogHttpClient(JsonMapper json) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build(), Duration.ofSeconds(30));
    }

    ModelCatalogHttpClient(JsonMapper json, HttpClient http, Duration timeout) {
        if (http.followRedirects() != HttpClient.Redirect.NEVER) throw new IllegalArgumentException("模型目录请求不能跟随重定向");
        this.json = json; this.http = http; this.timeout = timeout;
    }

    public DiscoveryResult discover(String baseUrl, String key, String protocol) {
        var found = new LinkedHashMap<String, DiscoveredModel>();
        long deadline = System.nanoTime() + timeout.toNanos();
        String cursor = null;
        boolean anthropic = "anthropic-models".equals(protocol) || "anthropic-messages".equals(protocol);
        String catalogBase = baseUrl.replaceAll("/+$", "");
        boolean directoryProtocol = "openai-models".equals(protocol) || "anthropic-models".equals(protocol);
        if (directoryProtocol && URI.create(catalogBase).getPath().isEmpty()) catalogBase += "/v1";
        if ("yuanai-video".equals(protocol) && !catalogBase.endsWith("/v1")) catalogBase += "/v1";
        for (int page = 0; page < MAX_PAGES; page++) {
            String address = catalogBase + "/models" + (anthropic ? "?limit=100" : "");
            if (cursor != null) address += (anthropic ? "&" : "?") + "after_id=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
            JsonNode root = readPage(address, key, anthropic, deadline);
            JsonNode data = root.path("data");
            if (!data.isArray()) throw invalid();
            for (JsonNode item : data) {
                if (!item.isObject() || !item.path("id").isString()) throw invalid();
                String id = item.path("id").asString();
                if (id.isBlank() || id.length() > 200 || id.chars().anyMatch(Character::isISOControl)) throw invalid();
                String name = item.path("display_name").isString() ? item.path("display_name").asString().strip() : id;
                if (name.isBlank()) name = id;
                if (name.length() > 64) name = name.substring(0, 64);
                if (!found.containsKey(id) && found.size() == MAX_MODELS) return new DiscoveryResult(List.copyOf(found.values()), true);
                found.putIfAbsent(id, new DiscoveredModel(id, name));
            }
            JsonNode more = root.path("has_more");
            if (!more.isMissingNode() && !more.isBoolean()) throw invalid();
            if (!more.asBoolean(false)) return new DiscoveryResult(List.copyOf(found.values()), false);
            String next = root.path("last_id").isString() ? root.path("last_id").asString()
                    : data.isEmpty() ? "" : data.get(data.size() - 1).path("id").asString("");
            if (next.isBlank() || next.length() > 200 || next.equals(cursor) || data.isEmpty()) throw invalid();
            cursor = next;
        }
        return new DiscoveryResult(List.copyOf(found.values()), true);
    }

    private JsonNode readPage(String url, String key, boolean anthropic, long deadline) {
        for (int attempt = 1; ; attempt++) {
            CompletableFuture<HttpResponse<byte[]>> pending = null;
            var metadata = new PageMetadata();
            try {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new TimeoutException();
                var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofNanos(remaining)).GET()
                        .header("Accept", "application/json");
                if (anthropic) request.header("x-api-key", key).header("anthropic-version", "2023-06-01");
                else request.header("Authorization", "Bearer " + key);
                pending = http.sendAsync(request.build(), response -> {
                    metadata.status = response.statusCode();
                    metadata.contentType = safeContentType(response.headers().firstValue("content-type").orElse(""));
                    return new LimitedBody(metadata);
                });
                var response = pending.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    logFailure("UPSTREAM_HTTP", attempt, false, metadata, null);
                    throw upstreamFailure(response.statusCode());
                }
                JsonNode result;
                try {
                    result = json.readTree(response.body());
                } catch (RuntimeException ex) {
                    logFailure("INVALID_JSON", attempt, false, metadata, ex);
                    throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,
                            "模型列表返回的内容不是有效 JSON，请核对接口根地址或手动添加模型 ID");
                }
                if (result == null || !result.isObject()) throw invalid();
                return result;
            } catch (BusinessException ex) {
                throw ex;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                logFailure("INTERRUPTED", attempt, false, metadata, ex);
                throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "模型列表请求已中断，请重试");
            } catch (ExecutionException | TimeoutException | RuntimeException ex) {
                // 已收到拒绝状态时，即使错误正文随后断流，也不再向上游发送请求。
                if (metadata.status != 0 && (metadata.status < 200 || metadata.status >= 300)) {
                    logFailure("UPSTREAM_HTTP", attempt, false, metadata, ex);
                    throw upstreamFailure(metadata.status);
                }
                Failure failure = classify(ex);
                // 仅同一个只读 GET 的明确连接／断流故障重试一次，共用整个目录发现的时间预算。
                boolean retry = attempt == 1 && failure.retryable && deadline - System.nanoTime() > 0;
                logFailure(failure.name(), attempt, retry, metadata, ex);
                if (!retry) throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, failure.message);
            } finally {
                if (pending != null && !pending.isDone()) pending.cancel(true);
            }
        }
    }

    private static BusinessException invalid() {
        log.warn("模型目录响应格式无效 traceId={} category=INVALID_SCHEMA", TraceIdFilter.currentTraceId());
        return new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "模型列表格式无效，服务需返回包含模型 ID 的 data 数组");
    }

    private static BusinessException upstreamFailure(int status) {
        String hint = switch (status) {
            case 401, 403 -> "请检查 API Key 及模型列表读取权限";
            case 404, 405 -> "该 URL 不支持模型列表接口，请核对接口根地址或手动填写模型 ID";
            case 429 -> "服务请求过于频繁，请稍后重试";
            default -> "请检查服务地址及服务状态；模型列表请求不会跟随重定向";
        };
        return new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "获取模型列表失败（HTTP " + status + "），" + hint);
    }

    private enum Failure {
        TIMEOUT(false, "获取模型列表超时，请检查地址后重试"),
        TLS(false, "模型服务的 HTTPS 安全连接失败，请检查证书和网络环境"),
        TLS_HANDSHAKE_CLOSED(true, "模型服务在 HTTPS 握手时中断了连接，请稍后重试"),
        DNS(false, "无法解析模型服务域名，请检查服务地址和本机网络"),
        CANCELLED(false, "模型列表请求已取消，请重试"),
        RESPONSE_TOO_LARGE(false, "模型列表响应超过 2 MB，请手动添加需要的模型 ID"),
        CONNECTION(true, "无法连接模型服务，请检查网络或稍后重试"),
        DISCONNECTED(true, "读取模型列表时连接中断，请稍后重试"),
        TRANSPORT(false, "读取模型列表失败，请检查网络或稍后重试");
        final boolean retryable;
        final String message;
        Failure(boolean retryable, String message) { this.retryable = retryable; this.message = message; }
    }

    private static Failure classify(Throwable error) {
        if (hasCause(error, ResponseTooLargeException.class)) return Failure.RESPONSE_TOO_LARGE;
        TlsReason tls = tlsReason(error);
        if (tls != TlsReason.NONE && tls != TlsReason.REMOTE_HANDSHAKE_CLOSED) return Failure.TLS;
        if (hasCause(error, TimeoutException.class) || hasCause(error, HttpTimeoutException.class)
                || hasCause(error, InterruptedIOException.class)) return Failure.TIMEOUT;
        if (hasCause(error, CancellationException.class) || hasCause(error, ClosedByInterruptException.class)
                || hasCause(error, InterruptedException.class)) return Failure.CANCELLED;
        if (tls == TlsReason.REMOTE_HANDSHAKE_CLOSED) return Failure.TLS_HANDSHAKE_CLOSED;
        if (hasCause(error, UnknownHostException.class) || hasCause(error, UnresolvedAddressException.class)) return Failure.DNS;
        if (hasCause(error, BindException.class) || hasCause(error, NoRouteToHostException.class)
                || hasCause(error, PortUnreachableException.class)) return Failure.TRANSPORT;
        if (hasCause(error, ConnectException.class)) return Failure.CONNECTION;
        if (hasCause(error, SocketException.class) || hasCause(error, EOFException.class)
                || hasCause(error, ClosedChannelException.class)) return Failure.DISCONNECTED;
        return Failure.TRANSPORT;
    }

    private enum TlsReason { NONE, CERTIFICATE, PEER_VERIFICATION, PROTOCOL, REMOTE_HANDSHAKE_CLOSED, TLS_OTHER }

    private static TlsReason tlsReason(Throwable error) {
        boolean remoteClosed = false, otherTls = false, peer = false, protocol = false;
        int depth = 0;
        for (; error != null && depth < 16; depth++, error = error.getCause()) {
            if (error instanceof CertificateException || error instanceof CertPathBuilderException
                    || error instanceof CertPathValidatorException) return TlsReason.CERTIFICATE;
            if (error instanceof SSLPeerUnverifiedException) peer = true;
            if (error instanceof SSLProtocolException) protocol = true;
            if (error instanceof SSLException) {
                // JDK SSLTube 在握手完成前收到 EOF 时只会生成这两条固定消息；不匹配上游自由文本。
                if (error instanceof SSLHandshakeException && ("Remote host terminated the handshake".equals(error.getMessage())
                        || "Remote host closed the channel".equals(error.getMessage()))) remoteClosed = true;
                else otherTls = true;
            }
        }
        if (peer) return TlsReason.PEER_VERIFICATION;
        if (protocol) return TlsReason.PROTOCOL;
        // 深度超限或其他 SSL 错误的含义不确定，保留安全失败行为。
        if (otherTls || (error != null && remoteClosed)) return TlsReason.TLS_OTHER;
        return remoteClosed ? TlsReason.REMOTE_HANDSHAKE_CLOSED : TlsReason.NONE;
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause()) {
            if (type.isInstance(error)) return true;
        }
        return false;
    }

    private static String safeContentType(String value) {
        String mime = value.split(";", 2)[0].strip().toLowerCase(java.util.Locale.ROOT);
        return switch (mime) {
            case "application/json", "text/html", "text/plain", "application/octet-stream" -> mime;
            case "" -> "missing";
            default -> "other";
        };
    }

    private static void logFailure(String category, int attempt, boolean retry, PageMetadata metadata, Throwable error) {
        TlsReason tls = tlsReason(error);
        var causes = new java.util.ArrayList<String>();
        for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause()) {
            causes.add(error.getClass().getSimpleName());
        }
        // 不记录 URL、请求头、异常 message/堆栈及响应原文，防止上游回显凭据。
        log.warn("模型目录请求失败 traceId={} category={} attempt={} retry={} httpStatus={} contentType={} responseBytes={} tlsReason={} causes={}",
                TraceIdFilter.currentTraceId(), category, attempt, retry, metadata.status,
                metadata.contentType, metadata.bytes, tls, causes);
    }

    private static final class PageMetadata {
        volatile int status;
        volatile String contentType = "missing";
        volatile long bytes;
    }

    private static final class ResponseTooLargeException extends RuntimeException { }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final PageMetadata metadata;
        private Flow.Subscription subscription;
        LimitedBody(PageMetadata metadata) { this.metadata = metadata; }
        @Override public CompletionStage<byte[]> getBody() { return body; }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                metadata.bytes += buffer.remaining();
                if (buffer.remaining() > MAX_RESPONSE_BYTES - output.size()) {
                    subscription.cancel(); body.completeExceptionally(new ResponseTooLargeException()); return;
                }
                byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); output.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { body.completeExceptionally(error); }
        @Override public void onComplete() { body.complete(output.toByteArray()); }
    }
}
