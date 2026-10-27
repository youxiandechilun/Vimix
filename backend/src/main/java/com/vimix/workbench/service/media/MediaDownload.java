package com.vimix.workbench.service.media;

import com.vimix.common.config.SecretResolver;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

/** GET 下载的重定向、大小与整体时限；响应头后停滞也会取消订阅并关闭文件，不占用无限读取线程。 */
final class MediaDownload {
    static final String CLIENT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final long MAX_DOWNLOAD = 1024L * 1024 * 1024;
    private final HttpClient http;
    private final SecretResolver secrets;
    private final Duration timeout;

    MediaDownload(HttpClient http, SecretResolver secrets, Duration timeout) {
        this.http = http;
        this.secrets = secrets;
        this.timeout = timeout;
    }

    void download(String url, Path target, ModelRow authModel, int attempts) throws IOException {
        download(url, target, authModel, attempts, timeout);
    }

    /** 多个已交付结果入口可以共享调用方预算，不让首个故障入口独占整个下载窗口。 */
    void download(String url, Path target, ModelRow authModel, int attempts, Duration budget) throws IOException {
        long allowed = Math.min(timeout.toNanos(), budget.toNanos());
        if (allowed <= 0) throw new DeadlineException();
        long deadline = System.nanoTime() + allowed;
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    transfer(url, part, target, authModel, deadline);
                    return;
                } catch (IOException ex) {
                    if (attempt >= attempts || !retryable(ex) || System.nanoTime() >= deadline) throw ex;
                    try {
                        TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(200L * attempt), remaining(deadline)));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("媒体下载被中断");
                    }
                }
            }
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private void transfer(String url, Path part, Path target, ModelRow authModel, long deadline) throws IOException {
        URI uri;
        try { uri = URI.create(url); }
        catch (IllegalArgumentException ex) { throw new InvalidDownloadException("下载地址无效"); }
        String authorization = null;
        if (authModel != null) {
            var credentials = secrets.forModel(authModel);
            if (!sameOrigin(uri, URI.create(credentials.baseUrl()))) throw new InvalidDownloadException("鉴权下载地址不属于模型 API 入口");
            authorization = "Bearer " + credentials.apiKey();
        }
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new InvalidDownloadException("下载地址协议无效");
            }
            // 部分媒体 CDN 拒绝 Java/Python 默认客户端标识；采用普通浏览器兼容头，不增加 Cookie 或跨域凭据。
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(remaining(deadline)))
                    .header("User-Agent", CLIENT_USER_AGENT)
                    .header("Accept", "video/*, image/*;q=0.9, */*;q=0.8").GET();
            if (authorization != null) request.header("Authorization", authorization);
            HttpResponse<Path> response = receive(request.build(), part, deadline);
            if (List.of(301, 302, 303, 307, 308).contains(response.statusCode())) {
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isBlank() || redirects == 5) throw new InvalidDownloadException("下载重定向无效或过多");
                URI next;
                try { next = uri.resolve(location); }
                catch (IllegalArgumentException ex) { throw new InvalidDownloadException("下载重定向地址无效"); }
                if ("https".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
                    throw new InvalidDownloadException("下载重定向不允许从 HTTPS 降级");
                }
                if (!sameOrigin(uri, next)) authorization = null;
                uri = next;
                continue;
            }
            if (response.statusCode() != 200) throw new MediaHttp.DownloadException(response.statusCode());
            if (Files.size(part) == 0) throw new IOException("下载内容为空");
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
    }

    private HttpResponse<Path> receive(HttpRequest request, Path part, long deadline) throws IOException {
        AtomicReference<LimitedFileSubscriber> current = new AtomicReference<>();
        Object gate = new Object();
        AtomicBoolean closed = new AtomicBoolean();
        var future = http.sendAsync(request, info -> {
            synchronized (gate) {
                try {
                    if (closed.get()) throw new IOException("媒体下载已结束");
                    if (info.headers().firstValueAsLong("Content-Length").orElse(-1) > MAX_DOWNLOAD) {
                        throw new InvalidDownloadException("下载文件超过上限");
                    }
                    LimitedFileSubscriber subscriber = new LimitedFileSubscriber(part);
                    current.set(subscriber);
                    return subscriber;
                } catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
        });
        try {
            return future.get(remaining(deadline), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            throw new DeadlineException();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("媒体下载被中断");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof UncheckedIOException io) throw io.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException("媒体下载未完成", cause);
        } finally {
            // 不只取消等待：直接关闭订阅输出并取消网络读取，避免 .part 仍被后台写入。
            synchronized (gate) {
                closed.set(true);
                LimitedFileSubscriber subscriber = current.get();
                if (subscriber != null) subscriber.abort(new IOException("媒体下载已结束"));
            }
            future.cancel(true);
        }
    }

    private static long remaining(long deadline) throws DeadlineException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new DeadlineException();
        return remaining;
    }

    private static boolean retryable(IOException ex) {
        if (ex instanceof InterruptedIOException || ex instanceof InvalidDownloadException || ex instanceof DeadlineException) return false;
        return !(ex instanceof MediaHttp.DownloadException http) || MediaResponses.transientStatus(http.statusCode());
    }

    private static boolean sameOrigin(URI left, URI right) {
        return left.getScheme() != null && left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost() != null && left.getHost().equalsIgnoreCase(right.getHost()) && port(left) == port(right);
    }

    private static int port(URI uri) { return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80; }

    private static final class DeadlineException extends IOException {
        DeadlineException() { super("媒体下载超过整体时限，将按原任务重试"); }
    }

    static final class InvalidDownloadException extends IOException {
        InvalidDownloadException(String message) { super(message); }
    }

    /** 每次只申请下一批数据；取消或超时会同步关闭文件，不启动额外阻塞读取线程。 */
    private static final class LimitedFileSubscriber implements HttpResponse.BodySubscriber<Path> {
        private final Path path;
        private final FileChannel file;
        private final CompletableFuture<Path> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        private long copied;
        private boolean finished;

        LimitedFileSubscriber(Path path) throws IOException {
            this.path = path;
            file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        }

        @Override public CompletionStage<Path> getBody() { return result; }

        @Override public synchronized void onSubscribe(Flow.Subscription next) {
            if (finished || subscription != null) { next.cancel(); return; }
            subscription = next;
            next.request(1);
        }

        @Override public synchronized void onNext(List<ByteBuffer> buffers) {
            if (finished) return;
            try {
                for (ByteBuffer buffer : buffers) {
                    copied += buffer.remaining();
                    if (copied > MAX_DOWNLOAD) throw new InvalidDownloadException("下载文件超过上限");
                    while (buffer.hasRemaining()) file.write(buffer);
                }
                subscription.request(1);
            } catch (IOException ex) { abort(ex); }
        }

        @Override public synchronized void onComplete() {
            if (finished) return;
            try { file.close(); finished = true; result.complete(path); }
            catch (IOException ex) { abort(ex); }
        }

        @Override public void onError(Throwable failure) { abort(failure); }

        synchronized void abort(Throwable failure) {
            if (finished) return;
            finished = true;
            if (subscription != null) subscription.cancel();
            try { file.close(); } catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
            result.completeExceptionally(failure);
        }
    }
}
