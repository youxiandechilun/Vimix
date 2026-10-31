package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.service.ModelSecretVault;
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
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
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
    void encryptedSharedConnectionSuppliesTheCurrentUrlAndImageRequestCredential() throws Exception {
        VimixProperties props = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        ModelSecretVault vault = new ModelSecretVault(props);
        String cipher = vault.encrypt("7", "shared-image-key", false);
        ModelConnectionMapper connections = mock(ModelConnectionMapper.class);
        when(connections.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "共享服务", base + "/v1", null, cipher, null)));
        ModelRow m = model("openai-image", 0);
        ModelRow connected = new ModelRow(m.id(), m.code(), m.displayName(), m.kind(), m.protocol(), m.provider(),
                "http://127.0.0.1:1/old", null, m.modelId(), m.acceptsImages(), m.reasoningEfforts(), m.contextWindow(),
                m.maxOutputTokens(), m.inputTypes(), m.maxDurationSeconds(), m.supportsCancel(), m.usageMappingVersion(),
                m.enabled(), m.isDefault(), m.isDev(), null, 7L);
        OpenAiMediaAdapter adapter = new OpenAiMediaAdapter(JsonMapper.builder().build(), new SecretResolver(props, connections, vault), props);
        Submission result = adapter.submit(input(connected, Kind.IMAGE, 0, null));
        assertNotNull(result.resultFile());
        assertEquals("Bearer shared-image-key", lastTypes.get("/v1/images/generations-auth"));
        assertTrue(lastBodies.get("/v1/images/generations").contains("gpt-image-test"));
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
    void compressedMultipartFileRemainsReadableUntilTheRequestFinishes() throws Exception {
        var image = new BufferedImage(1000, 600, BufferedImage.TYPE_INT_RGB);
        var random = new java.util.Random(43);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, random.nextInt(0x1000000));
        }
        Path source = dir.resolve("large-reference.png");
        try { ImageIO.write(image, "png", source.toFile()); }
        finally { image.flush(); }
        byte[] original = Files.readAllBytes(source);
        assertTrue(original.length > 1024 * 1024);
        Submission result = adapter().submit(input(model("openai-image", 0), Kind.IMAGE, 0, source));
        assertTrue(Files.size(result.resultFile()) > 0);
        String body = lastBodies.get("/v1/images/edits");
        assertTrue(body.contains("Content-Type: image/jpeg\r\n\r\n"));
        assertTrue(body.length() > 100_000, "流式请求必须实际读取压缩图正文");
        org.junit.jupiter.api.Assertions.assertArrayEquals(original, Files.readAllBytes(source));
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
    void videoSendsAllSevenReferenceImagesAndRejectsExcessBeforeHttp() throws Exception {
        List<Path> refs = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) {
            Path ref = dir.resolve("ref" + i + (i % 2 == 0 ? ".png" : ".jpg"));
            Files.write(ref, png);
            refs.add(ref);
        }
        Input input = new Input(model("openai-video", 15), Kind.VIDEO, "p", 4000, null, null, refs, "9:16", dir);
        assertThrows(MediaAdapter.RejectedException.class, () -> adapter().submit(input));
        assertFalse(lastBodies.containsKey("/v1/videos"));
        adapter().submit(new Input(model("openai-video", 15), Kind.VIDEO, "p", 4000, null, null,
                refs.subList(0, 7), "9:16", dir));
        JsonNode body = JsonMapper.builder().build().readTree(lastBodies.get("/v1/videos"));
        JsonNode sent = body.path("reference_images");
        assertEquals(OpenAiMediaAdapter.MAX_VIDEO_REFERENCES, sent.size());
        assertTrue(sent.get(0).asString().startsWith("data:image/png;base64,"), sent.get(0).asString());
        assertTrue(sent.get(1).asString().startsWith("data:image/jpeg;base64,"));
        assertTrue(body.path("input_reference").isMissingNode(), "只有参考图时不当作首帧");
    }

    @Test
    void videoWithoutReferencesOmitsField() {
        adapter().submit(input(model("openai-video", 15), Kind.VIDEO, 3000, null));
        assertFalse(lastBodies.get("/v1/videos").contains("reference_images"));
    }

    /** 资料图镜头的两步：先 /images/edits（主图 + 其他角度）出本镜首帧，再 /videos 以首帧 + 参考图做图生视频。 */
    @Test
    void editThenImageToVideoKeepsMaterialAcrossBothSteps() throws Exception {
        Path front = dir.resolve("front.png");
        Path side = dir.resolve("side.png");
        Path back = dir.resolve("back.jpg");
        for (Path p : List.of(front, side, back)) {
            Files.write(p, png);
        }
        OpenAiMediaAdapter adapter = adapter();
        Input edit = new Input(model("openai-image", 0), Kind.IMAGE, "以输入图中的商品为准：桌面场景", 0, front, null,
                List.of(side, back), "9:16", dir);
        Submission frame = adapter.submit(edit);
        assertNotNull(frame.resultFile());
        String multipart = lastBodies.get("/v1/images/edits");
        assertEquals(3, imageParts(multipart), "主图与两张参考图都作为 image[]");
        assertTrue(multipart.indexOf("filename=\"front.png\"") < multipart.indexOf("filename=\"side.png\""), "主图在前");
        assertTrue(multipart.contains("filename=\"back.jpg\"\r\nContent-Type: image/jpeg"));

        Input video = new Input(model("openai-video", 15), Kind.VIDEO, "桌面场景，镜头缓慢推近", 3000, frame.resultFile(), null,
                List.of(front, side, back), "9:16", dir);
        Submission s = adapter.submit(video);
        JsonNode body = JsonMapper.builder().build().readTree(lastBodies.get("/v1/videos"));
        String first = body.path("input_reference").path("image_url").asString();
        assertEquals(MediaHttp.dataUri(frame.resultFile()), first, "首帧是编辑结果，而不是原商品图");
        assertEquals(3, body.path("reference_images").size());
        assertEquals(MediaHttp.dataUri(front), body.path("reference_images").get(0).asString());
        adapter.poll(video, s.providerTaskId());
        adapter.poll(video, s.providerTaskId());
        assertEquals("SUCCEEDED", adapter.poll(video, s.providerTaskId()).status());
    }

    @Test
    void editRejectsExcessImagesBeforeHttpAndAcceptsAllFour() throws Exception {
        Path main = dir.resolve("main.png");
        Files.write(main, png);
        List<Path> refs = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Path ref = dir.resolve("r" + i + ".png");
            Files.write(ref, png);
            refs.add(ref);
        }
        assertThrows(MediaAdapter.RejectedException.class, () -> adapter().submit(
                new Input(model("openai-image", 0), Kind.IMAGE, "p", 0, main, null, refs, "9:16", dir)));
        assertFalse(lastBodies.containsKey("/v1/images/edits"));
        adapter().submit(new Input(model("openai-image", 0), Kind.IMAGE, "p", 0, main, null, refs.subList(0, 3), "9:16", dir));
        String multipart = lastBodies.get("/v1/images/edits");
        assertEquals(OpenAiMediaAdapter.MAX_EDIT_IMAGES, imageParts(multipart));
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
        MediaAdapter.RejectedException ex = assertThrows(MediaAdapter.RejectedException.class,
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
                false, null, true, false, false, null, null);
    }

    @Test void characterSheetTwoToOneReachesBothActualImageRequestFormats() throws Exception {
        var model=model("openai-image",0);
        adapter().submit(new Input(model,Kind.IMAGE,"人物三视图",0,null,null,"2:1",dir));
        assertTrue(lastBodies.get("/v1/images/generations").contains("\"size\":\"2048x1024\""));
        Path reference=dir.resolve("sheet-reference.png");Files.write(reference,png);
        adapter().submit(new Input(model,Kind.IMAGE,"人物三视图",0,reference,null,"2:1",dir));
        assertTrue(lastBodies.get("/v1/images/edits").contains("name=\"size\"\r\n\r\n2048x1024"));
    }

    private Input input(ModelRow model, Kind kind, int durationMs, Path image) {
        return new Input(model, kind, "测试提示词", durationMs, image, null, "9:16", dir);
    }

    private static int imageParts(String multipart) {
        int count = 0;
        for (int i = multipart.indexOf("name=\"image[]\""); i >= 0; i = multipart.indexOf("name=\"image[]\"", i + 1)) {
            count++;
        }
        return count;
    }

    private void record(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        lastTypes.put(path, String.valueOf(ex.getRequestHeaders().getFirst("Content-Type")));
        lastTypes.put(path + "-auth", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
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
