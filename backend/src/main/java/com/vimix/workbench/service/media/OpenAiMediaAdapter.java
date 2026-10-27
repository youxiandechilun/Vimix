package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.dataUri;
import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenAI 兼容接口的图片／视频适配（含中转站）：
 * <ul>
 * <li>协议 openai-image：无输入图 POST {baseUrl}/images/generations；有输入图 POST {baseUrl}/images/edits（multipart，图像编辑，
 * 主图之后附带参考图，同为 image[]，合计最多 4 张）。同步返回。</li>
 * <li>协议 openai-video：POST {baseUrl}/videos 提交（文生视频；有输入图时作为首帧 input_reference；参考图以 data URI 放入
 * reference_images，最多 7 张），GET {baseUrl}/videos/{id} 查询。</li>
 * </ul>
 * 图片默认 2K 档（竖屏 1152x2048），实际像素以供应商返回为准；视频 720p、按秒数提交（1—15 秒），下载后按方案时长截取。
 * 视频查询返回的结构在不同上游间不一致（平铺或 data.data 包裹、done／completed 等），解析按字段兼容，不认识的状态记为未知。
 * 当前接口不接受视频输入，视频生视频明确拒绝。
 */
@Component
public class OpenAiMediaAdapter implements MediaAdapter {

    /** /images/edits 一次最多带的输入图（主图 + 参考图）。 */
    static final int MAX_EDIT_IMAGES = MediaReferencePolicy.imageInputs("openai-image");
    /** /videos 的 reference_images 上限（中转站文档：最多 7 张，接受 data URI）。 */
    static final int MAX_VIDEO_REFERENCES = MediaReferencePolicy.videoReferences("openai-video");

    private final MediaHttp http;

    public OpenAiMediaAdapter(JsonMapper json, SecretResolver secrets, VimixProperties properties) {
        this.http = new MediaHttp(json, secrets, properties);
    }

    @Override
    public boolean supports(ModelRow model) {
        return !model.isDev() && List.of("openai-image", "openai-video").contains(model.protocol());
    }

    @Override
    public Submission submit(Input input) {
        return input.kind() == Kind.IMAGE ? submitImage(input) : submitVideo(input);
    }

    private Submission submitImage(Input input) {
        MediaReferencePolicy.validateImage(input);
        String size = imageSize(input.aspectRatio());
        JsonNode result;
        if (input.inputImage() != null) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("model", input.model().modelId());
            fields.put("prompt", input.prompt());
            fields.put("size", size);
            fields.put("n", "1");
            List<Map.Entry<String, Path>> images = new ArrayList<>();
            images.add(Map.entry("image[]", input.inputImage()));
            input.referenceImages().stream().filter(r -> !r.equals(input.inputImage())).distinct()
                    .forEach(r -> images.add(Map.entry("image[]", r)));
            result = http.postMultipart(input.model(), "/images/edits", fields, images);
        } else {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", input.model().modelId());
            body.put("prompt", input.prompt());
            body.put("size", size);
            body.put("n", 1);
            result = http.post(input.model(), "/images/generations", body);
        }
        Path file = input.workDir().resolve("oai-" + UUID.randomUUID().toString().substring(0, 8) + ".png");
        return MediaResultFiles.image(http, result, file);
    }

    private Submission submitVideo(Input input) {
        MediaReferencePolicy.validateVideo(input);
        if (input.inputVideo() != null) {
            throw new IllegalStateException("当前视频模型不支持视频输入，请改用图生视频或文生视频");
        }
        int seconds = Math.max(1, (int) Math.ceil(input.durationMs() / 1000.0));
        Integer max = input.model().maxDurationSeconds();
        seconds = Math.min(seconds, max == null ? 15 : Math.min(max, 15));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", input.model().modelId());
        body.put("prompt", input.prompt());
        body.put("seconds", String.valueOf(seconds));
        body.put("aspect_ratio", input.aspectRatio() == null ? "9:16" : input.aspectRatio());
        body.put("resolution", "720p");
        if (input.inputImage() != null) {
            body.put("input_reference", Map.of("image_url", dataUri(input.inputImage())));
        }
        List<String> references = input.referenceImages().stream().filter(r -> !r.equals(input.inputImage()))
                .distinct().map(MediaHttp::dataUri).toList();
        if (!references.isEmpty()) {
            body.put("reference_images", references);
        }
        JsonNode result = http.post(input.model(), "/videos", body);
        String id = MediaResponses.taskId(result);
        if (id == null) {
            throw new UnknownResultException("提交后未返回任务 ID：" + errorText(result, 0), null);
        }
        return new Submission(id, null);
    }

    @Override
    public Poll poll(Input input, String providerTaskId) {
        if (!MediaResponses.validTaskId(providerTaskId)) return new Poll("UNKNOWN", null, "原始任务 ID 无效，无法查询");
        MediaHttp.Reply reply;
        try {
            reply = http.get(input.model(), "/videos/" + providerTaskId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Poll("UNKNOWN", null, "查询被中断");
        }
        if (reply.status() == 404) {
            return new Poll("UNKNOWN", null, "供应商未找到该任务（" + providerTaskId + "），需人工核实");
        }
        if (MediaResponses.transientStatus(reply.status())) {
            return new Poll("RUNNING", null, null); // 暂时性错误：继续按原任务查询
        }
        JsonNode body = reply.body();
        if (reply.status() >= 400) {
            return new Poll("UNKNOWN", null, "查询失败：" + errorText(body, reply.status()));
        }
        Poll failure = MediaResponses.failurePoll(body);
        if (failure != null) return failure;
        JsonNode inner = MediaResponses.result(body);
        String status = MediaResponses.status(body);
        if (MediaResponses.RUNNING.contains(status)) {
            return new Poll("RUNNING", null, null);
        }
        if (!MediaResponses.SUCCEEDED.contains(status)) {
            return new Poll("UNKNOWN", null, "未知任务状态：" + status);
        }
        String url = firstUrl(inner);
        Path file = input.workDir().resolve("oai-" + providerTaskId.replaceAll("[^A-Za-z0-9_-]", "") + ".mp4");
        try {
            if (url.startsWith("http")) {
                http.download(url, file, null);
            } else {
                // 只给出相对地址时按原任务的 content 接口带密钥下载
                String base = http.baseUrl(input.model()).replaceAll("/+$", "");
                http.download(base + "/videos/" + providerTaskId + "/content", file, input.model());
            }
            MediaResultFiles.validateVideo(file);
            return new Poll("SUCCEEDED", http.trimToPlan(file, input.durationMs()), null);
        } catch (IOException ex) {
            return MediaResultFiles.downloadFailure(ex);
        }
    }

    private static String firstUrl(JsonNode node) {
        for (String field : List.of("video_url", "url", "result_url")) {
            if (text(node, field).startsWith("http")) {
                return text(node, field);
            }
        }
        String nested = text(node.path("video"), "url");
        return nested.startsWith("http") ? nested : "";
    }

    /** 2K 档：竖屏 1152x2048、横屏 2048x1152、方图 2048x2048。 */
    private static String imageSize(String aspect) {
        if ("2:1".equals(aspect)) return "2048x1024";
        if ("3:4".equals(aspect)) return "1536x2048";
        if ("4:3".equals(aspect)) return "2048x1536";
        if ("16:9".equals(aspect)) {
            return "2048x1152";
        }
        if ("1:1".equals(aspect)) {
            return "2048x2048";
        }
        return "1152x2048";
    }
}
