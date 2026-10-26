package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.nio.file.Path;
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
        if(input.inputImage()==null) result=http.post(input.model(),path,fields);
        else if("grok-imagine-video-1.5-6s".equals(input.model().modelId())) {
            // 用户提供的YuanAI实测：此型号支持Data URI；普通-6s型号不能套用这一结论。
            Map<String,Object> body=new LinkedHashMap<>(fields);
            body.put("input_reference",MediaHttp.dataUri(input.inputImage()));
            result=http.post(input.model(),path,body);
        } else result=http.postMultipart(input.model(),path,fields,List.of(Map.entry("input_reference",input.inputImage())));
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
        try {
            try {
                // /content 成功正文为 MP4 二进制；仍以创建时的 task_ ID 下载。
                http.download(content, file, input.model());
            } catch (MediaHttp.DownloadException ex) {
                String mediaUrl = resultUrl(result);
                if ((ex.statusCode() != 404 && ex.statusCode() != 405 && !MediaResponses.transientStatus(ex.statusCode())) || mediaUrl.isBlank()) throw ex;
                // 文档允许独立媒体 URL；绝不携带 API 密钥。
                http.download(mediaUrl, file, null);
            }
            MediaResultFiles.validateVideo(file);
            return new Poll("SUCCEEDED", http.trimToPlan(file, input.durationMs()), null);
        } catch (IOException ex) {
            if (ex instanceof MediaHttp.DownloadException downloadFailure) {
                return new Poll(MediaResponses.transientStatus(downloadFailure.statusCode()) ? "RUNNING" : "UNKNOWN", null,
                        "上游已完成视频，但结果下载返回 HTTP " + downloadFailure.statusCode() + "，尚未取得可播放文件", "RESULT_DOWNLOAD_FAILED");
            }
            return MediaResultFiles.downloadFailure(ex);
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
