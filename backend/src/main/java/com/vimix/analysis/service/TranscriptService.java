package com.vimix.analysis.service;

import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.common.config.VimixProperties;
import com.vimix.transcription.service.AudioPreparationService;
import com.vimix.transcription.service.CloudTranscriptionService;
import com.vimix.transcription.service.CloudTranscriptionService.Quote;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 音频先转写再交给文字模型。已选云模型使用独立授权；用户明确选择后才使用本机 Whisper，不收积分。 */
@Service
public class TranscriptService {
    public record Transcript(boolean available, String language, List<TranscriptSegment> segments, String note) { }
    private static final Logger log = LoggerFactory.getLogger(TranscriptService.class);
    private final VimixProperties properties;
    private final JsonMapper json;
    private final CloudTranscriptionService cloud;
    private final AudioPreparationService audio;

    public TranscriptService(VimixProperties properties, JsonMapper json, CloudTranscriptionService cloud,
            AudioPreparationService audio) {
        this.properties = properties; this.json = json; this.cloud = cloud; this.audio = audio;
    }

    public Quote quote(long userId) { return cloud.quote(userId); }

    public boolean isCached(long userId, long objectId, Quote quote) {
        return quote == null ? localCached(objectId) != null : cloud.cached(userId, objectId, quote);
    }

    /** 只读状态查询；不会触发收费。媒体归属由调用方的业务入口校验。 */
    public Transcript cached(long userId, long objectId) {
        Transcript result = cloud.cached(userId, objectId);
        return result == null ? localCached(objectId) : result;
    }

    public Transcript transcribe(long userId, long objectId, Path media, boolean hasAudio, Long durationMs) {
        if (!hasAudio) return new Transcript(true, null, List.of(), "媒体没有音轨");
        return transcribe(userId, objectId, media, hasAudio, durationMs, quote(userId));
    }

    /** expected 为调用前展示/固定的报价；null 明确表示本机路径，配置变化不会将免费调用升级为收费。 */
    public Transcript transcribe(long userId, long objectId, Path media, boolean hasAudio, Long durationMs, Quote expected) {
        if (!hasAudio) return new Transcript(true, null, List.of(), "媒体没有音轨");
        if (expected != null) return cloud.transcribe(userId, objectId, media, durationMs, expected);
        return local(objectId, media);
    }

    private Transcript local(long objectId, Path media) {
        Transcript cached = localCached(objectId);
        if (cached != null) return cached;
        Path python = python();
        Path script = projectRoot().resolve("integrations").resolve("asr").resolve("transcribe.py");
        if (python == null || !Files.isRegularFile(script)) {
            return unavailable("本机转写未安装（缺少 .venv 或 faster-whisper），音频未转写");
        }
        Path wav = null;
        try {
            wav = audio.extract(media);
            String out = null;
            for (String threads : List.of("2", "1")) {
                out = AudioPreparationService.run(List.of(python.toString(), "-I", script.toString(), "--audio", wav.toString(),
                        "--models-dir", properties.dataPath().resolve("models").resolve("whisper").toString(), "--threads", threads), 600);
                if (out != null) break;
            }
            if (out == null) return unavailable("本机转写失败，音频未转写");
            int start = out.indexOf('{');
            if (start < 0) return unavailable("本机转写返回无效，音频未转写");
            JsonNode node = json.readTree(out.substring(start));
            if (node.hasNonNull("error")) return unavailable("本机转写失败，请检查转写环境或可用内存");
            Transcript result = parse(node);
            Path cache = cache(objectId);
            Files.createDirectories(cache.getParent());
            Files.writeString(cache, json.writeValueAsString(node), StandardCharsets.UTF_8);
            return result;
        } catch (IOException | RuntimeException ex) {
            log.warn("本机转写失败 object={} type={}", objectId, ex.getClass().getSimpleName());
            return unavailable("本机转写失败，音频未转写");
        } finally {
            if (wav != null) {
                try { Files.deleteIfExists(wav); }
                catch (IOException ex) { log.warn("本机转写临时音轨清理失败 object={}", objectId); }
            }
        }
    }

    private Transcript localCached(long objectId) {
        Path path = cache(objectId);
        try {
            if (Files.isRegularFile(path) && Files.size(path) <= 1024 * 1024) {
                return parse(json.readTree(Files.readString(path, StandardCharsets.UTF_8)));
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("本机转写缓存不可读 object={}", objectId);
        }
        return null;
    }

    private Transcript parse(JsonNode node) {
        if (node == null || !node.path("segments").isArray() || node.hasNonNull("error")) {
            throw new IllegalArgumentException("本机转写结果无效");
        }
        List<TranscriptSegment> segments = new ArrayList<>();
        for (JsonNode segment : node.path("segments")) {
            if (!segment.path("text").isString() || !segment.path("startSec").isNumber()
                    || !segment.path("endSec").isNumber()) throw new IllegalArgumentException("本机转写分句无效");
            segments.add(new TranscriptSegment(segment.path("startSec").asDouble(), segment.path("endSec").asDouble(),
                    segment.path("text").asString(), "ASR"));
        }
        String language = node.path("language").isString() ? node.path("language").asString() : null;
        return new Transcript(true, language, List.copyOf(segments), segments.isEmpty() ? "未检测到人声（可能是纯音乐或环境声）"
                : "本机 Whisper 转写，可能有识别错误");
    }

    private Path cache(long objectId) { return properties.dataPath().resolve("temporary").resolve("transcripts").resolve(objectId + ".json"); }
    private Path projectRoot() { return properties.dataPath().toAbsolutePath().normalize().getParent(); }
    private static Transcript unavailable(String note) { return new Transcript(false, null, List.of(), note); }

    private Path python() {
        String env = System.getenv("VIMIX_PYTHON");
        if (env != null && !env.isBlank() && Files.isRegularFile(Path.of(env))) return Path.of(env);
        Path venv = projectRoot().resolve(".venv");
        for (Path p : List.of(venv.resolve("Scripts").resolve("python.exe"), venv.resolve("bin").resolve("python"))) {
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }
}
