package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.service.media.MediaAdapter.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** Local HTTP only: repeat POST solely after this image gateway has explicitly refused admission. */
class MediaImageAdmissionRetryTest {
    private static final String CAPACITY = "{\"error\":{\"message\":\"No available compatible accounts\",\"type\":\"server_error\"}}";
    @TempDir Path dir;
    private HttpServer server;
    private String base, success;
    private final AtomicInteger posts = new AtomicInteger(), gets = new AtomicInteger();
    private final List<byte[]> bodies = new ArrayList<>();
    private final List<String> authorizations = new ArrayList<>(), contentTypes = new ArrayList<>();
    private volatile int capacityReplies;
    private volatile int followingStatus = 200;
    private volatile String followingBody;
    private volatile boolean followingDisconnect;

    @BeforeEach void start() throws Exception {
        var image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", image);
        success = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(image.toByteArray()) + "\"}]}";
        Files.createDirectories(dir.resolve("secrets"));
        Files.writeString(dir.resolve("secrets/backend.env"), "IMAGE_ADMISSION_FIXTURE_KEY=fixture-key\n");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }
    @AfterEach void stop() { server.stop(0); }

    @Test void twoDefinitiveRefusalsThenSuccessStayInsideOneSubmitWithTheSameFrozenRequest() throws Exception {
        capacityReplies = 2;
        Submission result = adapter().submit(input(false));
        assertNotNull(result.resultFile());
        assertTrue(Files.size(result.resultFile()) > 0);
        assertEquals(3, posts.get()); assertEquals(0, gets.get());
        assertArrayEquals(bodies.get(0), bodies.get(1)); assertArrayEquals(bodies.get(0), bodies.get(2));
        assertEquals(List.of("Bearer fixture-key", "Bearer fixture-key", "Bearer fixture-key"), authorizations);
        assertTrue(new String(bodies.get(0), StandardCharsets.UTF_8).contains("frozen original prompt"));
    }

    @Test void exhaustedImageAdmissionRetriesAreDefinitiveNonRetryableWithTheLastHttpEvidence() {
        capacityReplies = 100;
        RejectedException failure = assertThrows(RejectedException.class, () -> adapter().submit(input(false)));
        assertEquals("MEDIA_UPSTREAM_UNAVAILABLE", failure.errorCode()); assertFalse(failure.retryable());
        assertEquals(3, posts.get()); assertEquals(0, gets.get());
        assertNotNull(failure.submissionEvidence()); assertEquals(503, failure.submissionEvidence().statusCode());
        assertEquals(CAPACITY, failure.submissionEvidence().rawBody());
    }

    @Test void multipartRetryReusesExactFrozenReferenceBytesRatherThanBuildingAnotherGeneration() throws Exception {
        capacityReplies = 1;
        Submission result = adapter().submit(input(true));
        assertNotNull(result.resultFile()); assertEquals(2, posts.get());
        assertArrayEquals(bodies.get(0), bodies.get(1));
        assertEquals(contentTypes.get(0), contentTypes.get(1));
        assertTrue(contentTypes.get(0).startsWith("multipart/form-data; boundary="));
    }

    @Test void lostResponseAfterOneDefinitiveRefusalStopsImmediatelyAsUnknownWithoutAThirdPost() {
        capacityReplies = 1; followingDisconnect = true;
        UnknownResultException failure = assertThrows(UnknownResultException.class, () -> adapter().submit(input(false)));
        assertEquals("RESULT_UNKNOWN", failure.errorCode()); assertNull(failure.providerTaskId());
        assertEquals(2, posts.get()); assertEquals(0, gets.get());
    }

    @Test void admissionOrResultEvidenceOverridesTheCapacityMessageAndNeverRetries() {
        followingStatus = 503;
        for (String evidence : List.of("\"task_id\":\"known_original\"", "\"status\":\"in_progress\"",
                "\"created\":123", "\"data\":[{\"b64_json\":\"already_generated\"}]",
                "\"output\":{\"job_id\":\"known_original\"}")) {
            followingBody = "{\"error\":{\"message\":\"No available compatible accounts\"}," + evidence + "}";
            int before = posts.get();
            assertThrows(UnknownResultException.class, () -> adapter().submit(input(false)), evidence);
            assertEquals(before + 1, posts.get());
        }
        assertEquals(0, gets.get());
    }

    @Test void generic503Substring429AndPermanentRejectionDoNotAcquireTheNewRetryContract() {
        followingStatus = 503;
        for (String body : List.of("{\"error\":{\"message\":\"upstream unavailable\"}}",
                "{\"error\":{\"message\":\"No available compatible accounts; retry\"}}")) {
            followingBody = body; int before = posts.get();
            assertThrows(UnknownResultException.class, () -> adapter().submit(input(false)));
            assertEquals(before + 1, posts.get());
        }
        followingStatus = 429; followingBody = CAPACITY;
        int before = posts.get();
        assertThrows(UnknownResultException.class, () -> adapter().submit(input(false)));
        assertEquals(before + 1, posts.get());
        followingStatus = 503;
        followingBody = "{\"error\":{\"code\":\"insufficient_balance\",\"message\":\"No available compatible accounts\"}}";
        before = posts.get();
        RejectedException permanent = assertThrows(RejectedException.class, () -> adapter().submit(input(false)));
        assertEquals("PROVIDER_REJECTED", permanent.errorCode()); assertFalse(permanent.retryable());
        assertEquals(before + 1, posts.get());
    }

    @Test void theSpecificImageGatewayContractDoesNotAuthorizeVideoPosts() {
        followingStatus = 503; followingBody = CAPACITY;
        var videoModel = new ModelRow(1, "video-fixture", "视频", "VIDEO", "openai-video", "fixture",
                base + "/v1", "IMAGE_ADMISSION_FIXTURE_KEY", "fixture-video", false,
                null, null, null, "text,image", 6, false, null, true, false, false, null, null);
        assertThrows(UnknownResultException.class, () -> adapter().submit(new Input(videoModel, Kind.VIDEO,
                "frozen original prompt", 1000, null, null, "16:9", dir)));
        assertEquals(1, posts.get());
    }

    private void serve(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) { gets.incrementAndGet(); exchange.close(); return; }
        int number = posts.incrementAndGet();
        bodies.add(exchange.getRequestBody().readAllBytes());
        authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
        contentTypes.add(exchange.getRequestHeaders().getFirst("Content-Type"));
        boolean refused = number <= capacityReplies;
        if (!refused && followingDisconnect) { exchange.close(); return; }
        byte[] body = (refused ? CAPACITY : followingBody == null ? success : followingBody).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(refused ? 503 : followingStatus, body.length);
        exchange.getResponseBody().write(body); exchange.close();
    }

    private OpenAiMediaAdapter adapter() {
        var properties = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        return new OpenAiMediaAdapter(JsonMapper.builder().build(), new SecretResolver(properties), properties);
    }

    private Input input(boolean withReference) throws IOException {
        var model = new ModelRow(1, "image-fixture", "图片", "IMAGE", "openai-image", "fixture",
                base + "/v1", "IMAGE_ADMISSION_FIXTURE_KEY", "fixture-image", false,
                null, null, null, "text,image", 6, false, null, true, false, false, null, null);
        Path reference = null;
        if (withReference) {
            reference = dir.resolve("reference.png");
            ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", reference.toFile());
        }
        return new Input(model, Kind.IMAGE, "frozen original prompt", 1000, reference, null, "16:9", dir);
    }
}
