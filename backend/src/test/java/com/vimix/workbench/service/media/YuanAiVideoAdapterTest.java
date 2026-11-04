package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.service.media.MediaAdapter.Input;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真实本地 HTTP 契约；720p 为文档允许值，附件实测仅覆盖 480p；不调用收费上游。 */
class YuanAiVideoAdapterTest {

    @TempDir Path dir;
    private HttpServer api;
    private HttpServer media;
    private String base;
    private String mediaUrl;
    private byte[] png;
    private byte[] mp4;
    private byte[] submitted;
    private String submitType;
    private String submitAuth;
    private int submitStatus = 200;
    private String submitReply = "{\"id\":\"task_original\",\"task_id\":\"task_original\",\"status\":\"queued\"}";
    private String queryStatus = "completed";
    private int queryHttpStatus = 200;
    private boolean nested;
    private int contentStatus = 200;
    private int mediaStatus = 200;
    private boolean browserHeadersRequired;
    private String contentRedirect;
    private boolean invalidContent;
    private boolean disconnectContent;
    private final AtomicInteger submits = new AtomicInteger();
    private final AtomicInteger mediaReads = new AtomicInteger();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<String> contentAuth = new CopyOnWriteArrayList<>();
    private final List<String> mediaAuth = new CopyOnWriteArrayList<>();

    @BeforeEach void start() throws Exception {
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", image);
        png = image.toByteArray();
        Path video = dir.resolve("fixture.mp4");
        Process encoding = new ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                "color=c=blue:s=32x32:d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", video.toString())
                .redirectErrorStream(true).start();
        encoding.getInputStream().readAllBytes();
        assertEquals(0, encoding.waitFor(), "本地 MP4 fixture 创建失败");
        mp4 = Files.readAllBytes(video);
        media = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        media.createContext("/result.mp4", ex -> {
            mediaReads.incrementAndGet();
            mediaAuth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            if (mediaStatus != 200 || browserHeadersRequired && (ex.getRequestHeaders().getFirst("User-Agent") == null
                    || !ex.getRequestHeaders().getFirst("User-Agent").startsWith("Mozilla/5.0")
                    || !String.valueOf(ex.getRequestHeaders().getFirst("Accept")).contains("video/*"))) {
                ex.sendResponseHeaders(mediaStatus == 200 ? 403 : mediaStatus, 0);
                ex.close(); return;
            }
            binary(ex);
        });
        media.start();
        mediaUrl = "http://127.0.0.1:" + media.getAddress().getPort() + "/result.mp4";
        api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/v1/videos", this::serveApi);
        api.createContext("/same-origin.mp4", ex -> {
            contentAuth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            binary(ex);
        });
        api.start();
        base = "http://127.0.0.1:" + api.getAddress().getPort();
        Files.createDirectories(dir.resolve("secrets"));
        Files.writeString(dir.resolve("secrets/backend.env"), "YUAN_TEST_KEY=fixture-api-key\n");
    }

    @AfterEach void stop() {
        if (api != null) api.stop(0);
        if (media != null) media.stop(0);
    }

    @Test void onlyExplicitYuanAiProtocolSupportsBothModelAliases() {
        assertTrue(adapter().supports(model("grok-imagine-video-6s", "yuanai-video", "/v1", 6)));
        assertTrue(adapter().supports(model("grok-imagine-video-1.5-6s", "yuanai-video", "/v1", 6)));
        assertFalse(adapter().supports(model("grok-imagine-video-6s", "openai-video", "/v1", 6)));
    }

    @Test void textSubmissionUsesExplicitStringSecondsFixed720pAndAspect() {
        var result = adapter().submit(input(3000, null));
        assertEquals("task_original", result.providerTaskId());
        assertNull(result.resultFile());
        JsonNode body = JsonMapper.builder().build().readTree(submitted);
        assertEquals("grok-imagine-video-1.5-6s", body.path("model").asString());
        assertTrue(body.path("seconds").isString());
        assertEquals("3", body.path("seconds").asString());
        assertEquals("720p", body.path("resolution").asString());
        assertEquals("16:9", body.path("aspect_ratio").asString());
        assertTrue(body.path("size").isMissingNode());
        assertTrue(body.path("input_reference").isMissingNode());
        assertEquals("Bearer fixture-api-key", submitAuth);
    }

    @Test void imageSubmissionIsRealMultipartFileWithFixed720pAndNoImageUrlObject() throws Exception {
        Path first = dir.resolve("approved.png");
        Files.write(first, png);
        adapter().submit(withModel(input(6000, first),model("grok-imagine-video-6s","yuanai-video","/v1",6)));
        String multipart = new String(submitted, StandardCharsets.ISO_8859_1);
        assertTrue(submitType.startsWith("multipart/form-data; boundary="), submitType);
        assertTrue(multipart.contains("name=\"input_reference\"; filename=\"approved.png\"\r\nContent-Type: image/png"));
        assertTrue(multipart.contains("name=\"seconds\"\r\n\r\n6\r\n"));
        assertTrue(multipart.contains("name=\"resolution\"\r\n\r\n720p\r\n"));
        assertTrue(multipart.contains(new String(png, StandardCharsets.ISO_8859_1)));
        assertFalse(multipart.contains("image_url"));
        assertFalse(multipart.contains("data:image"));
    }
    @Test void version15UsesTheDocumentedDataUriWithoutAnotherSubmission() throws Exception {
        Path first=dir.resolve("approved.png");Files.write(first,png);
        var result=adapter().submit(input(5000,first));
        var body=JsonMapper.builder().build().readTree(submitted);
        assertTrue(submitType.startsWith("application/json"));
        assertEquals("grok-imagine-video-1.5-6s",body.path("model").asString());assertEquals("720p",body.path("resolution").asString());
        assertEquals("5",body.path("seconds").asString());assertEquals("16:9",body.path("aspect_ratio").asString());
        String image=body.path("input_reference").asString();assertTrue(image.startsWith("data:image/png;base64,"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(png,java.util.Base64.getDecoder().decode(image.substring(image.indexOf(',')+1)));
        assertEquals("task_original",result.providerTaskId());assertEquals(1,submits.get());
    }

    @Test void largeFirstFramePreservesThePngBytesInBothYuanAiEncodings() throws Exception {
        Path first = dir.resolve("large-first.png");
        BufferedImage frame = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var random = new java.util.Random(42);
        for (int y = 0; y < frame.getHeight(); y++) {
            for (int x = 0; x < frame.getWidth(); x++) frame.setRGB(x, y, random.nextInt(1 << 24));
        }
        ImageIO.write(frame, "png", first.toFile());
        byte[] original = Files.readAllBytes(first);
        assertTrue(original.length > 1024 * 1024, "需超过旧 multipart 有损转码阈值");

        adapter().submit(input(6000, first));
        var body = JsonMapper.builder().build().readTree(submitted);
        assertDataUri(original, body.path("input_reference").asString());

        var standard = model("grok-imagine-video-6s", "yuanai-video", "/v1", 6);
        adapter().submit(withModel(input(6000, first), standard));
        String multipart = new String(submitted, StandardCharsets.ISO_8859_1);
        assertTrue(multipart.contains("name=\"input_reference\"; filename=\"large-first.png\"\r\nContent-Type: image/png"));
        assertTrue(multipart.contains(new String(original, StandardCharsets.ISO_8859_1)));
    }

    @Test void oversizedFirstFrameIsRejectedBeforeSending() throws Exception {
        Path first = dir.resolve("oversized-first.png");
        Files.write(first, new byte[8 * 1024 * 1024 + 1]);
        var error = assertThrows(MediaAdapter.RejectedException.class, () -> adapter().submit(input(6000, first)));
        assertEquals("INPUT_TOO_LARGE", error.errorCode());
        assertEquals(0, submits.get());
    }

    @Test void referenceDataUrisPreserveOrderAndBytesSeparatelyFromOptionalFirstFrame() throws Exception {
        Path first=dir.resolve("first.png"),reference=dir.resolve("reference.png"),second=dir.resolve("second.png");
        Files.write(first,png);
        BufferedImage colored=new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB);colored.setRGB(0,0,0x00ff00);
        var encoded=new ByteArrayOutputStream();ImageIO.write(colored,"png",encoded);
        byte[] referenceBytes=encoded.toByteArray();Files.write(reference,referenceBytes);
        colored.setRGB(0,0,0xff0000);encoded.reset();ImageIO.write(colored,"png",encoded);
        byte[] secondBytes=encoded.toByteArray();Files.write(second,secondBytes);
        var baseInput=input(5000,first);
        var request=new Input(baseInput.model(),Kind.VIDEO,"首帧人物转身，参考服装材质",5000,first,null,
                List.of(reference,second),"16:9",dir);
        adapter().submit(request);
        var body=JsonMapper.builder().build().readTree(submitted);
        assertDataUri(png,body.path("input_reference").asString());
        assertEquals(2,body.path("reference_images").size());
        assertDataUri(referenceBytes,body.path("reference_images").path(0).path("url").asString());
        assertDataUri(secondBytes,body.path("reference_images").path(1).path("url").asString());
        adapter().submit(new Input(baseInput.model(),Kind.VIDEO,"只参考服装，不固定首帧",5000,null,null,List.of(reference),"9:16",dir));
        body=JsonMapper.builder().build().readTree(submitted);
        assertTrue(body.path("input_reference").isMissingNode());assertEquals(1,body.path("reference_images").size());
        assertDataUri(referenceBytes,body.path("reference_images").path(0).path("url").asString());
        assertEquals(2,submits.get());
    }

    @Test void sevenReferencesAreInAdditionToFirstFrameAndEightAreRejectedBeforeHttp() throws Exception {
        Path first=dir.resolve("first.png");Files.write(first,png);
        var eight=java.util.stream.IntStream.range(0,8).mapToObj(n->dir.resolve("ref-"+n+".png")).toList();
        for(Path reference:eight)Files.write(reference,png);
        var model=input(5000,first).model();
        adapter().submit(new Input(model,Kind.VIDEO,"独立首帧和七张参考图",5000,first,null,eight.subList(0,7),"16:9",dir));
        var body=JsonMapper.builder().build().readTree(submitted);
        assertDataUri(png,body.path("input_reference").asString());assertEquals(7,body.path("reference_images").size());
        for(int n=0;n<7;n++)assertDataUri(png,body.path("reference_images").path(n).path("url").asString());
        assertThrows(MediaAdapter.RejectedException.class,()->adapter().submit(new Input(model,Kind.VIDEO,"八张参考图",5000,null,null,
                eight,"16:9",dir)));
        assertEquals(1,submits.get(),"超限参考图在HTTP请求前拒绝");
    }

    private static void assertDataUri(byte[] expected,String value) {
        assertTrue(value.startsWith("data:image/png;base64,"),"应随请求发送图片内容");
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected,java.util.Base64.getDecoder().decode(value.substring(value.indexOf(',')+1)));
    }

    @Test void originAndVersionedBaseBothUseOneV1Segment() {
        adapter().submit(withModel(input(3000, null), model("grok-imagine-video-6s", "yuanai-video", "", 6)));
        adapter().submit(withModel(input(3000, null), model("grok-imagine-video-6s", "yuanai-video", "/v1/", 6)));
        assertEquals(List.of("POST /v1/videos", "POST /v1/videos"), paths);
    }

    @Test void completedFlatReplyKeepsOriginalIdForBinaryContent() throws Exception {
        var submission = adapter().submit(input(3000, null));
        var result = adapter().poll(input(3000, null), submission.providerTaskId());
        assertEquals("SUCCEEDED", result.status(), result.error());
        assertNotNull(result.resultFile());
        assertTrue(Files.size(result.resultFile()) > 32);
        assertTrue(paths.contains("GET /v1/videos/task_original/content"));
        assertFalse(paths.stream().anyMatch(path -> path.contains("video_changed")));
        assertEquals(List.of("Bearer fixture-api-key"), contentAuth);
        assertEquals(0, mediaReads.get(), "已验证 content 端点优先于第三方媒体 URL");
    }

    @Test void completedDataDataReplyAlsoDownloadsBinary() {
        nested = true;
        assertEquals("SUCCEEDED", adapter().poll(input(3000, null), "task_original").status());
        assertTrue(paths.contains("GET /v1/videos/task_original/content"));
    }

    @Test void progress99IsStillRunningAndDoesNotDownload() {
        queryStatus = "in_progress";
        assertEquals("RUNNING", adapter().poll(input(3000, null), "task_original").status());
        assertTrue(contentAuth.isEmpty());
    }

    @Test void explicitFailureIncludesProviderError() {
        queryStatus = "failed";
        var failure = adapter().poll(input(3000, null), "task_original");
        assertEquals("FAILED", failure.status());
        assertTrue(failure.error().contains("bad_image"));
        assertTrue(contentAuth.isEmpty());
    }

    @Test void transientQueriesRetryOnlyExistingTask() {
        for (int code : List.of(429, 502)) {
            queryHttpStatus = code;
            assertEquals("RUNNING", adapter().poll(input(3000, null), "task_original").status());
        }
        queryHttpStatus = 200;
        queryStatus = "in_progress";
        assertEquals("RUNNING", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(0, submits.get());
    }

    @Test void missingTaskIsUnknownNotResubmitted() {
        queryHttpStatus = 404;
        assertEquals("UNKNOWN", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(0, submits.get());
    }

    @Test void failedDownloadRetriesContentWithOriginalIdWithoutPostingAgain() {
        contentStatus = 503;
        mediaStatus = 503;
        var waiting = adapter().poll(input(3000, null), "task_original");
        assertEquals("RUNNING", waiting.status());
        assertEquals("RESULT_DOWNLOAD_FAILED", waiting.errorCode());
        assertTrue(waiting.error().contains("上游已完成视频"));
        assertTrue(waiting.error().contains("503"));
        contentStatus = 200;
        assertEquals("SUCCEEDED", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(0, submits.get());
        assertEquals(2, contentAuth.size());
    }

    @Test void gateway502FallsBackToCompletedMediaWithBrowserHeadersAndNoApiKey() {
        contentStatus = 502;
        browserHeadersRequired = true;
        var result = adapter().poll(input(3000, null), "task_original");
        assertEquals("SUCCEEDED", result.status(), result.error());
        assertNotNull(result.resultFile());
        assertEquals(1, mediaReads.get());
        assertEquals(List.of("null"), mediaAuth, "独立结果地址不携带API Key");
        assertTrue(paths.contains("GET /v1/videos/task_original/content"));
        assertFalse(paths.stream().anyMatch(path -> path.contains("video_changed")));
        assertEquals(0, submits.get());
    }

    @Test void contentNetworkFailureUsesOriginalResultUrlWithoutCredentialsOrResubmission() {
        disconnectContent = true;
        var result = adapter().poll(input(3000, null), "task_original");
        assertEquals("SUCCEEDED", result.status(), result.error());
        assertNotNull(result.resultFile());
        assertEquals(1, mediaReads.get());
        assertEquals(List.of("null"), mediaAuth, "API入口网络失败后的独立结果下载不携带密钥");
        assertTrue(paths.stream().allMatch(path -> path.startsWith("GET ")));
        assertEquals(0, submits.get());
    }

    @Test void networkFailureWithoutAnyReadableResultRemainsADownloadState() {
        disconnectContent = true; mediaStatus = 503;
        var result = adapter().poll(input(3000, null), "task_original");
        assertEquals("RUNNING", result.status());
        assertEquals("RESULT_DOWNLOAD_FAILED", result.errorCode());
        assertTrue(result.error().contains("上游已完成视频"));
        assertEquals(0, submits.get());
    }

    @Test void completedButForbiddenMediaIsADownloadProblemWithoutResubmission() {
        contentStatus = 502;
        mediaStatus = 403;
        var result = adapter().poll(input(3000, null), "task_original");
        assertEquals("UNKNOWN", result.status());
        assertEquals("RESULT_DOWNLOAD_FAILED", result.errorCode());
        assertTrue(result.error().contains("上游已完成视频"));
        assertTrue(result.error().contains("403"));
        assertEquals(List.of("null"), mediaAuth);
        assertEquals(0, submits.get());
    }

    @Test void contentAuthorizationFailurePreservesUnknownResultInsteadOfPretendingFailure() {
        contentStatus = 401;
        assertEquals("UNKNOWN", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(0, submits.get());
        assertEquals(0, mediaReads.get());
    }

    @Test void jsonErrorWithHttp200IsNeverDeliveredAsVideo() {
        invalidContent = true;
        assertEquals("UNKNOWN", adapter().poll(input(3000, null), "task_original").status());
        assertFalse(Files.exists(dir.resolve("yuanai-task_original.mp4")));
        assertEquals(0, submits.get());
    }

    @Test void unavailableContentMayUseDocumentedMediaUrlWithoutKey() {
        contentStatus = 404;
        assertEquals("SUCCEEDED", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(List.of("null"), mediaAuth);
    }

    @Test void contentRedirectToMediaOriginStripsKey() {
        contentRedirect = mediaUrl;
        assertEquals("SUCCEEDED", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(List.of("Bearer fixture-api-key"), contentAuth);
        assertEquals(List.of("null"), mediaAuth);
    }

    @Test void contentRedirectWithinApiOriginKeepsKey() {
        contentRedirect = "/same-origin.mp4";
        assertEquals("SUCCEEDED", adapter().poll(input(3000, null), "task_original").status());
        assertEquals(List.of("Bearer fixture-api-key", "Bearer fixture-api-key"), contentAuth);
    }

    @Test void submit502IsUnknownAndNeverAutomaticallyRetried() {
        submitStatus = 502;
        assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
        assertEquals(1, submits.get());
    }

    @Test void explicitAccountRejectionFailsOnceForJsonAndMultipart() throws Exception {
        submitStatus = 503;
        Path first = dir.resolve("approved.png");
        Files.write(first, png);
        for (String error : List.of("{\"message\":\"No eligible Grok media accounts\"}", "\"No eligible Grok media accounts\"")) {
            submitReply = "{\"error\":" + error + "}";
            for (Input in : List.of(input(3000, null), input(3000, first))) {
                int before = submits.get();
                var failure = assertThrows(MediaAdapter.RejectedException.class, () -> adapter().submit(in));
                assertTrue(failure.getMessage().contains("生成已停止"));
                assertEquals("PROVIDER_UNAVAILABLE", failure.errorCode());
                assertFalse(failure.retryable());
                assertEquals(before + 1, submits.get());
            }
        }
    }

    @Test void vague503AndUnrecognizedErrorsStayUnknownWithoutReposting() {
        submitStatus = 503;
        for (String body : List.of("{}", "", "null", "not-json",
                "{\"error\":\"temporarily unavailable\"}", "{\"error\":\"No eligible Grok media accounts; retry\"}",
                "{\"error\":\" No eligible Grok media accounts\"}")) {
            submitReply = body;
            int before = submits.get();
            assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
            assertEquals(before + 1, submits.get());
        }
        submitStatus = 502;
        submitReply = "{\"error\":\"gateway failed\"}";
        assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
        assertEquals(8, submits.get());
    }

    @Test void acceptanceEvidenceOverridesAccountRejectionAndRetainsKnownTaskIds() {
        submitStatus = 503;
        for (String evidence : List.of("\"status\":\"queued\"", "\"data\":{\"status\":\"completed\"}",
                "\"video_url\":\"https://example.invalid/result.mp4\"", "\"id\":\"invalid/id\"", "\"progress\":0")) {
            submitReply = "{\"error\":\"No eligible Grok media accounts\"," + evidence + "}";
            assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
        }
        for (String evidence : List.of("\"task_id\":\"task_known\"", "\"taskId\":\"task_known\"", "\"id\":\"task_known\"",
                "\"data\":{\"data\":{\"task_id\":\"task_known\"}}")) {
            submitReply = "{\"error\":\"No eligible Grok media accounts\"," + evidence + "}";
            var unknown = assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
            assertEquals("task_known", unknown.providerTaskId());
        }
        assertEquals(9, submits.get());
    }

    @Test void explicitUpstreamAccountRejectionDoesNotDependOnWireProtocol() {
        submitStatus = 503;
        submitReply = "{\"error\":{\"message\":\"No eligible Grok media accounts\"}}";
        VimixProperties props = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        var adapter = new OpenAiMediaAdapter(JsonMapper.builder().build(), new SecretResolver(props), props);
        var in = withModel(input(3000, null), model("grok-imagine-video-6s", "openai-video", "/v1", 6));
        var rejected = assertThrows(MediaAdapter.RejectedException.class, () -> adapter.submit(in));
        assertEquals("PROVIDER_UNAVAILABLE", rejected.errorCode());
        assertFalse(rejected.retryable());
        assertEquals(1, submits.get());
    }

    @Test void submitRedirectIsUnknownAndNeverRepostedAtTarget() {
        submitStatus = 307;
        assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
        assertEquals(1, submits.get());
        assertEquals(0, mediaReads.get());
    }

    @Test void missingTaskIdAfterAcceptanceIsUnknown() {
        submitReply = "{\"status\":\"queued\"}";
        assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
        assertEquals(1, submits.get());
    }

    @Test void idOnlyCreationStillRetainsOriginalTaskId() {
        submitReply = "{\"id\":\"task_only_id\",\"status\":\"queued\"}";
        assertEquals("task_only_id", adapter().submit(input(3000, null)).providerTaskId());
    }

    @Test void rejectedCreationIsDefinitiveAndNotRetried() {
        submitStatus = 400;
        submitReply = "{\"error\":{\"code\":\"invalid_request_error\",\"message\":\"invalid seconds\"}}";
        assertThrows(MediaAdapter.RejectedException.class, () -> adapter().submit(input(3000, null)));
        assertEquals(1, submits.get());
        submitReply = "{\"id\":\"task_accepted\",\"status\":\"queued\"}";
        var unknown = assertThrows(MediaAdapter.UnknownResultException.class, () -> adapter().submit(input(3000, null)));
        assertEquals("task_accepted", unknown.providerTaskId());
        assertEquals(2, submits.get());
    }

    @Test void invalidOriginalTaskIdCannotChangePollingPath() {
        assertEquals("UNKNOWN", adapter().poll(input(3000, null), "../other/task").status());
        assertTrue(paths.isEmpty());
    }

    @Test void unsupportedVideoLongDurationAndAdditionalReferencesFailBeforeSubmit() {
        Input plain = input(3000, null);
        Input video = new Input(plain.model(), Kind.VIDEO, "p", 3000, null, dir.resolve("source.mp4"), "16:9", dir);
        Input refs = new Input(plain.model(), Kind.VIDEO, "p", 3000, null, null, List.of(dir.resolve("ref.png")), "16:9", dir);
        List<Input> invalid = new ArrayList<>(List.of(video, refs, input(6001, null), input(0, null)));
        invalid.add(withModel(input(4000, null), model("alias", "yuanai-video", "/v1", 3)));
        for (Input i : invalid) assertThrows(IllegalStateException.class, () -> adapter().submit(i));
        assertEquals(0, submits.get());
    }

    private void serveApi(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        paths.add(ex.getRequestMethod() + " " + path);
        if ("POST".equals(ex.getRequestMethod())) {
            submits.incrementAndGet();
            submitted = ex.getRequestBody().readAllBytes();
            submitType = ex.getRequestHeaders().getFirst("Content-Type");
            submitAuth = ex.getRequestHeaders().getFirst("Authorization");
            if (submitStatus == 307) ex.getResponseHeaders().add("Location", mediaUrl);
            json(ex, submitStatus, submitReply);
        } else if (path.equals("/v1/videos/task_original/content")) {
            contentAuth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            if (disconnectContent) { ex.close(); return; }
            if (contentRedirect != null) {
                ex.getResponseHeaders().add("Location", contentRedirect);
                json(ex, 302, "{}");
            } else if (contentStatus == 200 && invalidContent) json(ex, 200, "{\"error\":\"temporary failure\"}");
            else if (contentStatus == 200) binary(ex);
            else json(ex, contentStatus, "{}");
        } else if (path.equals("/v1/videos/task_original")) {
            String result = "{\"id\":\"video_changed\",\"task_id\":\"video_changed\",\"status\":\"" + queryStatus
                    + "\",\"progress\":99,\"video_url\":\"" + mediaUrl + "\",\"error\":{\"code\":\"bad_image\",\"message\":\"图片不可用\"}}";
            json(ex, queryHttpStatus, nested ? "{\"data\":{\"data\":" + result + "}}" : result);
        } else json(ex, 404, "{}");
    }

    private void binary(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().add("Content-Type", "video/mp4");
        ex.sendResponseHeaders(200, mp4.length);
        ex.getResponseBody().write(mp4);
        ex.close();
    }

    private static void json(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private YuanAiVideoAdapter adapter() {
        VimixProperties properties = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        return new YuanAiVideoAdapter(JsonMapper.builder().build(), new SecretResolver(properties), properties);
    }

    private ModelRow model(String modelId, String protocol, String suffix, Integer max) {
        return new ModelRow(1, "yuan-test", "YuanAI 测试", "VIDEO", protocol, "YuanAI", base + suffix,
                "YUAN_TEST_KEY", modelId, false, null, null, null, "text,image", max, false, null, true, false, false, null, null);
    }

    private Input input(int duration, Path image) {
        return new Input(model("grok-imagine-video-1.5-6s", "yuanai-video", "/v1", 6), Kind.VIDEO, "测试画面", duration,
                image, null, "16:9", dir);
    }

    private Input withModel(Input input, ModelRow model) {
        return new Input(model, input.kind(), input.prompt(), input.durationMs(), input.inputImage(), input.inputVideo(),
                input.referenceImages(), input.aspectRatio(), input.workDir());
    }
}
