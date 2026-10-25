package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.web.BusinessException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ModelCatalogHttpClientTest {
    private HttpServer server;
    private String base;
    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start(); base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }
    @AfterEach void stop() { server.stop(0); }

    @Test void openAiModelsAreListedOnceWithBearerAndNoGuessedCapabilities() {
        var auth = new AtomicReference<String>();
        server.createContext("/v1/models", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"data\":[{\"id\":\"text-a\"},{\"id\":\"vision-b\",\"display_name\":\"多模态 B\"},{\"id\":\"text-a\"}]}");
        });
        var result = client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-completions");
        assertEquals("Bearer test-secret", auth.get()); assertEquals(2, result.models().size());
        assertEquals("text-a", result.models().getFirst().modelId());
        assertEquals("多模态 B", result.models().get(1).displayName()); assertFalse(result.truncated());
        String serialized = JsonMapper.builder().build().writeValueAsString(result);
        assertFalse(serialized.contains("test-secret")); assertFalse(serialized.contains("contextWindow"));
    }

    @Test void explicitYuanAiOriginAndVersionedBaseReadTheSameV1Directory() {
        var requests = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            requests.incrementAndGet();
            assertEquals("Bearer test-secret", exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"data\":[{\"id\":\"grok-imagine-video-6s\"},{\"id\":\"grok-imagine-video-1.5-6s\"}]}");
        });
        for (String url : new String[] { base.substring(0, base.length() - 3), base, base + "/" }) {
            var result = client(Duration.ofSeconds(5)).discover(url, "test-secret", "yuanai-video");
            assertEquals(2, result.models().size());
            assertEquals("grok-imagine-video-6s", result.models().getFirst().modelId());
        }
        assertEquals(3, requests.get());
    }

    @Test void anthropicPaginationUsesSameOriginAndEscapedCursor() {
        var requests = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            assertEquals("test-secret", exchange.getRequestHeaders().getFirst("x-api-key"));
            assertEquals("2023-06-01", exchange.getRequestHeaders().getFirst("anthropic-version"));
            assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
            if (requests.incrementAndGet() == 1) {
                assertEquals("limit=100", exchange.getRequestURI().getRawQuery());
                respond(exchange, 200, "{\"data\":[{\"id\":\"model/a\"}],\"has_more\":true,\"last_id\":\"model/a\"}");
            } else {
                assertEquals("limit=100&after_id=model%2Fa", exchange.getRequestURI().getRawQuery());
                respond(exchange, 200, "{\"data\":[{\"id\":\"model-b\"}],\"has_more\":false}");
            }
        });
        assertEquals(2, client(Duration.ofSeconds(5)).discover(base, "test-secret", "anthropic-messages").models().size());
        assertEquals(2, requests.get());
    }

    @Test void redirectNeverReceivesCredentialAndProviderErrorsAreNotExposed() {
        var redirected = new AtomicInteger();
        server.createContext("/target", exchange -> { redirected.incrementAndGet(); respond(exchange, 200, "{\"data\":[]}"); });
        server.createContext("/v1/models", exchange -> {
            exchange.getResponseHeaders().add("Location", base.replace("/v1", "/target"));
            respond(exchange, 302, "private-provider-error test-secret");
        });
        var failure = assertThrows(BusinessException.class, () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-image"));
        assertEquals(0, redirected.get()); assertFalse(failure.getMessage().contains("test-secret"));
        assertFalse(failure.getMessage().contains("private-provider-error")); assertTrue(failure.getMessage().contains("302"));
    }

    @Test void timeoutIncludesResponseBodyAndDoesNotRetry() {
        var requests = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            requests.incrementAndGet(); exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("{\"data\":[".getBytes(StandardCharsets.UTF_8)); exchange.getResponseBody().flush();
            try { Thread.sleep(400); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        assertThrows(BusinessException.class, () -> client(Duration.ofMillis(150)).discover(base, "test-secret", "openai-video"));
        assertEquals(1, requests.get());
    }

    @Test void oversizedResponseAndInvalidJsonFailWithoutEchoingContent() {
        server.createContext("/v1/models", exchange -> respond(exchange, 200, "{\"data\":[],\"ignored\":\"" + "x".repeat(2 * 1024 * 1024) + "\"}"));
        assertThrows(BusinessException.class, () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses"));
        server.removeContext("/v1/models");
        server.createContext("/v1/models", exchange -> respond(exchange, 200, "private non-json body"));
        assertFalse(assertThrows(BusinessException.class,
                () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses")).getMessage().contains("private"));
    }

    @Test void boundedModelsReturnExplicitTruncation() {
        String body = "{\"data\":[" + java.util.stream.IntStream.range(0, 2001)
                .mapToObj(i -> "{\"id\":\"model-" + i + "\"}").collect(java.util.stream.Collectors.joining(",")) + "]}";
        server.createContext("/v1/models", exchange -> respond(exchange, 200, body));
        var result = client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-completions");
        assertEquals(2000, result.models().size()); assertTrue(result.truncated());
    }

    @Test void repeatedCursorAndInvalidModelIdentityAreRejected() {
        server.createContext("/v1/models", exchange -> respond(exchange, 200, "{\"data\":[{\"id\":\"same\"}],\"has_more\":true,\"last_id\":\"same\"}"));
        assertThrows(BusinessException.class, () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "anthropic-messages"));
        server.removeContext("/v1/models");
        server.createContext("/v1/models", exchange -> respond(exchange, 200, "{\"data\":[{\"id\":42}]}"));
        assertThrows(BusinessException.class, () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses"));
    }

    private ModelCatalogHttpClient client(Duration timeout) {
        return new ModelCatalogHttpClient(JsonMapper.builder().build(),
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(), timeout);
    }
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status, bytes.length);
        try { exchange.getResponseBody().write(bytes); } finally { exchange.close(); }
    }
}
