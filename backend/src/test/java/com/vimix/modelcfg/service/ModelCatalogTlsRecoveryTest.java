package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntPredicate;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import tools.jackson.databind.json.JsonMapper;

/** 使用真实 JDK TLS 握手；测试证书只存在于临时目录和本测试的 SSLContext。 */
class ModelCatalogTlsRecoveryTest {
    @TempDir static Path temporary;
    private static SSLContext serverTls;
    private static SSLContext trustedTls;

    @BeforeAll static void createIsolatedCertificate() throws Exception {
        Path store = temporary.resolve("catalog-test.p12");
        String suffix = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool" + suffix);
        Path output = temporary.resolve("keytool.log");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "catalog-test",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-storetype", "PKCS12", "-keystore",
                store.toString(), "-storepass", "catalog-test-only", "-keypass", "catalog-test-only", "-noprompt")
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("生成隔离 TLS 测试证书超时");
        }
        assertEquals(0, process.exitValue(), () -> "生成测试证书失败：" + readOutput(output));
        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(store)) { keys.load(input, "catalog-test-only".toCharArray()); }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, "catalog-test-only".toCharArray());
        serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keyManagers.getKeyManagers(), null, null);
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("catalog-test", keys.getCertificate("catalog-test"));
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trust);
        trustedTls = SSLContext.getInstance("TLS");
        trustedTls.init(null, trustManagers.getTrustManagers(), null);
    }

    @Test void handshakeDisconnectRetriesThenReadsOneRealHttpsGet() throws Exception {
        try (var client = countedRealClient(trustedTls);
                var server = new TlsCatalogServer(client.attempts, attempt -> attempt == 1)) {
            var result = discover(client, server);
            assertEquals("tls-recovered", result.models().getFirst().modelId());
            assertFalse(result.truncated());
            assertEquals(2, client.attempts.get());
            assertTrue(server.droppedConnections.get() >= 1);
            assertEquals(1, server.httpRequests.get(), "握手中断前不能发送 HTTP GET");
            assertEquals("GET /v1/models HTTP/1.1", server.requestLine.get());
        }
    }

    @Test void repeatedRealHandshakeDisconnectStopsAfterTwoOuterAttempts() throws Exception {
        try (var client = countedRealClient(trustedTls);
                var server = new TlsCatalogServer(client.attempts, attempt -> true)) {
            assertThrows(BusinessException.class, () -> discover(client, server));
            assertEquals(2, client.attempts.get(), "JDK 内部重连不增加生产目录读取的重试预算");
            assertTrue(server.droppedConnections.get() >= 2);
            assertEquals(0, server.httpRequests.get());
        }
    }

    @Test void untrustedRealCertificateIsRejectedWithoutRetryOrHttpGet() throws Exception {
        var defaultTrust = SSLContext.getInstance("TLS");
        defaultTrust.init(null, null, null);
        try (var client = countedRealClient(defaultTrust);
                var server = new TlsCatalogServer(client.attempts, attempt -> false)) {
            var failure = assertThrows(BusinessException.class, () -> discover(client, server));
            assertTrue(failure.getMessage().contains("HTTPS"));
            assertEquals(1, client.attempts.get(), "不信任证书不能被当作暂时断连重试");
            assertEquals(0, server.httpRequests.get(), "证书校验失败后不能发送凭据或请求");
        }
    }

    private static ModelCatalogHttpClient.DiscoveryResult discover(CatalogClient client, TlsCatalogServer server) {
        return new ModelCatalogHttpClient(JsonMapper.builder().build(), client.counted, Duration.ofSeconds(8))
                .discover("https://127.0.0.1:" + server.listener.getLocalPort() + "/v1",
                        "isolated-test-key", "openai-responses");
    }

    private static CatalogClient countedRealClient(SSLContext tls) {
        var actual = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER).build();
        var counted = mock(HttpClient.class);
        var attempts = new AtomicInteger();
        when(counted.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(counted.sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenAnswer(invocation -> {
                    attempts.incrementAndGet();
                    HttpRequest request = invocation.getArgument(0);
                    HttpResponse.BodyHandler<byte[]> handler = invocation.getArgument(1);
                    return actual.sendAsync(request, handler);
                });
        return new CatalogClient(actual, counted, attempts);
    }

    private record CatalogClient(HttpClient actual, HttpClient counted, AtomicInteger attempts) implements AutoCloseable {
        @Override public void close() { actual.close(); }
    }

    private static String readOutput(Path output) {
        try { return Files.readString(output, StandardCharsets.UTF_8); }
        catch (IOException error) { return error.getClass().getSimpleName(); }
    }

    private static final class TlsCatalogServer implements AutoCloseable {
        private final ServerSocket listener;
        private final Thread worker;
        private final AtomicInteger attempts;
        private final IntPredicate shouldDrop;
        private final AtomicInteger droppedConnections = new AtomicInteger();
        private final AtomicInteger httpRequests = new AtomicInteger();
        private final AtomicReference<String> requestLine = new AtomicReference<>();
        private final AtomicReference<Socket> active = new AtomicReference<>();
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private volatile boolean closed;

        TlsCatalogServer(AtomicInteger attempts, IntPredicate shouldDrop) throws IOException {
            this.attempts = attempts;
            this.shouldDrop = shouldDrop;
            listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            listener.setSoTimeout(500);
            worker = new Thread(this::serve, "model-catalog-tls-fixture");
            worker.setDaemon(true);
            worker.start();
        }

        private void serve() {
            while (!closed) {
                try (Socket socket = listener.accept()) {
                    active.set(socket);
                    socket.setSoTimeout(2000);
                    if (shouldDrop.test(attempts.get())) dropHandshake(socket);
                    else serveHttps(socket);
                } catch (SocketTimeoutException ignored) {
                    // 有界 accept 便于测试结束时退出。
                } catch (Throwable failure) {
                    if (!closed) error.compareAndSet(null, failure);
                    return;
                } finally {
                    active.set(null);
                }
            }
        }

        private void dropHandshake(Socket socket) throws IOException {
            // 读完 ClientHello 所在 TLS record 后发送 EOF，避免未读数据导致 TCP RST。
            byte[] header = socket.getInputStream().readNBytes(5);
            if (header.length != 5 || header[0] != 22) throw new IOException("未收到 TLS ClientHello");
            int size = (Byte.toUnsignedInt(header[3]) << 8) | Byte.toUnsignedInt(header[4]);
            if (socket.getInputStream().readNBytes(size).length != size) throw new IOException("TLS record 不完整");
            droppedConnections.incrementAndGet();
            socket.shutdownOutput();
        }

        private void serveHttps(Socket socket) throws IOException {
            try (var tls = (SSLSocket) serverTls.getSocketFactory().createSocket(socket, "localhost", socket.getPort(), true)) {
                tls.setUseClientMode(false);
                try { tls.startHandshake(); }
                catch (SSLException rejectedCertificate) { return; }
                var reader = new BufferedReader(new InputStreamReader(tls.getInputStream(), StandardCharsets.US_ASCII));
                requestLine.set(reader.readLine());
                for (String line; (line = reader.readLine()) != null && !line.isEmpty();) { }
                httpRequests.incrementAndGet();
                byte[] body = "{\"data\":[{\"id\":\"tls-recovered\"}]}".getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                        + body.length + "\r\nConnection: close\r\n\r\n";
                tls.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
                tls.getOutputStream().write(body);
                tls.getOutputStream().flush();
            }
        }

        @Override public void close() throws Exception {
            closed = true;
            listener.close();
            Socket socket = active.get();
            if (socket != null) socket.close();
            worker.join(2000);
            assertFalse(worker.isAlive(), "TLS fixture 线程应及时结束");
            if (error.get() != null) throw new AssertionError("TLS fixture 失败", error.get());
        }
    }
}
