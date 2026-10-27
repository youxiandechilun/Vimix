package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * 方舟适配的协议形状验证：本地假服务按方舟文档的请求／响应结构应答（不代表真实供应商联调通过）。
 * 覆盖：同步图片、异步视频（排队→运行→成功→下载→按方案截取）、5xx 视为未知、4xx 视为失败、缺密钥。
 */
class ArkMediaAdapterTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private String base;
    private final Map<String, String> lastBodies = new ConcurrentHashMap<>();
    private final AtomicInteger polls = new AtomicInteger();
    private volatile int submitStatus = 200;
    private byte[] png;
    private byte[] mp4;

    @BeforeEach
    void start() throws Exception {
        png = tinyPng();
        mp4 = tinyMp4();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v3/images/generations", ex -> {
            record(ex);
            if (!"Bearer test-key".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                reply(ex, 401, "{\"error\":{\"code\":\"AuthenticationError\",\"message\":\"bad key\"}}");
                return;
            }
            reply(ex, 200, "{\"model\":\"seedream\",\"data\":[{\"url\":\"" + base + "/files/a.png\"}],\"usage\":{\"generated_images\":1}}");
        });
        server.createContext("/api/v3/contents/generations/tasks", ex -> {
            if ("POST".equals(ex.getRequestMethod())) {
                record(ex);
                if (submitStatus != 200) {
                    reply(ex, submitStatus, "{\"error\":{\"code\":\"X\",\"message\":\"status " + submitStatus + "\"}}");
                    return;
                }
                reply(ex, 200, "{\"id\":\"cgt-001\"}");
                return;
            }
            int n = polls.incrementAndGet();
            String status = n == 1 ? "queued" : n == 2 ? "running" : "succeeded";
            reply(ex, 200, "{\"id\":\"cgt-001\",\"status\":\"" + status + "\",\"content\":{\"video_url\":\"" + base + "/files/v.mp4\"}}");
        });
        server.createContext("/files/a.png", ex -> replyBytes(ex, png));
        server.createContext("/files/v.mp4", ex -> replyBytes(ex, mp4));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        Files.createDirectories(dir.resolve("secrets"));
        Files.writeString(dir.resolve("secrets").resolve("backend.env"), "ARK_TEST_KEY=test-key\n");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void imageIsSynchronousAndDownloaded() throws Exception {
        Path input = dir.resolve("in.png");
        Files.write(input, png);
        Submission s = adapter().submit(input(model("ark-image", 0), Kind.IMAGE, 0, input));
        assertNotNull(s.resultFile());
        assertTrue(Files.size(s.resultFile()) > 0);
        String body = lastBodies.get("/api/v3/images/generations");
        assertTrue(body.contains("\"model\":\"seedream-test\""));
        assertTrue(body.contains("\"size\":\"1440x2560\""));
        assertTrue(body.contains("data:image/png;base64,"), "图生图携带输入图片");
    }

    @Test
    void videoSubmitsThenPollsUntilSucceededAndTrims() throws Exception {
        ArkMediaAdapter adapter = adapter();
        Input in = input(model("ark-video", 10), Kind.VIDEO, 3000, null);
        Submission s = adapter.submit(in);
        assertEquals("cgt-001", s.providerTaskId());
        String body = lastBodies.get("/api/v3/contents/generations/tasks");
        assertTrue(body.contains("--ratio 9:16 --duration 5 --resolution 720p"), body);
        assertEquals("RUNNING", adapter.poll(in, s.providerTaskId()).status());
        assertEquals("RUNNING", adapter.poll(in, s.providerTaskId()).status());
        Poll done = adapter.poll(in, s.providerTaskId());
        assertEquals("SUCCEEDED", done.status());
        assertTrue(Files.size(done.resultFile()) > 0);
    }

    @Test
    void serverErrorOnSubmitIsUnknownNotFailed() {
        submitStatus = 503;
        assertThrows(MediaAdapter.UnknownResultException.class,
                () -> adapter().submit(input(model("ark-video", 10), Kind.VIDEO, 5000, null)));
    }

    @Test
    void clientErrorOnSubmitIsFailed() {
        submitStatus = 400;
        MediaAdapter.RejectedException ex = assertThrows(MediaAdapter.RejectedException.class,
                () -> adapter().submit(input(model("ark-video", 10), Kind.VIDEO, 5000, null)));
        assertTrue(ex.getMessage().contains("HTTP 400"));
    }

    @Test
    void missingKeyFailsBeforeAnyRequest() {
        ModelRow m = model("ark-image", 0);
        ModelRow noKey = new ModelRow(m.id(), m.code(), m.displayName(), m.kind(), m.protocol(), m.provider(), m.baseUrl(),
                "ARK_MISSING_KEY", m.modelId(), false, null, null, null, null, null, true, null, true, false, false, null, null);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> adapter().submit(input(noKey, Kind.IMAGE, 0, null)));
        assertTrue(ex.getMessage().contains("ARK_MISSING_KEY"));
        assertTrue(lastBodies.isEmpty());
    }

    private ArkMediaAdapter adapter() {
        VimixProperties props = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s",
                "http://b", null, 0);
        return new ArkMediaAdapter(JsonMapper.builder().build(), new SecretResolver(props), props);
    }

    private ModelRow model(String protocol, int maxSeconds) {
        return new ModelRow(1, "ark-test", "方舟测试", protocol.equals("ark-image") ? "IMAGE" : "VIDEO", protocol, "volcengine-ark",
                base + "/api/v3", "ARK_TEST_KEY", protocol.equals("ark-image") ? "seedream-test" : "seedance-test", false, null,
                null, null, "text,image", maxSeconds == 0 ? null : maxSeconds, true, null, true, false, false, null, null);
    }

    @Test void characterSheetUsesTwoToOneDimensionsWithoutFallingBackToPortrait() throws Exception {
        adapter().submit(new Input(model("ark-image",0),Kind.IMAGE,"人物三视图",0,null,null,"2:1",dir));
        assertTrue(lastBodies.get("/api/v3/images/generations").contains("\"size\":\"2880x1440\""));
    }

    private Input input(ModelRow model, Kind kind, int durationMs, Path image) {
        return new Input(model, kind, "测试提示词", durationMs, image, null, "9:16", dir);
    }

    private void record(HttpExchange ex) throws IOException {
        lastBodies.put(ex.getRequestURI().getPath(), new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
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

    /** 用本机 FFmpeg 生成 6 秒测试视频（与生产一致依赖 PATH 中的 ffmpeg）。 */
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
