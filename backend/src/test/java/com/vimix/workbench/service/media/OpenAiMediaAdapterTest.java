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
import com.vimix.workbench.service.media.MediaAdapter.Poll;
import com.vimix.workbench.service.media.MediaAdapter.Submission;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenAI 兼容图片／视频适配的协议形状验证：假服务按 2026-10-20 中转站实测返回的结构应答
 * （视频查询平铺返回、完成状态为 done、结果在另一域名）。不代表其他上游一致。
 */
class OpenAiMediaAdapterTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private String base;
    private final Map<String, String> lastBodies = new ConcurrentHashMap<>();
    private final Map<String, String> lastTypes = new ConcurrentHashMap<>();
    private final AtomicInteger polls = new AtomicInteger();
    private volatile int submitStatus = 200;
    private volatile String finalStatus = "done";
    private byte[] png;
    private byte[] mp4;

    @BeforeEach
    void start() throws Exception {
        png = tinyPng();
        mp4 = tinyMp4();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String b64 = Base64.getEncoder().encodeToString(png);
        server.createContext("/v1/images/generations", ex -> {
            record(ex);
            reply(ex, 200, "{\"created\":1,\"data\":[{\"b64_json\":\"" + b64 + "\"}],\"size\":\"1152x2048\"}");
        });
        server.createContext("/v1/images/edits", ex -> {
            record(ex);
            reply(ex, 200, "{\"created\":1,\"data\":[{\"b64_json\":\"" + b64 + "\"}]}");
        });
        server.createContext("/v1/videos", ex -> {
            if ("POST".equals(ex.getRequestMethod())) {
                record(ex);
                if (submitStatus != 200) {
                    reply(ex, submitStatus, "{\"error\":{\"code\":\"X\",\"message\":\"status " + submitStatus + "\"}}");
                    return;
                }
                reply(ex, 200, "{\"id\":\"task_abc\",\"task_id\":\"task_abc\",\"object\":\"video\",\"status\":\"queued\"}");
                return;
            }
            if (!ex.getRequestURI().getPath().equals("/v1/videos/task_abc")) {
                reply(ex, 404, "{}");
                return;
            }
            int n = polls.incrementAndGet();
            String status = n == 1 ? "queued" : n == 2 ? "in_progress" : finalStatus;
            reply(ex, 200, "{\"id\":\"video_x\",\"status\":\"" + status + "\",\"video_url\":\"" + base + "/files/v.mp4\","
                    + "\"video\":{\"url\":\"/v1/videos/task_abc/content\"},\"error\":{\"message\":\"moderation\"}}");
        });
        server.createContext("/files/v.mp4", ex -> {
            lastTypes.put("download-auth", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            replyBytes(ex, mp4);
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        Files.createDirectories(dir.resolve("secrets"));
        Files.writeString(dir.resolve("secrets").resolve("backend.env"), "OAI_TEST_KEY=test-key\n");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void textToImageUsesGenerationsAt2k() throws Exception {
        Submission s = adapter().submit(input(model("openai-image", 0), Kind.IMAGE, 0, null));
        assertNotNull(s.resultFile());
        assertTrue(Files.size(s.resultFile()) > 0);
        String body = lastBodies.get("/v1/images/generations");
        assertTrue(body.contains("\"model\":\"gpt-image-test\""), body);
        assertTrue(body.contains("\"size\":\"1152x2048\""), body);
    }

    @Test
    void imageInputUsesMultipartEdits() throws Exception {
        Path in = dir.resolve("in.png");
        Files.write(in, png);
        Submission s = adapter().submit(input(model("openai-image", 0), Kind.IMAGE, 0, in));
        assertTrue(Files.size(s.resultFile()) > 0);
        assertTrue(lastTypes.get("/v1/images/edits").startsWith("multipart/form-data; boundary="));
        String body = lastBodies.get("/v1/images/edits");
        assertTrue(body.contains("name=\"image[]\"; filename=\"in.png\""), body);
        assertTrue(body.contains("name=\"size\"\r\n\r\n1152x2048"), body);
        assertFalse(lastBodies.containsKey("/v1/images/generations"));
    }

    @Test
    void imageToVideoSendsFirstFrameThenPollsUntilDoneAndTrims() throws Exception {
        Path in = dir.resolve("first.png");
        Files.write(in, png);
        OpenAiMediaAdapter adapter = adapter();
        Input input = input(model("openai-video", 15), Kind.VIDEO, 3000, in);
        Submission s = adapter.submit(input);
        assertEquals("task_abc", s.providerTaskId());
        String body = lastBodies.get("/v1/videos");
        assertTrue(body.contains("\"seconds\":\"3\""), body);
        assertTrue(body.contains("\"resolution\":\"720p\""), body);
        assertTrue(body.contains("\"aspect_ratio\":\"9:16\""), body);
        assertTrue(body.contains("\"input_reference\":{\"image_url\":\"data:image/png;base64,"), body);
        assertEquals("RUNNING", adapter.poll(input, s.providerTaskId()).status());
        assertEquals("RUNNING", adapter.poll(input, s.providerTaskId()).status());
        Poll done = adapter.poll(input, s.providerTaskId());
        assertEquals("SUCCEEDED", done.status(), done.error());
        assertTrue(Files.size(done.resultFile()) > 0);
        assertEquals("null", lastTypes.get("download-auth"), "结果在第三方域名，不携带密钥");
    }

    @Test
    void longShotIsCappedAt15Seconds() {
        adapter().submit(input(model("openai-video", 0), Kind.VIDEO, 40_000, null));
        assertTrue(lastBodies.get("/v1/videos").contains("\"seconds\":\"15\""));
    }

    @Test
    void failedTaskIsFailedWithReason() {
        finalStatus = "failed";
        OpenAiMediaAdapter adapter = adapter();
        Input input = input(model("openai-video", 15), Kind.VIDEO, 5000, null);
        String id = adapter.submit(input).providerTaskId();
        adapter.poll(input, id);
        adapter.poll(input, id);
        Poll failed = adapter.poll(input, id);
        assertEquals("FAILED", failed.status());
        assertTrue(failed.error().contains("moderation"), failed.error());
    }

    @Test
    void videoInputIsRejectedBeforeAnyRequest() throws Exception {
        Path video = dir.resolve("in.mp4");
        Files.write(video, mp4);
        Input input = new Input(model("openai-video", 15), Kind.VIDEO, "p", 5000, null, video, "9:16", dir);
        assertThrows(IllegalStateException.class, () -> adapter().submit(input));
        assertTrue(lastBodies.isEmpty());
    }

    @Test
    void serverErrorOnSubmitIsUnknownNotFailed() {
        submitStatus = 502;
        assertThrows(MediaAdapter.UnknownResultException.class,
                () -> adapter().submit(input(model("openai-video", 15), Kind.VIDEO, 5000, null)));
    }

    @Test
    void clientErrorOnSubmitIsFailed() {
        submitStatus = 400;
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> adapter().submit(input(model("openai-video", 15), Kind.VIDEO, 5000, null)));
        assertTrue(ex.getMessage().contains("HTTP 400"));
    }

    private OpenAiMediaAdapter adapter() {
        VimixProperties props = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s",
                "http://b", null, 0);
        return new OpenAiMediaAdapter(JsonMapper.builder().build(), new SecretResolver(props), props);
    }

    private ModelRow model(String protocol, int maxSeconds) {
        boolean image = protocol.equals("openai-image");
        return new ModelRow(1, "oai-test", "中转测试", image ? "IMAGE" : "VIDEO", protocol, "relay", base + "/v1", "OAI_TEST_KEY",
                image ? "gpt-image-test" : "video-test", false, null, null, null, "text,image", maxSeconds == 0 ? null : maxSeconds,
                false, null, true, false, false, null);
    }

    private Input input(ModelRow model, Kind kind, int durationMs, Path image) {
        return new Input(model, kind, "测试提示词", durationMs, image, null, "9:16", dir);
    }

    private void record(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        lastTypes.put(path, String.valueOf(ex.getRequestHeaders().getFirst("Content-Type")));
        lastBodies.put(path, new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static void reply(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void replyBytes(HttpExchange ex, byte[] bytes) throws IOException {
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static byte[] tinyPng() throws IOException {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private byte[] tinyMp4() throws Exception {
        Path out = Files.createTempFile(dir, "v", ".mp4");
        Process p = new ProcessBuilder(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                "color=c=green:s=160x284:d=6", "-c:v", "libx264", "-pix_fmt", "yuv420p", out.toString()))
                .redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        p.waitFor();
        return Files.readAllBytes(out);
    }
}
