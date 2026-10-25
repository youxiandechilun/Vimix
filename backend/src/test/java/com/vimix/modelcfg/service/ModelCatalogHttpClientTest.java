package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.web.BusinessException;
import java.io.IOException;
import java.io.EOFException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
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

    @Test void independentDirectoryProtocolsUseTheirOwnPathAndAuthentication() {
        var requests = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            requests.incrementAndGet();
            if (exchange.getRequestURI().getRawQuery() == null) {
                assertEquals("Bearer test-secret", exchange.getRequestHeaders().getFirst("Authorization"));
                assertNull(exchange.getRequestHeaders().getFirst("x-api-key"));
            } else {
                assertEquals("limit=100", exchange.getRequestURI().getRawQuery());
                assertEquals("test-secret", exchange.getRequestHeaders().getFirst("x-api-key"));
                assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
            }
            respond(exchange, 200, "{\"data\":[{\"id\":\"directory-model\"}]}");
        });
        for (String protocol : new String[] { "openai-models", "anthropic-models" }) {
            for (String url : new String[] { base.substring(0, base.length() - 3), base, base + "/" }) {
                assertEquals("directory-model", client(Duration.ofSeconds(5)).discover(url, "test-secret", protocol)
                        .models().getFirst().modelId());
            }
        }
        assertEquals(6, requests.get());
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
        var error = assertThrows(BusinessException.class, () -> client(Duration.ofMillis(150)).discover(base, "test-secret", "openai-video"));
        assertEquals("获取模型列表超时，请检查地址后重试", error.getMessage());
        assertEquals(1, requests.get());
    }

    @Test void oversizedResponseAndInvalidJsonFailWithoutEchoingContent() {
        server.createContext("/v1/models", exchange -> respond(exchange, 200, "{\"data\":[],\"ignored\":\"" + "x".repeat(2 * 1024 * 1024) + "\"}"));
        assertEquals("模型列表响应超过 2 MB，请手动添加需要的模型 ID", assertThrows(BusinessException.class,
                () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses")).getMessage());
        server.removeContext("/v1/models");
        server.createContext("/v1/models", exchange -> respond(exchange, 200, "private non-json body"));
        assertEquals("模型列表返回的内容不是有效 JSON，请核对接口根地址或手动添加模型 ID", assertThrows(BusinessException.class,
                () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses")).getMessage());
    }

    @Test void transientConnectionAndDisconnectRetryOnceWithTheSameRequest() {
        var received = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            received.incrementAndGet();
            assertEquals("Bearer test-secret", exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"data\":[{\"id\":\"recovered\"}]}");
        });
        for (Throwable failure : new Throwable[] { new ConnectException("private-provider-message test-secret"),
                new SocketException("private-provider-message test-secret"), new IOException("outer", new EOFException("private")) }) {
            var attempts = new AtomicInteger();
            var http = failingHttp(attempts, failure);
            var client = new ModelCatalogHttpClient(JsonMapper.builder().build(), http, Duration.ofSeconds(5));
            assertEquals("recovered", client.discover(base, "test-secret", "openai-responses").models().getFirst().modelId());
            assertEquals(2, attempts.get());
            var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
            verify(http, times(2)).sendAsync(requests.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
            assertEquals(requests.getAllValues().get(0).uri(), requests.getAllValues().get(1).uri());
            assertEquals(requests.getAllValues().get(0).headers().map(), requests.getAllValues().get(1).headers().map());
        }
        assertEquals(3, received.get());
    }

    @Test void repeatedTransientFailureStopsAfterTwoAttempts() {
        var attempts = new AtomicInteger();
        var http = failingHttp(attempts, new ConnectException("private test-secret"), new ConnectException("private test-secret"));
        var client = new ModelCatalogHttpClient(JsonMapper.builder().build(), http, Duration.ofSeconds(5));
        assertEquals("无法连接模型服务，请检查网络或稍后重试", assertThrows(BusinessException.class,
                () -> client.discover(base, "test-secret", "openai-responses")).getMessage());
        assertEquals(2, attempts.get());
    }

    @Test void retryUsesTheOriginalOverallDeadline() {
        var attempts = new AtomicInteger();
        var http = mock(HttpClient.class);
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(http.sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any())).thenAnswer(invocation -> {
            var future = new CompletableFuture<HttpResponse<byte[]>>();
            if (attempts.getAndIncrement() == 0) {
                CompletableFuture.runAsync(() -> future.completeExceptionally(new ConnectException("private test-secret")),
                        CompletableFuture.delayedExecutor(60, java.util.concurrent.TimeUnit.MILLISECONDS));
            }
            return future;
        });
        var client = new ModelCatalogHttpClient(JsonMapper.builder().build(), http, Duration.ofMillis(250));
        assertEquals("获取模型列表超时，请检查地址后重试", assertThrows(BusinessException.class,
                () -> client.discover(base, "test-secret", "openai-responses")).getMessage());
        assertEquals(2, attempts.get());
        var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(2)).sendAsync(requests.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
        assertTrue(requests.getAllValues().get(1).timeout().orElseThrow()
                .compareTo(requests.getAllValues().get(0).timeout().orElseThrow().minusMillis(40)) < 0);
    }

    @Test void permanentNetworkAndSecurityFailuresDoNotRetry() {
        for (Throwable failure : new Throwable[] { new SSLHandshakeException("private test-secret"),
                new HttpConnectTimeoutException("private test-secret"), new SocketTimeoutException("private test-secret"),
                new UnknownHostException("private test-secret"), new CancellationException("private test-secret"),
                new ConnectException("private test-secret").initCause(new java.nio.channels.UnresolvedAddressException()),
                new java.net.NoRouteToHostException("private test-secret"), new java.net.PortUnreachableException("private test-secret"),
                new IOException("private test-secret"), new IllegalArgumentException("private test-secret") }) {
            var attempts = new AtomicInteger();
            var client = new ModelCatalogHttpClient(JsonMapper.builder().build(), failingHttp(attempts, failure), Duration.ofSeconds(5));
            var error = assertThrows(BusinessException.class, () -> client.discover(base, "test-secret", "openai-responses"));
            assertFalse(error.getMessage().contains("private")); assertFalse(error.getMessage().contains("test-secret"));
            assertEquals(1, attempts.get(), failure.getClass().getSimpleName());
            if (failure.getCause() instanceof java.nio.channels.UnresolvedAddressException) {
                assertEquals("无法解析模型服务域名，请检查服务地址和本机网络", error.getMessage());
            }
        }
    }

    @Test void httpRejectionMalformedJsonAndOversizeAreNotRetried() {
        for (int status : new int[] { 401, 403, 404, 429, 500, 503 }) {
            var attempts = new AtomicInteger();
            server.createContext("/v1/models", exchange -> {
                attempts.incrementAndGet(); respond(exchange, status, "private-provider-body test-secret");
            });
            assertTrue(assertThrows(BusinessException.class,
                    () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses")).getMessage().contains("HTTP " + status));
            assertEquals(1, attempts.get()); server.removeContext("/v1/models");
        }
        for (String body : new String[] { "private-provider-body test-secret", "{\"data\":[],\"ignored\":\"" + "x".repeat(2 * 1024 * 1024) + "\"}" }) {
            var attempts = new AtomicInteger();
            server.createContext("/v1/models", exchange -> { attempts.incrementAndGet(); respond(exchange, 200, body); });
            assertThrows(BusinessException.class, () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses"));
            assertEquals(1, attempts.get()); server.removeContext("/v1/models");
        }
    }

    @Test void rejectedHttpResponseWithAnInterruptedBodyIsNotRetried() {
        var attempts = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            attempts.incrementAndGet(); exchange.sendResponseHeaders(401, 100);
            exchange.getResponseBody().write("private-provider-body test-secret".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        assertTrue(assertThrows(BusinessException.class,
                () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses")).getMessage().contains("HTTP 401"));
        assertEquals(1, attempts.get());
    }

    @Test void failureLogsContainOnlySafeMetadataAndExceptionClasses() {
        var logger = (Logger) LoggerFactory.getLogger(ModelCatalogHttpClient.class);
        var records = new ListAppender<ILoggingEvent>(); records.start(); logger.addAppender(records);
        MDC.put("traceId", "catalog-test-trace");
        try {
            var client = new ModelCatalogHttpClient(JsonMapper.builder().build(),
                    failingHttp(new AtomicInteger(), new SSLHandshakeException("private-provider-message test-secret")), Duration.ofSeconds(5));
            assertThrows(BusinessException.class, () -> client.discover(base, "test-secret", "openai-responses"));
            server.createContext("/v1/models", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/test-secret");
                respond(exchange, 401, "private-provider-body test-secret");
            });
            assertThrows(BusinessException.class, () -> client(Duration.ofSeconds(5)).discover(base, "test-secret", "openai-responses"));
            assertEquals(2, records.list.size());
            String logged = records.list.stream().map(ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n"));
            assertTrue(logged.contains("traceId=catalog-test-trace")); assertTrue(logged.contains("category=TLS"));
            assertTrue(logged.contains("SSLHandshakeException")); assertTrue(logged.contains("httpStatus=401"));
            assertTrue(logged.contains("contentType=other")); assertTrue(logged.contains("responseBytes=33"));
            assertFalse(logged.contains("test-secret")); assertFalse(logged.contains("private-provider")); assertFalse(logged.contains(base));
            assertTrue(records.list.stream().allMatch(event -> event.getThrowableProxy() == null));
        } finally {
            MDC.remove("traceId"); logger.detachAppender(records); records.stop();
        }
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

    private static HttpClient failingHttp(AtomicInteger attempts, Throwable... failures) {
        var http = mock(HttpClient.class);
        var fallback = new AtomicReference<HttpClient>();
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(http.sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any())).thenAnswer(invocation -> {
            int index = attempts.getAndIncrement();
            if (index < failures.length) return CompletableFuture.failedFuture(failures[index]);
            var delegate = fallback.updateAndGet(value -> value == null
                    ? HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build() : value);
            return delegate.sendAsync(invocation.getArgument(0), invocation.getArgument(1));
        });
        return http;
    }
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status, bytes.length);
        try { exchange.getResponseBody().write(bytes); } finally { exchange.close(); }
    }
}
