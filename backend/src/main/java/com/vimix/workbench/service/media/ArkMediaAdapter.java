package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.dataUri;
import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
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

    private final MediaHttp http;

    public ArkMediaAdapter(JsonMapper json, SecretResolver secrets, VimixProperties properties) {
        this.http = new MediaHttp(json, secrets, properties);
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
        MediaHttp.Reply reply;
        try {
            reply = http.get(input.model(), "/contents/generations/tasks/" + providerTaskId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Poll("UNKNOWN", null, "查询被中断");
        }
        if (reply.status() == 404) {
            return new Poll("UNKNOWN", null, "供应商未找到该任务（" + providerTaskId + "），需人工核实");
        }
        if (reply.status() < 0 || reply.status() >= 500 || reply.status() == 429) {
            return new Poll("RUNNING", null, null); // 暂时性错误：继续按原任务查询
        }
        JsonNode body = reply.body();
        if (reply.status() >= 400) {
            return new Poll("UNKNOWN", null, "查询失败：" + errorText(body, reply.status()));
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
                    http.download(url, file, null);
                    return new Poll("SUCCEEDED", http.trimToPlan(file, input.durationMs()), null);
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
        JsonNode result = http.post(input.model(), "/images/generations", body);
        JsonNode first = result.path("data").path(0);
        String url = text(first, "url");
        Path file = input.workDir().resolve("ark-" + UUID.randomUUID().toString().substring(0, 8) + ".png");
        try {
            if (!url.isBlank()) {
                http.download(url, file, null);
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
        JsonNode result = http.post(input.model(), "/contents/generations/tasks", body);
        String id = text(result, "id");
        if (id.isBlank()) {
            throw new UnknownResultException("提交后未返回任务 ID：" + errorText(result, 0), null);
        }
        return new Submission(id, null);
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
}
