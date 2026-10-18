package com.vimix.workbench.service.media;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 火山方舟（Volcengine Ark）图片／视频适配：
 * <ul>
 * <li>协议 ark-image：POST {baseUrl}/images/generations（Seedream 文生图／图生图，同步返回）。</li>
 * <li>协议 ark-video：POST {baseUrl}/contents/generations/tasks 提交，GET …/tasks/{id} 查询（Seedance 文生／首帧图生视频）。</li>
 * </ul>
 * 密钥从模型配置的环境变量名解析；结果下载到受控工作目录。供应商视频按 5／10 秒档生成，下载后按方案时长截取。
 * 供应商自带标识原样保留，平台不添加水印。网络中断等无法确认是否已受理的情况抛 UnknownResultException，不重复提交。
 */
@Component
public class ArkMediaAdapter implements MediaAdapter {

    private static final Logger log = LoggerFactory.getLogger(ArkMediaAdapter.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(180);
    private static final long MAX_DOWNLOAD = 1024L * 1024 * 1024;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final JsonMapper json;
    private final SecretResolver secrets;
    private final VimixProperties properties;

    public ArkMediaAdapter(JsonMapper json, SecretResolver secrets, VimixProperties properties) {
        this.json = json;
        this.secrets = secrets;
        this.properties = properties;
    }

    @Override
    public boolean supports(ModelRow model) {
        return !model.isDev() && List.of("ark-image", "ark-video").contains(model.protocol());
    }

    @Override
    public Submission submit(Input input) {
        return input.kind() == Kind.IMAGE ? submitImage(input) : submitVideo(input);
    }

    @Override
    public Poll poll(Input input, String providerTaskId) {
        HttpRequest request = request(input.model(), "/contents/generations/tasks/" + providerTaskId).GET().build();
        JsonNode body;
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 404) {
                return new Poll("UNKNOWN", null, "供应商未找到该任务（" + providerTaskId + "），需人工核实");
            }
            if (response.statusCode() >= 500 || response.statusCode() == 429) {
                return new Poll("RUNNING", null, null); // 暂时性错误：继续按原任务查询
            }
            body = json.readTree(response.body());
            if (response.statusCode() >= 400) {
                return new Poll("UNKNOWN", null, "查询失败：" + errorText(body, response.statusCode()));
            }
        } catch (IOException ex) {
            log.warn("方舟任务查询网络异常 {}：{}", providerTaskId, ex.getMessage());
            return new Poll("RUNNING", null, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Poll("UNKNOWN", null, "查询被中断");
        }
        String status = text(body, "status").toLowerCase(Locale.ROOT);
        switch (status) {
            case "queued", "running" -> {
                return new Poll("RUNNING", null, null);
            }
            case "succeeded" -> {
                String url = text(body.path("content"), "video_url");
                if (url.isBlank()) {
                    return new Poll("UNKNOWN", null, "任务成功但未返回视频地址");
                }
                Path file = input.workDir().resolve("ark-" + providerTaskId + ".mp4");
                try {
                    download(url, file);
                    return new Poll("SUCCEEDED", trimToPlan(file, input.durationMs()), null);
                } catch (IOException ex) {
                    // 远端已成功：下载失败不能当作未交付，保留待核实（可按原任务再次下载）
                    return new Poll("UNKNOWN", null, "结果下载失败：" + ex.getMessage());
                }
            }
            case "failed", "cancelled", "expired" -> {
                return new Poll("FAILED", null, "供应商任务" + status + "：" + errorText(body, 0));
            }
            default -> {
                return new Poll("UNKNOWN", null, "未知任务状态：" + status);
            }
        }
    }

    private Submission submitImage(Input input) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", input.model().modelId());
        body.put("prompt", input.prompt());
        body.put("size", imageSize(input.model(), input.aspectRatio()));
        body.put("response_format", "url");
        if (input.inputImage() != null) {
            body.put("image", dataUri(input.inputImage()));
        }
        JsonNode result = post(input.model(), "/images/generations", body, true);
        JsonNode first = result.path("data").path(0);
        String url = text(first, "url");
        Path file = input.workDir().resolve("ark-" + UUID.randomUUID().toString().substring(0, 8) + ".png");
        try {
            if (!url.isBlank()) {
                download(url, file);
            } else if (!text(first, "b64_json").isBlank()) {
                Files.write(file, Base64.getDecoder().decode(text(first, "b64_json")));
            } else {
                throw new IllegalStateException("供应商未返回图片：" + errorText(result, 0));
            }
        } catch (IOException ex) {
            // 图片接口同步扣费：已返回成功但下载失败时按未知处理，避免重复生成
            throw new UnknownResultException("图片已生成但下载失败：" + ex.getMessage(), null);
        }
        return new Submission(text(result, "id").isBlank() ? null : text(result, "id"), file);
    }

    private Submission submitVideo(Input input) {
        int seconds = Math.max(1, (int) Math.ceil(input.durationMs() / 1000.0));
        Integer max = input.model().maxDurationSeconds();
        int tier = seconds <= 5 ? 5 : 10;
        if (max != null && tier > max) {
            tier = max;
        }
        String prompt = input.prompt() + " --ratio " + (input.aspectRatio() == null ? "9:16" : input.aspectRatio())
                + " --duration " + tier + " --resolution 720p";
        List<Map<String, Object>> content = new ArrayList<>();
        content.add(Map.of("type", "text", "text", prompt));
        if (input.inputImage() != null) {
            content.add(Map.of("type", "image_url", "image_url", Map.of("url", dataUri(input.inputImage())), "role", "first_frame"));
        }
        if (input.inputVideo() != null) {
            throw new IllegalStateException("当前方舟视频模型不支持视频输入，请改用图生视频或文生视频");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", input.model().modelId());
        body.put("content", content);
        JsonNode result = post(input.model(), "/contents/generations/tasks", body, false);
        String id = text(result, "id");
        if (id.isBlank()) {
            throw new UnknownResultException("提交后未返回任务 ID：" + errorText(result, 0), null);
        }
        return new Submission(id, null);
    }

    /** 提交：4xx（参数、额度、审核拒绝）明确失败不扣费；网络中断或 5xx 结果未知，不重试以免重复扣费。 */
    private JsonNode post(ModelRow model, String path, Object body, boolean synchronous) {
        HttpRequest request;
        try {
            request = request(model, path).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("请求构造失败：" + ex.getMessage());
        }
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UnknownResultException("提交时网络中断，无法确认供应商是否已受理：" + ex.getMessage(), null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UnknownResultException("提交被中断，无法确认供应商是否已受理", null);
        }
        JsonNode parsed;
        try {
            parsed = json.readTree(response.body());
        } catch (RuntimeException ex) {
            parsed = json.createObjectNode();
        }
        int code = response.statusCode();
        if (code >= 500) {
            throw new UnknownResultException("供应商服务异常（HTTP " + code + "）：" + errorText(parsed, code), null);
        }
        if (code >= 400) {
            throw new IllegalStateException("供应商拒绝请求（HTTP " + code + "）：" + errorText(parsed, code));
        }
        return parsed;
    }

    private HttpRequest.Builder request(ModelRow model, String path) {
        String key = secrets.resolve(model.apiKeyEnv())
                .orElseThrow(() -> new IllegalStateException("未配置模型密钥（环境变量 " + model.apiKeyEnv() + "）"));
        String base = model.baseUrl() == null ? "" : model.baseUrl().replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(REQUEST_TIMEOUT).header("Authorization", "Bearer " + key);
    }

    private void download(String url, Path target) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(5)).GET().build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            try (InputStream in = response.body()) {
                Path part = target.resolveSibling(target.getFileName() + ".part");
                long copied = Files.copy(new LimitedInputStream(in, MAX_DOWNLOAD), part, StandardCopyOption.REPLACE_EXISTING);
                if (copied == 0) {
                    throw new IOException("下载内容为空");
                }
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("下载被中断");
        }
    }

    /** 供应商按 5／10 秒档生成；超过方案时长 0.3 秒以上时重编码截取到方案时长，失败则保留原片。 */
    private Path trimToPlan(Path file, int durationMs) {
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

    private static String imageSize(ModelRow model, String aspect) {
        boolean legacy = model.modelId() != null && model.modelId().contains("3-0");
        if ("16:9".equals(aspect)) {
            return legacy ? "1280x720" : "2560x1440";
        }
        if ("1:1".equals(aspect)) {
            return legacy ? "1024x1024" : "2048x2048";
        }
        return legacy ? "720x1280" : "1440x2560";
    }

    private static String dataUri(Path image) {
        try {
            String name = image.getFileName().toString().toLowerCase(Locale.ROOT);
            String mime = name.endsWith(".png") ? "image/png" : name.endsWith(".webp") ? "image/webp" : "image/jpeg";
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(image));
        } catch (IOException ex) {
            throw new IllegalStateException("读取输入图片失败");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? "" : v.asString();
    }

    private static String errorText(JsonNode body, int status) {
        JsonNode error = body == null ? null : body.path("error");
        String message = error == null ? "" : text(error, "message");
        String code = error == null ? "" : text(error, "code");
        String out = (code.isBlank() ? "" : code + " ") + message;
        return out.isBlank() ? (status > 0 ? "HTTP " + status : "无错误详情") : out.substring(0, Math.min(out.length(), 240));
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
