package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.vimix.common.web.BusinessException;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLProtocolException;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;

class ModelCatalogTlsFailureTest {
    private static final String CLOSED = "Remote host terminated the handshake";
    private static final String BEFORE_HANDSHAKE = "Remote host closed the channel";
    private static final String BASE = "https://private-provider.invalid/v1";

    @Test void preciseJdkHandshakeClosureRetriesTheSameReadRequestAndRecovers() {
        for (String message : List.of(CLOSED, BEFORE_HANDSHAKE)) {
            for (Throwable cause : new Throwable[] { null, new EOFException("private test-secret"),
                    new SocketException("private test-secret") }) {
                var attempts = new AtomicInteger();
                var http = http(attempts, handshake(message, cause));
                assertEquals("recovered", client(http).discover(BASE, "test-secret", "openai-responses")
                        .models().getFirst().modelId());
                assertEquals(2, attempts.get());
                var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
                verify(http, times(2)).sendAsync(requests.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
                assertEquals(requests.getAllValues().getFirst().uri(), requests.getAllValues().getLast().uri());
                assertEquals(requests.getAllValues().getFirst().headers().map(), requests.getAllValues().getLast().headers().map());
                assertTrue(requests.getAllValues().stream().allMatch(request -> "GET".equals(request.method())));
            }
        }
    }

    @Test void repeatedHandshakeClosureStopsAfterTwoAttemptsWithAnAccurateHint() {
        var attempts = new AtomicInteger();
        var failure = assertThrows(BusinessException.class, () -> client(http(attempts,
                handshake(CLOSED, null), handshake(BEFORE_HANDSHAKE, null)))
                .discover(BASE, "test-secret", "openai-responses"));
        assertEquals(2, attempts.get());
        assertEquals("模型服务在 HTTPS 握手时中断了连接，请稍后重试", failure.getMessage());
    }

    @Test void certificatePeerAndProtocolFailuresRemainNonRetryableIncludingNestedCauses() {
        for (Throwable security : new Throwable[] { new CertificateException("private test-secret"),
                new CertPathBuilderException("private test-secret"), new CertPathValidatorException("private test-secret"),
                new SSLPeerUnverifiedException("private test-secret"), new SSLProtocolException("private test-secret") }) {
            assertOneAttempt(security);
            assertOneAttempt(handshake(CLOSED, new IOException("private test-secret", security)));
            assertOneAttempt(new SSLException("private test-secret", handshake(BEFORE_HANDSHAKE, security)));
        }
        assertOneAttempt(handshake("No subject alternative DNS name matching private test-secret found.", null));
        assertOneAttempt(handshake("Received fatal alert: handshake_failure", null));
    }

    @Test void otherTlsMessagesAndPartialMatchesDoNotBroadenRetryEligibility() {
        for (Throwable failure : new Throwable[] { handshake("private " + CLOSED, null),
                handshake(CLOSED + " test-secret", null), handshake(null, null),
                new SSLException(CLOSED), new SSLProtocolException(CLOSED),
                new SSLException("private test-secret", handshake(CLOSED, null)) }) {
            assertOneAttempt(failure);
        }
        Throwable deepCause = new CertificateException("private test-secret");
        for (int depth = 0; depth < 20; depth++) deepCause = new IOException("private test-secret", deepCause);
        assertOneAttempt(handshake(CLOSED, deepCause));
    }

    @Test void timeoutAndCancellationCausesDoNotRetryHandshakeClosures() {
        assertOneAttempt(handshake(CLOSED, new HttpTimeoutException("private test-secret")));
        assertOneAttempt(handshake(CLOSED, new CancellationException("private test-secret")));
        assertOneAttempt(handshake(CLOSED, new InterruptedException("private test-secret")));
    }

    @Test void handshakeRetryKeepsTheOriginalOverallDeadline() {
        var attempts = new AtomicInteger();
        var http = mock(HttpClient.class);
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(http.sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any())).thenAnswer(invocation -> {
            var future = new CompletableFuture<HttpResponse<byte[]>>();
            if (attempts.getAndIncrement() == 0) {
                CompletableFuture.runAsync(() -> future.completeExceptionally(handshake(CLOSED, null)),
                        CompletableFuture.delayedExecutor(60, TimeUnit.MILLISECONDS));
            }
            return future;
        });
        var client = new ModelCatalogHttpClient(JsonMapper.builder().build(), http, Duration.ofMillis(250));
        assertEquals("获取模型列表超时，请检查地址后重试", assertThrows(BusinessException.class,
                () -> client.discover(BASE, "test-secret", "openai-responses")).getMessage());
        assertEquals(2, attempts.get());
        var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(2)).sendAsync(requests.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
        assertTrue(requests.getAllValues().getLast().timeout().orElseThrow()
                .compareTo(requests.getAllValues().getFirst().timeout().orElseThrow().minusMillis(40)) < 0);
    }

    @Test void logsContainOnlyAllowlistedTlsReasonsAndNeverProviderMessages() {
        var logger = (Logger) LoggerFactory.getLogger(ModelCatalogHttpClient.class);
        var records = new ListAppender<ILoggingEvent>(); records.start(); logger.addAppender(records);
        MDC.put("traceId", "tls-test-trace");
        try {
            var attempts = new AtomicInteger();
            assertThrows(BusinessException.class, () -> client(http(attempts,
                    handshake(CLOSED, new EOFException("private test-secret")),
                    handshake(BEFORE_HANDSHAKE, null))).discover(BASE, "test-secret", "openai-responses"));
            assertOneAttempt(handshake(CLOSED, new CertificateException("private test-secret")));
            assertOneAttempt(new SSLPeerUnverifiedException("private test-secret"));
            assertOneAttempt(new SSLProtocolException("private test-secret"));
            assertOneAttempt(handshake("private test-secret", null));
            String logged = records.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .collect(java.util.stream.Collectors.joining("\n"));
            assertEquals(6, records.list.size());
            assertTrue(logged.contains("traceId=tls-test-trace"));
            assertTrue(logged.contains("category=TLS_HANDSHAKE_CLOSED attempt=1 retry=true"));
            assertTrue(logged.contains("category=TLS_HANDSHAKE_CLOSED attempt=2 retry=false"));
            for (String reason : List.of("REMOTE_HANDSHAKE_CLOSED", "CERTIFICATE", "PEER_VERIFICATION", "PROTOCOL", "TLS_OTHER")) {
                assertTrue(logged.contains("tlsReason=" + reason));
            }
            assertFalse(logged.contains("private")); assertFalse(logged.contains("test-secret"));
            assertFalse(logged.contains(CLOSED)); assertFalse(logged.contains(BEFORE_HANDSHAKE));
            assertTrue(records.list.stream().allMatch(event -> event.getThrowableProxy() == null));
        } finally {
            MDC.remove("traceId"); logger.detachAppender(records); records.stop();
        }
    }

    private static SSLHandshakeException handshake(String message, Throwable cause) {
        var failure = new SSLHandshakeException(message);
        if (cause != null) failure.initCause(cause);
        return failure;
    }

    private static void assertOneAttempt(Throwable failure) {
        var attempts = new AtomicInteger();
        var error = assertThrows(BusinessException.class, () -> client(http(attempts, failure))
                .discover(BASE, "test-secret", "openai-responses"));
        assertEquals(1, attempts.get(), failure.getClass().getSimpleName());
        assertFalse(error.getMessage().contains("private")); assertFalse(error.getMessage().contains("test-secret"));
    }

    private static ModelCatalogHttpClient client(HttpClient http) {
        return new ModelCatalogHttpClient(JsonMapper.builder().build(), http, Duration.ofSeconds(5));
    }

    private static HttpClient http(AtomicInteger attempts, Throwable... failures) {
        var http = mock(HttpClient.class);
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(http.sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any())).thenAnswer(invocation -> {
            int index = attempts.getAndIncrement();
            if (index < failures.length) return CompletableFuture.failedFuture(failures[index]);
            return CompletableFuture.completedFuture(new CatalogResponse(invocation.getArgument(0)));
        });
        return http;
    }

    private record CatalogResponse(HttpRequest request) implements HttpResponse<byte[]> {
        @Override public int statusCode() { return 200; }
        @Override public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (name, value) -> true); }
        @Override public byte[] body() { return "{\"data\":[{\"id\":\"recovered\"}]}".getBytes(StandardCharsets.UTF_8); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request.uri(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
