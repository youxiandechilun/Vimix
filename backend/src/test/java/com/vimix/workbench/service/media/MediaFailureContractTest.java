package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.service.media.MediaAdapter.Input;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import com.vimix.workbench.service.media.MediaAdapter.RejectedException;
import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** 三种协议使用真实本地 HTTP，验证失败分类与 GET 恢复；不请求真实或收费供应商。 */
class MediaFailureContractTest {
    @TempDir Path dir;
    private HttpServer server;
    private String base;
    private byte[] png;
    private volatile int submitStatus = 200;
    private volatile String submitReply;
    private volatile int queryStatus = 200;
    private volatile String queryReply;
    private volatile int downloadStatus = 200;
    private volatile int temporaryDownloadFailures;
    private volatile boolean invalidVideo;
    private final AtomicInteger posts = new AtomicInteger();
    private final AtomicInteger queries = new AtomicInteger();
    private final AtomicInteger downloads = new AtomicInteger();

    @BeforeEach void start() throws Exception {
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", image);
        png = image.toByteArray();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        Files.createDirectories(dir.resolve("secrets"));
        Files.writeString(dir.resolve("secrets/backend.env"), "FAILURE_TEST_KEY=fixture-key\n");
    }

    @AfterEach void stop() { server.stop(0); }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video", "openai-image", "ark-image"})
    void http200AuditRejectionsAndExplicitFailedStatesFinishWithoutWaiting(String protocol) {
        for (String body : List.of("{\"error\":{\"code\":\"content_policy_violation\",\"message\":\"blocked\"}}",
                "{\"error\":{\"type\":\"InputImageSensitiveContentDetected\"}}", "{\"status\":\"content_filtered\"}",
                "{\"id\":\"task_known\",\"status\":\"failed\"}", "{\"status\":\"rejected\"}")) {
            submitReply = body;
            int before = posts.get();
            RejectedException rejected = assertThrows(RejectedException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
            assertEquals(body.contains("failed") || body.contains("\"rejected\"") ? "PROVIDER_REJECTED" : "CONTENT_REJECTED", rejected.errorCode());
            assertFalse(rejected.retryable(), "审核与已知生成失败不能自动重投");
            assertEquals(before + 1, posts.get());
        }
        assertEquals(0, queries.get());
        assertEquals(0, downloads.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void clientRejectionsHaveStableCodesAnd408RemainsUnknown(String protocol) {
        for (int status : List.of(400, 401, 403, 422)) {
            submitStatus = status;
            submitReply = "{\"error\":{\"code\":\"invalid_request\"}}";
            RejectedException rejected = assertThrows(RejectedException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
            assertEquals("PROVIDER_REJECTED", rejected.errorCode());
            assertFalse(rejected.retryable());
        }
        submitStatus=429;
        assertThrows(UnknownResultException.class,()->adapter(protocol).submit(input(protocol,1000)));
        submitStatus = 408;
        assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        submitStatus = 503;
        for (String status : List.of("error", "failure")) {
            submitReply = "{\"status\":\"" + status + "\",\"error\":{\"message\":\"upstream unavailable\"}}";
            assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        }
        assertEquals(8, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-image", "ark-image"})
    void perImageAuditAndKnownHttp200RequestRejectionAreDefinitive(String protocol) {
        submitReply = "{\"data\":[{\"error\":{\"code\":\"content_policy_violation\"}}]}";
        RejectedException audit = assertThrows(RejectedException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        assertEquals("CONTENT_REJECTED", audit.errorCode());
        submitReply = "{\"error\":{\"type\":\"invalid_request_error\"}}";
        RejectedException rejected = assertThrows(RejectedException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        assertEquals("PROVIDER_REJECTED", rejected.errorCode());
        assertEquals(2, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void unprovenPreAdmissionRateLimitStaysUnknownWithoutRetry(String protocol) {
        submitStatus = 429;
        submitReply = "{\"error\":{\"code\":\"rate_limit_exceeded\"}}";
        UnknownResultException limited = assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        assertEquals(429,limited.submissionEvidence().statusCode());
        assertEquals(1, posts.get(), "协议名不证明未受理，保留待核实，不自动重POST");
        submitReply = "{\"task_id\":\"task_known\",\"error\":{\"code\":\"rate_limit_exceeded\"}}";
        UnknownResultException unknown = assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        assertEquals("task_known", unknown.providerTaskId());
        assertEquals(2, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video", "openai-image", "ark-image"})
    void knownBusinessCodesAndPreciseMessagesStopAllWireProtocolsWithoutRetry(String protocol) {
        record RejectionCase(int status, String body, String code) { }
        MediaAdapter adapter = adapter(protocol);
        for (var example : List.of(
                new RejectionCase(503, "{\"error\":{\"code\":\"overloaded_error\"}}", "PROVIDER_UNAVAILABLE"),
                new RejectionCase(200, "{\"status\":\"error\",\"error\":{\"type\":\"no_available_account\"}}", "PROVIDER_UNAVAILABLE"),
                new RejectionCase(500, "{\"code\":\"no_available_group\",\"message\":\"no group\"}", "PROVIDER_UNAVAILABLE"),
                new RejectionCase(503, "{\"error\":{\"message\":\"No eligible Grok media accounts\"}}", "PROVIDER_UNAVAILABLE"),
                new RejectionCase(502, "{\"error\":\"Insufficient balance.\"}", "PROVIDER_REJECTED"),
                new RejectionCase(200, "{\"error\":{\"message\":\"账户余额不足\"}}", "PROVIDER_REJECTED"),
                new RejectionCase(200, "{\"message\":\"模型过载\"}", "PROVIDER_UNAVAILABLE"),
                new RejectionCase(200, "{\"error\":{\"message\":\"内容审核失败\"}}", "CONTENT_REJECTED"),
                new RejectionCase(503, "{\"error\":{\"message\":\"当前分组 [default] 下对于模型 [grok-imagine-video-6s] 无可用渠道\"}}", "PROVIDER_UNAVAILABLE"),
                new RejectionCase(400, "{\"error\":{\"message\":\"No available channel for model 'grok-1.5'\"}}", "PROVIDER_UNAVAILABLE"))) {
            submitStatus = example.status();
            submitReply = example.body();
            int before = posts.get();
            RejectedException rejected = assertThrows(RejectedException.class, () -> adapter.submit(input(protocol, 1000)), example.body());
            assertEquals(example.code(), rejected.errorCode(), example.body());
            assertFalse(rejected.retryable(), "用户要求明确拒绝直接停止");
            assertEquals(before + 1, posts.get(), "不自动重 POST");
        }
        assertEquals(0, queries.get());
        assertEquals(0, downloads.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video", "openai-image", "ark-image"})
    void businessRejectionCannotOverrideAcceptedTaskOrGeneratedResult(String protocol) {
        submitStatus = 503;
        MediaAdapter adapter = adapter(protocol);
        for (String evidence : List.of("\"task_id\":\"task_known\"", "\"status\":\"in_progress\"",
                "\"data\":[{\"url\":\"https://example.invalid/result.png\"}]", "\"data\":{\"data\":{\"id\":\"task_known\"}}")) {
            submitReply = "{\"error\":{\"code\":\"insufficient_balance\"}," + evidence + "}";
            UnknownResultException unknown = assertThrows(UnknownResultException.class, () -> adapter.submit(input(protocol, 1000)));
            if (evidence.contains("task_known")) assertEquals("task_known", unknown.providerTaskId());
        }
        assertEquals(4, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void unrecognizedGatewayErrorsAndSubstringMatchesRemainUnknown(String protocol) {
        submitStatus = 503;
        MediaAdapter adapter = adapter(protocol);
        for (String message : List.of("temporarily unavailable", "No eligible Grok media accounts; retry", "The old model was overloaded yesterday",
                "账户余额不足的说明文档", "当前分组 [default] 下对于模型 [grok] 无可用渠道，但是任务已经受理")) {
            submitReply = "{\"error\":{\"code\":\"server_error\",\"message\":\"" + message + "\"}}";
            assertThrows(UnknownResultException.class, () -> adapter.submit(input(protocol, 1000)), message);
        }
        assertEquals(5, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video", "openai-image", "ark-image"})
    void acceptedOrResultEvidenceOverridesAuditErrorDuringCreation(String protocol) {
        for (String evidence : List.of("\"task_id\":\"task_known\"", "\"status\":\"queued\"", "\"status\":\"completed\"",
                "\"data\":[{\"url\":\"https://example.invalid/result.png\"}]")) {
            submitReply = "{\"error\":{\"code\":\"content_policy_violation\"}," + evidence + "}";
            assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        }
        assertEquals(4, posts.get());
        assertEquals(0, downloads.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video", "openai-image", "ark-image"})
    void malformedOrAmbiguousSuccessfulResponseCannotPretendDefinitiveFailure(String protocol) {
        for (String body : List.of("{}", "null", "[]", "not-json", "{\"status\":{\"not\":\"text\"}}",
                "{\"error\":{\"message\":\"temporary issue\"}}")) {
            submitReply = body;
            assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
        }
        assertEquals(6, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void pollingExplicitFailuresAndAuditStatusesReturnStableTerminalCodes(String protocol) {
        for (String status : List.of("failed", "cancelled", "expired", "rejected", "blocked", "content_filtered", "moderation_failed")) {
            queryReply = "{\"id\":\"task_known\",\"status\":\"" + status + "\"}";
            var result = adapter(protocol).poll(input(protocol, 0), "task_known");
            assertEquals("FAILED", result.status(), status);
            assertEquals(List.of("blocked", "content_filtered", "moderation_failed").contains(status) ? "CONTENT_REJECTED" : "PROVIDER_REJECTED", result.errorCode());
        }
        queryReply = "{\"id\":\"task_known\",\"error\":{\"code\":\"moderation_blocked\"}}";
        var blocked = adapter(protocol).poll(input(protocol, 0), "task_known");
        assertEquals("FAILED", blocked.status());
        assertEquals("CONTENT_REJECTED", blocked.errorCode());
        assertEquals(0, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void transientQueriesKeepOriginalTaskWhileMissingTaskRemainsUnknown(String protocol) {
        for (int status : List.of(408, 429, 502, 503)) {
            queryStatus = status;
            assertEquals("RUNNING", adapter(protocol).poll(input(protocol, 0), "task_known").status());
        }
        queryStatus = 404;
        assertEquals("UNKNOWN", adapter(protocol).poll(input(protocol, 0), "task_known").status());
        queryStatus = 200;
        queryReply = "{\"error\":{\"code\":\"service_unavailable\"}}";
        assertEquals("RUNNING", adapter(protocol).poll(input(protocol, 0), "task_known").status());
        assertEquals(0, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void completedVideoRetriesOnlyDownloadsAndNeverCreatesAgain(String protocol) {
        MediaAdapter adapter = adapter(protocol);
        var submission = adapter.submit(input(protocol, 1000));
        temporaryDownloadFailures = "yuanai-video".equals(protocol) ? 2 : 1;
        assertEquals("RUNNING", adapter.poll(input(protocol, 0), submission.providerTaskId()).status());
        var done = adapter.poll(input(protocol, 0), submission.providerTaskId());
        assertEquals("SUCCEEDED", done.status(), done.error());
        assertNotNull(done.resultFile());
        assertEquals(1, posts.get());
        assertEquals(2, queries.get());
        assertEquals("yuanai-video".equals(protocol) ? 3 : 2, downloads.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-video", "ark-video", "yuanai-video"})
    void completedVideoPermanentDownloadFailureAndJsonBodyRemainUnknown(String protocol) {
        downloadStatus = 403;
        assertEquals("UNKNOWN", adapter(protocol).poll(input(protocol, 0), "task_known").status());
        downloadStatus = 200;
        invalidVideo = true;
        assertEquals("UNKNOWN", adapter(protocol).poll(input(protocol, 0), "task_known").status());
        assertEquals(0, posts.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-image", "ark-image"})
    void imageResultGetRetriesWithoutRegenerating(String protocol) throws Exception {
        temporaryDownloadFailures = 2;
        var result = adapter(protocol).submit(input(protocol, 1000));
        assertTrue(Files.size(result.resultFile()) > 0);
        assertEquals(1, posts.get());
        assertEquals(3, downloads.get());
    }

    @ParameterizedTest @ValueSource(strings = {"openai-image", "ark-image"})
    void invalidBase64OrNonImageResultsStayUnknownAndKeepKnownId(String protocol) {
        for (String b64 : List.of("not-base64!", "e30=")) {
            submitReply = "{\"id\":\"task_known\",\"data\":[{\"b64_json\":\"" + b64 + "\"}]}";
            var unknown = assertThrows(UnknownResultException.class, () -> adapter(protocol).submit(input(protocol, 1000)));
            assertEquals("task_known", unknown.providerTaskId());
        }
        assertEquals(2, posts.get());
    }

    private void serve(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestMethod().equals("POST")) {
            posts.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            String body = submitReply;
            if (body == null) body = path.contains("/images/") ? "{\"data\":[{\"url\":\"" + base + "/files/a.png\"}]}"
                    : "{\"id\":\"task_known\",\"task_id\":\"task_known\",\"status\":\"queued\"}";
            send(exchange, submitStatus, body.getBytes(StandardCharsets.UTF_8));
        } else if (path.startsWith("/files/") || path.endsWith("/content")) {
            int request = downloads.incrementAndGet();
            int status = request <= temporaryDownloadFailures ? 503 : downloadStatus;
            byte[] body = status != 200 || invalidVideo ? "{\"error\":\"temporary\"}".getBytes(StandardCharsets.UTF_8)
                    : path.endsWith(".png") ? png : new byte[] {0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 0, 0};
            send(exchange, status, body);
        } else {
            queries.incrementAndGet();
            String body = queryReply == null ? "{\"id\":\"task_known\",\"status\":\"succeeded\",\"video_url\":\"" + base
                    + "/files/v.mp4\",\"content\":{\"video_url\":\"" + base + "/files/v.mp4\"}}" : queryReply;
            send(exchange, queryStatus, body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private MediaAdapter adapter(String protocol) {
        var props = properties();
        var json = JsonMapper.builder().build();
        var secrets = new SecretResolver(props);
        if (protocol.startsWith("ark-")) return new ArkMediaAdapter(json, secrets, props);
        if (protocol.equals("yuanai-video")) return new YuanAiVideoAdapter(json, secrets, props);
        return new OpenAiMediaAdapter(json, secrets, props);
    }

    private Input input(String protocol, int duration) {
        boolean image = protocol.endsWith("image");
        var model = new ModelRow(1, "failure-test", "测试模型", image ? "IMAGE" : "VIDEO", protocol, "fixture", base + "/v1",
                "FAILURE_TEST_KEY", "fixture-model", false, null, null, null, "text,image", 6, false, null, true, false, false, null, null);
        return new Input(model, image ? Kind.IMAGE : Kind.VIDEO, "fixture", duration, null, null, "16:9", dir);
    }

    private VimixProperties properties() {
        return new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
    }
}
