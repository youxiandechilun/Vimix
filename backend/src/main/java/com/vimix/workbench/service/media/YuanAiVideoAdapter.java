package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Grok 视频（YuanAI）协议，依据用户提供的 2026-10-22 文档；不采用 xAI 官方接口。
 * 固定请求720p、1–6秒；1.5型号优先文档已实测的JSON Data URI，普通型号使用multipart。
 * 720p 为文档允许值，附件实测仅覆盖 480p；实际输出规格需单独验证。
 * 创建时的原始任务 ID 始终由调用方保存，查询响应的 video_ ID 不替代它。
 */
@Component
public class YuanAiVideoAdapter implements MediaAdapter {

    private static final List<String> ASPECT_RATIOS = List.of("16:9", "9:16", "1:1", "4:3", "3:4", "2:3", "3:2");
    // The controlled 720p PNG fits even with four 16-bit channels.
    private static final long MAX_FIRST_FRAME_BYTES = 8L * 1024 * 1024;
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
        fields.put("resolution", "720p");
        String path = apiPath(input.model(), "/videos");
        JsonNode result;
        if(input.inputImage()==null && input.referenceImages().isEmpty()) result=http.post(input.model(),path,fields);
        else if(input.inputImage()==null || "grok-imagine-video-1.5-6s".equals(input.model().modelId())) {
            Map<String,Object> body=new LinkedHashMap<>(fields);
            if (input.inputImage()!=null) body.put("input_reference",MediaHttp.originalDataUri(input.inputImage()));
            // 按中转接口字段形状发送本地图片内容，不依赖本机素材 URL；最终上游组合需单独联调。
            if (!input.referenceImages().isEmpty()) body.put("reference_images",input.referenceImages().stream()
                    .filter(reference->!reference.equals(input.inputImage())).distinct()
                    .map(reference->Map.of("url",MediaHttp.dataUri(reference))).toList());
            result=http.post(input.model(),path,body);
        }
        else result=http.postMultipart(input.model(),path,fields,List.of(Map.entry("input_reference",input.inputImage())),false);
        String taskId = MediaResponses.taskId(result);
        if (!validTaskId(taskId)) {
            throw new UnknownResultException("视频服务已响应但没有有效原始任务 ID，需核对上游记录，不能重新提交", null);
        }
        return new Submission(taskId, null);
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
        if (MediaResponses.transientStatus(reply.status())) {
            return new Poll("RUNNING", null, null);
        }
        if (reply.status() >= 400) {
            return new Poll("UNKNOWN", null, "视频服务查询失败：" + errorText(reply.body(), reply.status()));
        }
        Poll failure = MediaResponses.failurePoll(reply.body());
        if (failure != null) return failure;
        JsonNode result = MediaResponses.result(reply.body());
        String status = MediaResponses.status(reply.body());
        if (MediaResponses.RUNNING.contains(status)) return new Poll("RUNNING", null, null);
        if (!MediaResponses.SUCCEEDED.contains(status)) return new Poll("UNKNOWN", null, "视频服务返回未知任务状态：" + status);
        Path file = input.workDir().resolve("yuanai-" + originalTaskId + ".mp4");
        String content = http.baseUrl(input.model()).replaceAll("/+$", "")
                + apiPath(input.model(), "/videos/" + originalTaskId + "/content");
        String mediaUrl = resultUrl(result);
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        try {
            try {
                // /content 成功正文为 MP4 二进制；仍以创建时的 task_ ID 下载。
                // 已有独立结果地址时，给故障的鉴权入口有限尝试时间，余下预算留给原结果文件。
                http.download(content, file, input.model(), mediaUrl.isBlank() ? Duration.ofMinutes(3) : Duration.ofSeconds(15));
            } catch (IOException ex) {
                boolean allowed = !(ex instanceof InterruptedIOException) && !Thread.currentThread().isInterrupted()
                        && !(ex instanceof MediaDownload.InvalidDownloadException)
                        && (!(ex instanceof MediaHttp.DownloadException endpointFailure) || endpointFailure.statusCode() == 404
                        || endpointFailure.statusCode() == 405 || MediaResponses.transientStatus(endpointFailure.statusCode()));
                if (!allowed || mediaUrl.isBlank()) throw ex;
                // 文档允许独立媒体 URL；绝不携带 API 密钥。
                http.download(mediaUrl, file, null, Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
            }
            MediaResultFiles.validateVideo(file);
            return new Poll("SUCCEEDED", http.trimToPlan(file, input.durationMs()), null);
        } catch (IOException ex) {
            if (ex instanceof MediaHttp.DownloadException downloadFailure) {
                return new Poll(MediaResponses.transientStatus(downloadFailure.statusCode()) ? "RUNNING" : "UNKNOWN", null,
                        "上游已完成视频，但结果下载返回 HTTP " + downloadFailure.statusCode() + "，尚未取得可播放文件", "RESULT_DOWNLOAD_FAILED");
            }
            Poll downloadState = MediaResultFiles.downloadFailure(ex);
            return new Poll(downloadState.status(), null, "上游已完成视频，结果文件尚未取回；将按原请求核实下载",
                    "RUNNING".equals(downloadState.status()) ? "RESULT_DOWNLOAD_PENDING" : "RESULT_DOWNLOAD_FAILED");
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
        MediaReferencePolicy.validateVideo(input);
        if (input.inputImage()!=null && !input.referenceImages().isEmpty() && !"grok-imagine-video-1.5-6s".equals(input.model().modelId()))
            throw new RejectedException("CAPABILITY_UNSUPPORTED","该型号尚未验证首帧与辅助参考图同时提交，请分别使用或选择1.5型号");
        if (input.inputImage()!=null) {
            try {
                if (Files.size(input.inputImage())>MAX_FIRST_FRAME_BYTES)
                    throw new RejectedException("INPUT_TOO_LARGE","视频首帧超过 8 MiB，请将图片整理为项目画幅后重试");
            } catch (IOException ex) {
                throw new IllegalStateException("读取视频首帧失败",ex);
            }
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
