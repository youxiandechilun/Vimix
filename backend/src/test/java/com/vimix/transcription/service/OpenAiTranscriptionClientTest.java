package com.vimix.transcription.service;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver.ModelCredentials;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class OpenAiTranscriptionClientTest {
    @TempDir Path directory;
    private HttpServer server;
    private Path wav;
    private ModelCredentials credentials;
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        wav = directory.resolve("sample.wav"); Files.write(wav, "test-audio".getBytes(StandardCharsets.UTF_8));
        credentials = new ModelCredentials("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "test-only-key");
    }
    @AfterEach void stop() { server.stop(0); }

    @Test void multipartTransmitsModelAudioAndJsonFormatWithoutFabricatingTimestamps() {
        var body = new AtomicReference<String>(); var authorization = new AtomicReference<String>();
        server.createContext("/v1/audio/transcriptions", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = "{\"text\":\"测试语音\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length); exchange.getResponseBody().write(response); exchange.close();
        });
        var result = client(Duration.ofSeconds(5)).transcribe(credentials, "speech-model", wav, "test-request");
        assertEquals(OpenAiTranscriptionClient.Status.COMPLETED, result.status());
        assertEquals("Bearer test-only-key", authorization.get());
        assertTrue(body.get().contains("name=\"model\"\r\n\r\nspeech-model"));
        assertTrue(body.get().contains("name=\"response_format\"\r\n\r\njson"));
        assertTrue(body.get().contains("Content-Type: audio/wav\r\n\r\ntest-audio"));
        var segment = result.transcript().segments().getFirst();
        assertEquals("测试语音", segment.text()); assertNull(segment.startSec()); assertNull(segment.endSec());
    }

    @Test void acceptsRealVerboseSegmentsAndLanguage() {
        response(200, "{\"text\":\"你好\",\"language\":\"zh\",\"segments\":[{\"start\":0.25,\"end\":1.75,\"text\":\"你好\"}]}");
        var result = client(Duration.ofSeconds(5)).transcribe(credentials, "model", wav, "id");
        assertEquals(OpenAiTranscriptionClient.Status.COMPLETED, result.status());
        assertEquals("zh", result.transcript().language());
        assertEquals(0.25, result.transcript().segments().getFirst().startSec());
        assertEquals(1.75, result.transcript().segments().getFirst().endSec());
    }

    @Test void emptyTextIsSuccessfulNoSpeech() {
        response(200, "{\"text\":\"\"}");
        var result = client(Duration.ofSeconds(5)).transcribe(credentials, "model", wav, "id");
        assertEquals(OpenAiTranscriptionClient.Status.COMPLETED, result.status());
        assertTrue(result.transcript().available()); assertTrue(result.transcript().segments().isEmpty());
    }

    @Test void invalidJsonOrInvalidTimingIsUnknown() {
        assertThrows(IllegalArgumentException.class, () -> new OpenAiTranscriptionClient(json).parse(
                "{\"segments\":[{\"start\":3,\"end\":2,\"text\":\"no\"}]}".getBytes(StandardCharsets.UTF_8)));
        response(200, "{\"unexpected\":true}");
        assertEquals(OpenAiTranscriptionClient.Status.UNKNOWN,
                client(Duration.ofSeconds(5)).transcribe(credentials, "model", wav, "id").status());
    }

    @Test void explicitRejectionIsNotUnknownAndDoesNotExposeProviderBody() {
        response(401, "{\"error\":\"sensitive-provider-body\"}");
        var result = client(Duration.ofSeconds(5)).transcribe(credentials, "model", wav, "id");
        assertEquals(OpenAiTranscriptionClient.Status.REJECTED, result.status());
        assertFalse(result.note().contains("sensitive"));
    }

    @Test void providerFailureIsUnknown() {
        response(500, "{\"error\":\"failed\"}");
        assertEquals(OpenAiTranscriptionClient.Status.UNKNOWN,
                client(Duration.ofSeconds(5)).transcribe(credentials, "model", wav, "id").status());
    }

    @Test void missingPreparedFileIsDefiniteFailureBeforeTransport() {
        var result = client(Duration.ofSeconds(5)).transcribe(credentials, "model", directory.resolve("missing.wav"), "id");
        assertEquals(OpenAiTranscriptionClient.Status.REJECTED, result.status());
        assertTrue(result.note().contains("未发起转写"));
    }

    @Test void timeoutDoesNotRetryThePaidRequest() {
        var calls = new AtomicInteger();
        server.createContext("/v1/audio/transcriptions", exchange -> {
            calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            try { Thread.sleep(300); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        assertEquals(OpenAiTranscriptionClient.Status.UNKNOWN,
                client(Duration.ofMillis(100)).transcribe(credentials, "model", wav, "id").status());
        assertEquals(1, calls.get());
    }

    @Test void oversizedResponseIsStoppedAndRemainsUnknown() {
        response(200, "{\"text\":\"" + "x".repeat(1024 * 1024) + "\"}");
        assertEquals(OpenAiTranscriptionClient.Status.UNKNOWN,
                client(Duration.ofSeconds(5)).transcribe(credentials, "model", wav, "id").status());
    }

    private OpenAiTranscriptionClient client(Duration duration) {
        return new OpenAiTranscriptionClient(json, HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(), duration);
    }
    private void response(int code, String body) {
        server.createContext("/v1/audio/transcriptions", exchange -> {
            exchange.getRequestBody().readAllBytes(); byte[] response = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, response.length);
            try { exchange.getResponseBody().write(response); } finally { exchange.close(); }
        });
    }
}
