package com.vimix.transcription.service;

import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.service.TranscriptService.Transcript;
import com.vimix.common.config.SecretResolver.ModelCredentials;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 单一标准 multipart /audio/transcriptions 协议。默认 JSON 格式，接受服务返回的可选真实分句时间。 */
@Component
public class OpenAiTranscriptionClient {
    public enum Status { COMPLETED, REJECTED, UNKNOWN }
    public record Result(Status status, Transcript transcript, String note) { }
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_TEXT_CHARS = 100_000;
    private static final Set<Integer> REJECTED = Set.of(400, 401, 403, 404, 405, 413, 415, 422, 429);
    public static final String UNKNOWN_NOTE = "转写结果暂无法确认，已保留待核，请勿重复提交";
    private final JsonMapper json;
    private final HttpClient http;
    private final Duration timeout;

    @Autowired
    public OpenAiTranscriptionClient(JsonMapper json) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER).build(), Duration.ofSeconds(180));
    }

    OpenAiTranscriptionClient(JsonMapper json, HttpClient http, Duration timeout) {
        this.json = json; this.http = http; this.timeout = timeout;
    }

    public Result transcribe(ModelCredentials credentials, String modelId, Path wav, String requestId) {
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            String boundary = "vimix-" + UUID.randomUUID();
            String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n" + modelId
                    + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson"
                    + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\""
                    + "\r\nContent-Type: audio/wav\r\n\r\n";
            var body = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofByteArray(head.getBytes(StandardCharsets.UTF_8)),
                    HttpRequest.BodyPublishers.ofFile(wav),
                    HttpRequest.BodyPublishers.ofByteArray(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8)));
            var request = HttpRequest.newBuilder(URI.create(credentials.baseUrl().replaceAll("/+$", "") + "/audio/transcriptions"))
                    .timeout(timeout).header("Authorization", "Bearer " + credentials.apiKey())
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .header("Accept", "application/json").header("Idempotency-Key", requestId).POST(body).build();
            pending = http.sendAsync(request, ignored -> new LimitedBodySubscriber(MAX_RESPONSE_BYTES));
            var response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (REJECTED.contains(response.statusCode())) {
                return new Result(Status.REJECTED, null, "转写服务拒绝请求（HTTP " + response.statusCode()
                        + "），本次未扣积分，请检查接口、模型或文件限制");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) return unknown();
            return new Result(Status.COMPLETED, parse(response.body()), null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return unknown();
        } catch (IOException | ExecutionException | TimeoutException | RuntimeException ex) {
            return pending == null ? new Result(Status.REJECTED, null, "音频文件或接口参数无效，未发起转写、未扣积分") : unknown();
        } finally {
            if (pending != null && !pending.isDone()) pending.cancel(true);
        }
    }

    Transcript parse(byte[] bytes) {
        JsonNode root = json.readTree(bytes);
        if (root == null || !root.isObject()) throw invalid();
        JsonNode text = root.path("text");
        JsonNode segments = root.path("segments");
        if (!text.isString() && !segments.isArray()) throw invalid();
        if (text.isString() && text.asString().length() > MAX_TEXT_CHARS) throw invalid();
        List<TranscriptSegment> result = new ArrayList<>();
        int chars = 0;
        if (segments.isArray()) {
            if (segments.size() > 2000) throw invalid();
            for (JsonNode item : segments) {
                if (!item.isObject() || !item.path("text").isString()) throw invalid();
                String words = item.path("text").asString().strip();
                chars += words.length();
                if (chars > MAX_TEXT_CHARS) throw invalid();
                Double start = seconds(item.path("start")), end = seconds(item.path("end"));
                if ((start == null) != (end == null) || start != null && end < start) throw invalid();
                if (!words.isEmpty()) result.add(new TranscriptSegment(start, end, words, "ASR"));
            }
        }
        if (result.isEmpty() && text.isString() && !text.asString().isBlank()) {
            result.add(new TranscriptSegment(null, null, text.asString().strip(), "ASR"));
        }
        String language = root.path("language").isString() ? root.path("language").asString() : null;
        if (language != null && language.length() > 80) throw invalid();
        String note = result.isEmpty() ? "转写完成，未检测到可识别的人声" : result.stream().anyMatch(s -> s.startSec() == null)
                ? "云端转写完成，服务未提供分句时间；内容可能有识别错误" : "云端转写完成，内容可能有识别错误";
        return new Transcript(true, language, List.copyOf(result), note);
    }

    private static Double seconds(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return null;
        if (!node.isNumber()) throw invalid();
        double value = node.asDouble();
        if (!Double.isFinite(value) || value < 0 || value > 901) throw invalid();
        return value;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("转写返回格式无效"); }
    private static Result unknown() { return new Result(Status.UNKNOWN, null, UNKNOWN_NOTE); }

    /** 在网络读取阶段限制响应总字节，防止先无限分配内存再检查长度。 */
    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final int limit;
        private Flow.Subscription subscription;
        LimitedBodySubscriber(int limit) { this.limit = limit; }
        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; subscription.request(1); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > limit - output.size()) {
                    subscription.cancel(); result.completeExceptionally(new IOException("转写响应超过长度限制")); return;
                }
                byte[] data = new byte[buffer.remaining()]; buffer.get(data); output.writeBytes(data);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(output.toByteArray()); }
    }
}
