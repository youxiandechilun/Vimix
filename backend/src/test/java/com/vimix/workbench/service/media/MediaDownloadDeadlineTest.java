package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 真实 HTTP 响应头后的阻塞、共享预算和取消清理，不使用生产三分钟等待。 */
class MediaDownloadDeadlineTest {
    @TempDir Path dir;
    private HttpServer server;
    private String base;
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch firstByte = new CountDownLatch(1);
    private final AtomicInteger reads = new AtomicInteger();

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stall", this::stall);
        server.createContext("/retry", exchange -> {
            int attempt = reads.incrementAndGet();
            if (attempt == 1) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            } else stall(exchange);
        });
        server.createContext("/oversized", exchange -> {
            exchange.sendResponseHeaders(200, 1024L * 1024 * 1024 + 1);
            exchange.getResponseBody().write(1);
            exchange.close();
        });
        server.createContext("/ok", exchange -> {
            byte[] body = {1, 2, 3, 4};
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach void stop() {
        release.countDown();
        server.stop(0);
    }

    @Test void responseBodyStallHonorsOverallDeadlineAndClosesTemporaryFile() throws Exception {
        Path target = dir.resolve("video.mp4");
        byte[] existing = {9, 8, 7};
        Files.write(target, existing);
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> downloader(Duration.ofMillis(600)).download(base + "/stall", target, null, 1));
        assertTrue(firstByte.await(300, TimeUnit.MILLISECONDS), "已经收到响应头和第一字节后才超时");
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 2000);
        assertArrayEquals(existing, Files.readAllBytes(target), "未完成的下载不能覆盖已有结果");
        assertFalse(Files.exists(dir.resolve("video.mp4.part")), "超时须取消订阅并同步关闭临时文件");
    }

    @Test void allReadAttemptsShareOneDeadlineInsteadOfResettingPerRetry() throws Exception {
        Path target = dir.resolve("retry.png");
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> downloader(Duration.ofMillis(700)).download(base + "/retry", target, null, 3));
        assertEquals(2, reads.get(), "首次503后第二次读取停滞，预算耗尽不能再开第三次");
        assertTrue(firstByte.await(300, TimeUnit.MILLISECONDS));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 2000);
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(dir.resolve("retry.png.part")));
    }

    @Test void advertisedOverOneGiBLimitIsRejectedWithoutAllocatingHugeResult() {
        Path target = dir.resolve("oversized.mp4");
        assertThrows(IOException.class, () -> downloader(Duration.ofSeconds(2)).download(base + "/oversized", target, null, 3));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(dir.resolve("oversized.mp4.part")));
    }

    @Test void boundedSubscriberCompletesNormallyWithoutLeavingPartFile() throws Exception {
        Path target = dir.resolve("ok.bin");
        downloader(Duration.ofSeconds(2)).download(base + "/ok", target, null, 1);
        assertArrayEquals(new byte[] {1, 2, 3, 4}, Files.readAllBytes(target));
        assertFalse(Files.exists(dir.resolve("ok.bin.part")));
    }

    private void stall(HttpExchange exchange) throws IOException {
        exchange.sendResponseHeaders(200, 1024);
        exchange.getResponseBody().write(1);
        exchange.getResponseBody().flush();
        firstByte.countDown();
        try { release.await(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        finally { exchange.close(); }
    }

    private MediaDownload downloader(Duration timeout) {
        var props = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        return new MediaDownload(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(), new SecretResolver(props), timeout);
    }
}
