package com.vimix.workbench.service.media;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.InetAddress;
import java.net.NetworkInterface;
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
import java.time.Duration;
import java.util.Arrays;
import java.util.ArrayList;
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
 * 媒体供应商共用的 HTTP 细节：密钥解析、提交语义（明确拒绝与受理未知分开）、受限下载与按方案时长截取。
 * 各适配只负责自己的请求／响应形状。
 */
final class MediaHttp {

    private static final Logger log = LoggerFactory.getLogger(MediaHttp.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(180);
    private static final int IMAGE_ADMISSION_ATTEMPTS = 3;
    private static final Duration IMAGE_ADMISSION_RETRY_WINDOW = Duration.ofMinutes(1);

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

    private final HttpClient http = networkClient(System.getenv());
    private final JsonMapper json;
    private final SecretResolver secrets;
    private final VimixProperties properties;
    private final MediaDownload downloads;

    MediaHttp(JsonMapper json, SecretResolver secrets, VimixProperties properties) {
        this.json = json;
        this.secrets = secrets;
        this.properties = properties;
        this.downloads = new MediaDownload(http, secrets, Duration.ofMinutes(3));
    }

    /** 显式绑定本机出口地址时强制直连。不能仅靠清除代理变量宣称绕过系统TUN。 */
    static HttpClient networkClient(Map<String,String> env) {
        var builder=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER);
        String bind=env.getOrDefault("VIMIX_MEDIA_DIRECT_BIND", "").strip();
        if (bind.isEmpty()) return builder.proxy(new EnvironmentProxy(env)).build();
        if (!bind.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))
            throw new IllegalStateException("媒体直连出口必须是本机网卡的IPv4地址");
        try {
            var address=InetAddress.getByName(bind);
            var nic=NetworkInterface.getByInetAddress(address);
            if (nic==null || !nic.isUp()) throw new IOException("出口网卡未连接");
            return new DirectCurlClient(bind,env);
        } catch (IOException ex) {
            throw new IllegalStateException("媒体直连出口不可用，不会回退到代理或其他网卡",ex);
        }
    }

    /** 参数/额度/审核拒绝不重交；仅明确未受理的图片账号容量503有限重试，其余429、网络中断与未知5xx保留待核实。 */
    JsonNode post(ModelRow model, String path, Object body) {
        HttpRequest request;
        try {
            request = request(model, path).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("请求构造失败：" + ex.getMessage());
        }
        return submit(request, model.protocol(), -1);
    }

    /** multipart 按列表顺序流式读取受控文件，支持同名 image[]；临时压缩图保留至提交结束。 */
    JsonNode postMultipart(ModelRow model, String path, Map<String, String> fields, List<Map.Entry<String, Path>> files) {
        return postMultipart(model, path, fields, files, true);
    }

    JsonNode postMultipart(ModelRow model, String path, Map<String, String> fields, List<Map.Entry<String, Path>> files,
            boolean compactImages) {
        String boundary = "vimix" + UUID.randomUUID().toString().replace("-", "");
        var parts = new ArrayList<HttpRequest.BodyPublisher>();
        var temporary = new ArrayList<Path>();
        try {
            boolean promptLast = http instanceof DirectCurlClient && "openai-image".equals(model.protocol())
                    && "/images/edits".equals(path) && !files.isEmpty() && fields.get("prompt") != null
                    && !fields.get("prompt").isBlank();
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (!promptLast || !"prompt".equals(e.getKey()))
                    parts.add(HttpRequest.BodyPublishers.ofString(multipartFieldHeader(boundary, e.getKey())
                            + e.getValue() + "\r\n", StandardCharsets.UTF_8));
            }
            for (Map.Entry<String, Path> e : files) {
                Path original=e.getValue(),file=compactImages ? MediaUploadImage.compact(original) : original;
                if (!file.equals(original)) temporary.add(file);
                parts.add(HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                        + e.getKey() + "\"; filename=\"" + file.getFileName() + "\"\r\nContent-Type: " + mime(file) + "\r\n\r\n",
                        StandardCharsets.UTF_8));
                parts.add(HttpRequest.BodyPublishers.ofFile(file));
                parts.add(HttpRequest.BodyPublishers.ofString("\r\n", StandardCharsets.UTF_8));
            }
            long requiredPromptStart = -1;
            if (promptLast) {
                // A native transport can prove the required edit prompt never reached the gateway.
                String header = multipartFieldHeader(boundary, "prompt");
                requiredPromptStart = parts.stream().mapToLong(HttpRequest.BodyPublisher::contentLength).sum()
                        + header.getBytes(StandardCharsets.UTF_8).length;
                parts.add(HttpRequest.BodyPublishers.ofString(header + fields.get("prompt") + "\r\n", StandardCharsets.UTF_8));
            }
            parts.add(HttpRequest.BodyPublishers.ofString("--" + boundary + "--\r\n", StandardCharsets.UTF_8));
            HttpRequest request = request(model, path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.concat(parts.toArray(HttpRequest.BodyPublisher[]::new))).build();
            return submit(request, model.protocol(), requiredPromptStart);
        } catch (IOException ex) {
            throw new IllegalStateException("读取输入素材失败");
        } finally {
            for (Path file : temporary) {
                try { Files.deleteIfExists(file); }
                catch (IOException ex) { log.warn("输入素材临时副本清理失败 type={}", ex.getClass().getSimpleName()); }
            }
        }
    }

    private static String multipartFieldHeader(String boundary, String name) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n";
    }

    Reply get(ModelRow model, String path) throws InterruptedException {
        try {
            HttpResponse<String> response = http.send(request(model, path).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            log.info("媒体查询响应 model={} protocol={} http={}",model.id(),model.protocol(),response.statusCode());
            return new Reply(response.statusCode(), parse(response.body()));
        } catch (IOException ex) {
            log.warn("媒体任务查询网络异常 {}：{}", path, ex.getMessage());
            return new Reply(-1, json.createObjectNode());
        }
    }

    private JsonNode submit(HttpRequest request, String protocol, long requiredPromptStart) {
        long retryDeadline = System.nanoTime() + IMAGE_ADMISSION_RETRY_WINDOW.toNanos();
        for (int attempt = 1; ; attempt++) {
            try { return submitOnce(request, protocol, requiredPromptStart); }
            catch (MediaAdapter.RejectedException rejected) {
                if (!MediaResponses.IMAGE_ADMISSION_UNAVAILABLE.equals(rejected.errorCode()) || !rejected.retryable()) throw rejected;
                long pauseMillis = attempt * 1000L;
                if (attempt >= IMAGE_ADMISSION_ATTEMPTS || System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(pauseMillis) >= retryDeadline)
                    throw imageAdmissionStopped(rejected, "上游暂时没有可用生成账号，有限重试后仍未受理；本单位未交付、未扣生成积分");
                log.info("图片上游明确未受理，按原生成单位有限重试 protocol={} nextAttempt={} maxAttempts={}",
                        protocol, attempt + 1, IMAGE_ADMISSION_ATTEMPTS);
                try { Thread.sleep(pauseMillis); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw imageAdmissionStopped(rejected, "已停止等待重试，此前图片请求明确未受理；本单位未交付、未扣生成积分");
                }
            }
        }
    }

    private static MediaAdapter.RejectedException imageAdmissionStopped(MediaAdapter.RejectedException source, String message) {
        return new MediaAdapter.RejectedException(MediaResponses.IMAGE_ADMISSION_UNAVAILABLE, message, false, source.submissionEvidence());
    }

    /** Retries are confined to submit() and cannot create another task, unit, or billing authorization. */
    private JsonNode submitOnce(HttpRequest request, String protocol, long requiredPromptStart) {
        HttpResponse<String> response;
        try {
            var handler = HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8);
            response = requiredPromptStart > 0 && http instanceof DirectCurlClient direct
                    ? direct.sendImageEdit(request, handler, requiredPromptStart) : http.send(request, handler);
        } catch (IOException ex) {
            throw new UnknownResultException("提交时网络中断，无法确认供应商是否已受理：" + ex.getMessage(), null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UnknownResultException("提交被中断，无法确认供应商是否已受理", null);
        }
        JsonNode parsed = parse(response.body());
        var evidence=new MediaAdapter.SubmissionEvidence(response.statusCode(),response.body(),response.headers().firstValue("Retry-After").orElse(null));
        try { MediaResponses.checkSubmission(protocol, response.statusCode(), parsed); }
        catch (UnknownResultException unknown) {
            // 保留原429/Retry-After/正文供核实；不能按“兼容协议”推断中转站允许重POST。
            throw new MediaSubmissionException(response.statusCode(),parsed,evidence,unknown);
        } catch (MediaAdapter.RejectedException rejected) {
            throw new MediaAdapter.RejectedException(rejected.errorCode(),rejected.getMessage(),rejected.retryable(),evidence);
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
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(REQUEST_TIMEOUT)
                .header("User-Agent", MediaDownload.CLIENT_USER_AGENT).header("Accept", "application/json")
                .header("Authorization", "Bearer " + credentials.apiKey());
    }

    String baseUrl(ModelRow model) { return model.connectionId() == null ? model.baseUrl() : secrets.forModel(model).baseUrl(); }

    /** 下载结果；authModel 非空时附带该模型密钥（供应商结果需鉴权下载时）。 */
    void download(String url, Path target, ModelRow authModel) throws IOException {
        downloads.download(url, target, authModel, 1);
    }

    void download(String url, Path target, ModelRow authModel, Duration budget) throws IOException {
        downloads.download(url, target, authModel, 1, budget);
    }

    /** 同步图片只能重读已返回的 URL；三个 GET 尝试共用三分钟整体预算。 */
    void downloadImage(String url, Path target) throws IOException { downloads.download(url, target, null, 3); }

    /** 供应商按固定档位生成；超过方案时长 0.3 秒以上时重编码截取到方案时长，失败则保留原片。 */
    Path trimToPlan(Path file, int durationMs) {
        if (durationMs <= 0) {
            return file;
        }
        Path out = file.resolveSibling(file.getFileName().toString().replace(".mp4", "-cut.mp4"));
        List<String> cmd = List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", file.toString(),
                "-t", String.format(Locale.ROOT, "%.2f", durationMs / 1000.0), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
                "-movflags", "+faststart", out.toString());
        Process process = null;
        try {
            process = new ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (process.waitFor(180, TimeUnit.SECONDS) && process.exitValue() == 0 && Files.size(out) > 0) {
                return out;
            }
        } catch (IOException ex) {
            log.warn("截取视频失败，保留原片：{}", ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
        return file;
    }

    static String dataUri(Path image) {
        Path encoded=image;
        try {
            encoded=MediaUploadImage.compact(image,256*1024);
            return encodeDataUri(encoded);
        } catch (IOException ex) {
            throw new IllegalStateException("读取输入图片失败");
        } finally {
            if(!encoded.equals(image))try{Files.deleteIfExists(encoded);}catch(IOException ignored){}
        }
    }

    static String originalDataUri(Path image) {
        try {
            return encodeDataUri(image);
        } catch (IOException ex) {
            throw new IllegalStateException("读取输入图片失败", ex);
        }
    }

    private static String encodeDataUri(Path image) throws IOException {
        return "data:" + mime(image) + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(image));
    }

    static String mime(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".png") ? "image/png" : name.endsWith(".webp") ? "image/webp"
                : name.endsWith(".mp4") ? "video/mp4" : "image/jpeg";
    }

    static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || !v.isString() ? "" : v.asString();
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

}
