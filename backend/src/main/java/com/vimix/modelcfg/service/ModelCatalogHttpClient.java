package com.vimix.modelcfg.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
        boolean anthropic = "anthropic-messages".equals(protocol);
        String catalogBase = baseUrl.replaceAll("/+$", "");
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
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new TimeoutException();
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofNanos(remaining)).GET()
                    .header("Accept", "application/json");
            if (anthropic) request.header("x-api-key", key).header("anthropic-version", "2023-06-01");
            else request.header("Authorization", "Bearer " + key);
            pending = http.sendAsync(request.build(), ignored -> new LimitedBody());
            var response = pending.get(remaining, TimeUnit.NANOSECONDS);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String hint = switch (response.statusCode()) {
                    case 401, 403 -> "请检查 API Key 及模型列表读取权限";
                    case 404, 405 -> "该 URL 不支持模型列表接口，请核对接口根地址或手动填写模型 ID";
                    case 429 -> "服务请求过于频繁，请稍后重试";
                    default -> "请检查服务地址及服务状态；模型列表请求不会跟随重定向";
                };
                throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "获取模型列表失败（HTTP " + response.statusCode() + "），" + hint);
            }
            JsonNode result = json.readTree(response.body());
            if (result == null || !result.isObject()) throw invalid();
            return result;
        } catch (BusinessException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "模型列表请求已中断，请重试");
        } catch (TimeoutException ex) {
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "获取模型列表超时，请检查地址后重试");
        } catch (ExecutionException | RuntimeException ex) {
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "无法读取模型列表，请检查服务地址、网络及返回格式");
        } finally {
            if (pending != null && !pending.isDone()) pending.cancel(true);
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "模型列表格式无效，服务需返回包含模型 ID 的 data 数组");
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        @Override public CompletionStage<byte[]> getBody() { return body; }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - output.size()) {
                    subscription.cancel(); body.completeExceptionally(new IllegalStateException("模型目录响应过大")); return;
                }
                byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); output.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { body.completeExceptionally(error); }
        @Override public void onComplete() { body.complete(output.toByteArray()); }
    }
}
