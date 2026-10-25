package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * YuanAI 中转视频协议，依据用户提供的 2026-10-22 实测文档；不采用 xAI 官方接口。
 * 文生视频为 JSON，图生视频为 multipart input_reference 文件；显式 480p，1–6 秒。
 * 创建时的原始任务 ID 始终由调用方保存，查询响应的 video_ ID 不替代它。
 */
@Component
public class YuanAiVideoAdapter implements MediaAdapter {

    private static final List<String> ASPECT_RATIOS = List.of("16:9", "9:16", "1:1", "4:3", "3:4", "2:3", "3:2");
    private final MediaHttp http;

    public YuanAiVideoAdapter(JsonMapper json, SecretResolver secrets, VimixProperties properties) {
        http = new MediaHttp(json, secrets, properties);
    }

    @Override
    public boolean supports(ModelRow model) {
        return !model.isDev() && "VIDEO".equals(model.kind()) && "yuanai-video".equals(model.protocol());
    }

    @Override
    public Submission submit(Input input) {
        validate(input);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("model", input.model().modelId());
        fields.put("prompt", input.prompt());
        fields.put("seconds", String.valueOf((input.durationMs() + 999) / 1000));
        fields.put("aspect_ratio", input.aspectRatio() == null ? "9:16" : input.aspectRatio());
        fields.put("resolution", "480p");
        String path = apiPath(input.model(), "/videos");
        JsonNode result;
        try {
            result = input.inputImage() == null
                    ? http.post(input.model(), path, fields)
                    : http.postMultipart(input.model(), path, fields, List.of(Map.entry("input_reference", input.inputImage())));
        } catch (MediaSubmissionException ex) {
            if (!accountRejectedBeforeAdmission(ex)) throw ex;
            throw new IllegalStateException("视频服务没有可用生成账号，未受理本次请求，请稍后重试");
        }
        String taskId = text(result, "task_id");
        if (taskId.isBlank()) taskId = text(result, "id");
        if (!validTaskId(taskId)) {
            throw new UnknownResultException("视频服务已响应但没有有效原始任务 ID，需核对上游记录，不能重新提交", null);
        }
        return new Submission(taskId, null);
    }

    private static boolean accountRejectedBeforeAdmission(MediaSubmissionException ex) {
        JsonNode error = ex.body().path("error");
        JsonNode message = error.isString() ? error : error.path("message");
        // 只处理已知的创建前账号分配拒绝，不从缺失任务号或其他 5xx 推断失败。
        return ex.statusCode() == 503 && message.isString()
                && "No eligible Grok media accounts".equals(message.asString()) && !hasAdmissionEvidence(ex.body());
    }

    private static boolean hasAdmissionEvidence(JsonNode node) {
        if (node.isObject()) {
            for (String field : List.of("task_id", "taskId", "job_id", "jobId", "id", "status", "video_url", "result_url", "url",
                    "task", "result", "results", "output", "outputs", "output_url", "video", "created_at", "progress")) {
                JsonNode value = node.path(field);
                if (!value.isMissingNode() && !value.isNull() && (!value.isString() || !value.asString().isBlank())) return true;
            }
        }
        for (JsonNode child : node) {
            if (hasAdmissionEvidence(child)) return true;
        }
        return false;
    }

    @Override
    public Poll poll(Input input, String originalTaskId) {
        if (!validTaskId(originalTaskId)) return new Poll("UNKNOWN", null, "原始任务 ID 无效，无法查询");
        MediaHttp.Reply reply;
        try {
            reply = http.get(input.model(), apiPath(input.model(), "/videos/" + originalTaskId));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Poll("UNKNOWN", null, "查询被中断，保留原始任务待核实");
        }
        if (reply.status() < 0 || reply.status() == 429 || reply.status() >= 500) {
            return new Poll("RUNNING", null, null);
        }
        if (reply.status() >= 400) {
            return new Poll("UNKNOWN", null, "视频服务查询失败：" + errorText(reply.body(), reply.status()));
        }
        JsonNode result = reply.body().path("data").path("data").isObject()
                ? reply.body().path("data").path("data") : reply.body();
        String status = text(result, "status").toLowerCase(Locale.ROOT);
        if (status.isBlank()) status = text(reply.body(), "status").toLowerCase(Locale.ROOT);
        if (List.of("queued", "in_progress").contains(status)) return new Poll("RUNNING", null, null);
        if ("failed".equals(status)) {
            return new Poll("FAILED", null, "视频服务生成失败：" + errorText(result, 0));
        }
        if (!"completed".equals(status)) return new Poll("UNKNOWN", null, "视频服务返回未知任务状态：" + status);
        Path file = input.workDir().resolve("yuanai-" + originalTaskId + ".mp4");
        String content = http.baseUrl(input.model()).replaceAll("/+$", "")
                + apiPath(input.model(), "/videos/" + originalTaskId + "/content");
        try {
            try {
                // /content 成功正文为 MP4 二进制；仍以创建时的 task_ ID 下载。
                http.download(content, file, input.model());
            } catch (MediaHttp.DownloadException ex) {
                String mediaUrl = resultUrl(result);
                if ((ex.statusCode() != 404 && ex.statusCode() != 405) || mediaUrl.isBlank()) throw ex;
                // 文档允许独立媒体 URL；绝不携带 API 密钥。
                http.download(mediaUrl, file, null);
            }
            // 不把 HTTP 200 的 JSON 错误页当作视频交付，也不因此释放已完成任务的预占。
            boolean mp4;
            try (var bytes = Files.newInputStream(file)) {
                byte[] header = bytes.readNBytes(12);
                mp4 = header.length >= 12 && "ftyp".equals(new String(header, 4, 4, StandardCharsets.US_ASCII));
            }
            if (!mp4) {
                Files.deleteIfExists(file);
                return new Poll("UNKNOWN", null, "视频服务任务已完成，但下载内容不是 MP4，请按原任务核实");
            }
            return new Poll("SUCCEEDED", http.trimToPlan(file, input.durationMs()), null);
        } catch (MediaHttp.DownloadException ex) {
            if (ex.statusCode() >= 500 || List.of(408, 429).contains(ex.statusCode())) {
                return new Poll("RUNNING", null, "视频服务结果下载暂未完成，将按原任务重试");
            }
            return new Poll("UNKNOWN", null, "视频服务任务已完成，但下载返回 HTTP " + ex.statusCode() + "，需按原任务核实");
        } catch (IOException ex) {
            // 已知任务已成功，下载可按原 ID 重试，绝不再次 POST。
            return new Poll("RUNNING", null, "视频服务结果下载暂未完成，将按原任务重试");
        }
    }

    private void validate(Input input) {
        if (!supports(input.model()) || input.kind() != Kind.VIDEO) {
            throw new IllegalStateException("该视频接口只能用于真实视频模型");
        }
        if (input.inputVideo() != null) {
            throw new IllegalStateException("该视频接口不支持视频输入，请选择图生视频");
        }
        int max = input.model().maxDurationSeconds() == null ? 6 : Math.min(6, input.model().maxDurationSeconds());
        if (input.durationMs() <= 0 || input.durationMs() > max * 1000) {
            throw new IllegalStateException("该视频接口要求每镜时长为 1～" + max + " 秒，请先调整方案");
        }
        if (input.aspectRatio() != null && !ASPECT_RATIOS.contains(input.aspectRatio())) {
            throw new IllegalStateException("该视频接口不支持该画面比例");
        }
        if (!input.referenceImages().isEmpty()) {
            throw new IllegalStateException("该视频接口仅支持一张首帧，请将其他外观参考合入审核图片");
        }
    }

    /** 同时接受站点 Origin 和含 /v1 的 Base URL，不生成 /v1/v1。 */
    private String apiPath(ModelRow model, String resource) {
        return http.baseUrl(model).replaceAll("/+$", "").endsWith("/v1") ? resource : "/v1" + resource;
    }

    private static boolean validTaskId(String taskId) {
        return taskId != null && taskId.matches("[A-Za-z0-9_-]{1,200}");
    }

    private static String resultUrl(JsonNode result) {
        for (String field : List.of("video_url", "result_url", "url")) {
            String url = text(result, field);
            if (url.startsWith("https://") || url.startsWith("http://")) return url;
        }
        String nested = text(result.path("video"), "url");
        return nested.startsWith("https://") || nested.startsWith("http://") ? nested : "";
    }
}
