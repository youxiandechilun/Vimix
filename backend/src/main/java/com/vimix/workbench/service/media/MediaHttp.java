package com.vimix.workbench.service.media;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 媒体供应商共用的 HTTP 细节：密钥解析、提交语义（4xx 明确失败、5xx／网络中断默认结果未知）、受限下载与按方案时长截取。
 * 各适配只负责自己的请求／响应形状。
 */
final class MediaHttp {

    private static final Logger log = LoggerFactory.getLogger(MediaHttp.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(180);
    private static final long MAX_DOWNLOAD = 1024L * 1024 * 1024;

    /** 查询结果：status 为 HTTP 状态码，-1 表示网络异常（调用方按暂时性错误继续查询）。 */
    record Reply(int status, JsonNode body) {
    }

    /** 保留下载状态，适配器可只针对文档允许的不存在端点使用结果 URL。 */
    static final class DownloadException extends IOException {
        private final int statusCode;

        DownloadException(int statusCode) {
            super("HTTP " + statusCode);
            this.statusCode = statusCode;
        }

        int statusCode() { return statusCode; }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .proxy(new EnvironmentProxy(System.getenv())).followRedirects(HttpClient.Redirect.NEVER).build();
    private final JsonMapper json;
    private final SecretResolver secrets;
    private final VimixProperties properties;

    MediaHttp(JsonMapper json, SecretResolver secrets, VimixProperties properties) {
        this.json = json;
        this.secrets = secrets;
        this.properties = properties;
    }

    /** 提交：4xx（参数、额度、审核拒绝）明确失败不扣费；网络中断或 5xx 结果未知，不重试以免重复扣费。 */
    JsonNode post(ModelRow model, String path, Object body) {
        HttpRequest request;
        try {
            request = request(model, path).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("请求构造失败：" + ex.getMessage());
        }
        return submit(request);
    }

    /** multipart/form-data 提交（如 OpenAI 图片编辑）；files 的值为本地受控文件，语义同 {@link #post}。 */
    /** files 允许同名字段重复（如多张 image[]），按列表顺序写入。 */
    JsonNode postMultipart(ModelRow model, String path, Map<String, String> fields, List<Map.Entry<String, Path>> files) {
        String boundary = "vimix" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            for (Map.Entry<String, String> e : fields.entrySet()) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n"
                        + e.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            for (Map.Entry<String, Path> e : files) {
                Path file = e.getValue();
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + e.getKey() + "\"; filename=\""
                        + file.getFileName() + "\"\r\nContent-Type: " + mime(file) + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(Files.readAllBytes(file));
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("读取输入素材失败");
        }
        HttpRequest request = request(model, path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        return submit(request);
    }

    Reply get(ModelRow model, String path) throws InterruptedException {
        try {
            HttpResponse<String> response = http.send(request(model, path).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Reply(response.statusCode(), parse(response.body()));
        } catch (IOException ex) {
            log.warn("媒体任务查询网络异常 {}：{}", path, ex.getMessage());
            return new Reply(-1, json.createObjectNode());
        }
    }

    private JsonNode submit(HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UnknownResultException("提交时网络中断，无法确认供应商是否已受理：" + ex.getMessage(), null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UnknownResultException("提交被中断，无法确认供应商是否已受理", null);
        }
        JsonNode parsed = parse(response.body());
        int code = response.statusCode();
        if (code >= 500) {
            throw new MediaSubmissionException(code, parsed);
        }
        if (code >= 400) {
            throw new IllegalStateException("供应商拒绝请求（HTTP " + code + "）：" + errorText(parsed, code));
        }
        if (code < 200 || code >= 300) {
            throw new UnknownResultException("供应商返回非成功状态（HTTP " + code + "），需核对是否受理，不能重新提交", null);
        }
        return parsed;
    }

    private JsonNode parse(String body) {
        try {
            JsonNode parsed = json.readTree(body);
            return parsed == null ? json.createObjectNode() : parsed;
        } catch (RuntimeException ex) {
            return json.createObjectNode();
        }
    }

    private HttpRequest.Builder request(ModelRow model, String path) {
        var credentials = secrets.forModel(model);
        String base = credentials.baseUrl() == null ? "" : credentials.baseUrl().replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(REQUEST_TIMEOUT).header("Authorization", "Bearer " + credentials.apiKey());
    }

    String baseUrl(ModelRow model) { return model.connectionId() == null ? model.baseUrl() : secrets.forModel(model).baseUrl(); }

    /** 下载结果；authModel 非空时附带该模型密钥（供应商结果需鉴权下载时）。 */
    void download(String url, Path target, ModelRow authModel) throws IOException {
        URI uri;
        try { uri = URI.create(url); }
        catch (IllegalArgumentException ex) { throw new IOException("下载地址无效"); }
        String authorization = null;
        if (authModel != null) {
            var credentials = secrets.forModel(authModel);
            if (!sameOrigin(uri, URI.create(credentials.baseUrl()))) throw new IOException("鉴权下载地址不属于模型 API 入口");
            authorization = "Bearer " + credentials.apiKey();
        }
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            for (int redirects = 0; redirects <= 5; redirects++) {
                if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                    throw new IOException("下载地址协议无效");
                }
                HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5)).GET();
                if (authorization != null) builder.header("Authorization", authorization);
                HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                if (List.of(301, 302, 303, 307, 308).contains(response.statusCode())) {
                    response.body().close();
                    String location = response.headers().firstValue("Location").orElse("");
                    if (location.isBlank() || redirects == 5) throw new IOException("下载重定向无效或过多");
                    URI next;
                    try { next = uri.resolve(location); }
                    catch (IllegalArgumentException ex) { throw new IOException("下载重定向地址无效"); }
                    if ("https".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
                        throw new IOException("下载重定向不允许从 HTTPS 降级");
                    }
                    // 跨协议、主机或端口后不再发送密钥，即使后续又跳回 API 入口。
                    if (!sameOrigin(uri, next)) authorization = null;
                    uri = next;
                    continue;
                }
                if (response.statusCode() != 200) {
                    response.body().close();
                    throw new DownloadException(response.statusCode());
                }
                try (InputStream in = response.body()) {
                    long copied = Files.copy(new LimitedInputStream(in, MAX_DOWNLOAD), part, StandardCopyOption.REPLACE_EXISTING);
                    if (copied == 0) throw new IOException("下载内容为空");
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("下载被中断");
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static boolean sameOrigin(URI left, URI right) {
        return left.getScheme() != null && left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost() != null && left.getHost().equalsIgnoreCase(right.getHost()) && port(left) == port(right);
    }

    private static int port(URI uri) { return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80; }

    /** 供应商按固定档位生成；超过方案时长 0.3 秒以上时重编码截取到方案时长，失败则保留原片。 */
    Path trimToPlan(Path file, int durationMs) {
        if (durationMs <= 0) {
            return file;
        }
        Path out = file.resolveSibling(file.getFileName().toString().replace(".mp4", "-cut.mp4"));
        List<String> cmd = List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", file.toString(),
                "-t", String.format(Locale.ROOT, "%.2f", durationMs / 1000.0), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
                "-movflags", "+faststart", out.toString());
        try {
            Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            if (process.waitFor(180, TimeUnit.SECONDS) && process.exitValue() == 0 && Files.size(out) > 0) {
                return out;
            }
        } catch (IOException ex) {
            log.warn("截取视频失败，保留原片：{}", ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return file;
    }

    static String dataUri(Path image) {
        try {
            return "data:" + mime(image) + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(image));
        } catch (IOException ex) {
            throw new IllegalStateException("读取输入图片失败");
        }
    }

    static String mime(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".png") ? "image/png" : name.endsWith(".webp") ? "image/webp"
                : name.endsWith(".mp4") ? "video/mp4" : "image/jpeg";
    }

    static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? "" : v.asString();
    }

    static String errorText(JsonNode body, int status) {
        JsonNode error = body == null ? null : body.path("error");
        String message = error == null ? "" : error.isString() ? error.asString() : text(error, "message");
        String code = error == null || error.isString() ? "" : text(error, "code");
        String out = (code.isBlank() ? "" : code + " ") + message;
        return out.isBlank() ? (status > 0 ? "HTTP " + status : "无错误详情") : out.substring(0, Math.min(out.length(), 240));
    }

    /**
     * 与 curl／Python 相同读取 HTTPS_PROXY／HTTP_PROXY 与 NO_PROXY（大小写均可）；未设置时直连。
     * 供应商结果常放在另一域名，本机经代理上网时 Java 默认不走代理会导致下载超时。回环地址始终直连。
     */
    static final class EnvironmentProxy extends ProxySelector {
        private final Proxy https;
        private final Proxy http;
        private final List<String> bypass;

        EnvironmentProxy(Map<String, String> env) {
            this.https = parse(first(env, "HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy"));
            this.http = parse(first(env, "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"));
            String no = first(env, "NO_PROXY", "no_proxy");
            this.bypass = no == null ? List.of() : Arrays.stream(no.split(",")).map(s -> s.strip().toLowerCase(Locale.ROOT))
                    .filter(s -> !s.isEmpty()).toList();
        }

        @Override
        public List<Proxy> select(URI uri) {
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            Proxy proxy = "https".equalsIgnoreCase(uri.getScheme()) ? https : http;
            if (proxy == null || bypassed(host)) {
                return List.of(Proxy.NO_PROXY);
            }
            return List.of(proxy);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress address, IOException ex) {
            log.warn("代理连接失败 {}：{}", uri.getHost(), ex.getMessage());
        }

        private boolean bypassed(String host) {
            if (host.equals("localhost") || host.startsWith("127.") || host.equals("::1") || host.equals("[::1]")) {
                return true;
            }
            for (String rule : bypass) {
                if (rule.equals("*") || host.equals(rule)) {
                    return true;
                }
                String suffix = rule.startsWith("*.") ? rule.substring(1) : rule.startsWith(".") ? rule : "." + rule;
                if (host.endsWith(suffix)) {
                    return true;
                }
            }
            return false;
        }

        private static String first(Map<String, String> env, String... names) {
            for (String name : names) {
                String v = env.get(name);
                if (v != null && !v.isBlank()) {
                    return v.strip();
                }
            }
            return null;
        }

        private static Proxy parse(String value) {
            if (value == null) {
                return null;
            }
            try {
                URI uri = URI.create(value.contains("://") ? value : "http://" + value);
                if (uri.getHost() == null || !uri.getScheme().startsWith("http")) {
                    return null;
                }
                int port = uri.getPort() > 0 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80;
                return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(uri.getHost(), port));
            } catch (IllegalArgumentException ex) {
                log.warn("忽略无法解析的代理设置");
                return null;
            }
        }
    }

    /** 下载大小上限，防止异常响应占满磁盘。 */
    private static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long left;

        LimitedInputStream(InputStream in, long limit) {
            this.in = in;
            this.left = limit;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) {
                throw new IOException("下载文件超过上限");
            }
            int b = in.read();
            if (b >= 0) {
                left--;
            }
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            if (left <= 0) {
                throw new IOException("下载文件超过上限");
            }
            int n = in.read(buf, off, (int) Math.min(len, left));
            if (n > 0) {
                left -= n;
            }
            return n;
        }
    }
}
