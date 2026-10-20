package com.vimix.analysis.service;

import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.common.config.VimixProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 口播转写：FFmpeg 抽 16k 单声道音轨，交给本机 faster-whisper（integrations\asr\transcribe.py，项目 .venv）。
 * 不调用云服务、不计积分。结果按媒体对象缓存在 data\temporary\transcripts，可随时清理后重建。
 * 无人声（纯音乐、环境声）时返回空分句并标明；转写不可用时返回 available=false，调用方按“未分析”处理。
 */
@Service
public class TranscriptService {

    /** available=false 时 note 说明原因；segments 只含有人声的分句（source=ASR）。 */
    public record Transcript(boolean available, String language, List<TranscriptSegment> segments, String note) {
    }

    private static final Logger log = LoggerFactory.getLogger(TranscriptService.class);

    private final VimixProperties properties;
    private final JsonMapper json;

    public TranscriptService(VimixProperties properties, JsonMapper json) {
        this.properties = properties;
        this.json = json;
    }

    public Transcript transcribe(long objectId, Path video, boolean hasAudio) {
        if (!hasAudio) {
            return new Transcript(true, null, List.of(), "视频没有音轨");
        }
        Path cache = properties.dataPath().resolve("temporary").resolve("transcripts").resolve(objectId + ".json");
        try {
            if (Files.isRegularFile(cache)) {
                return parse(json.readTree(Files.readString(cache, StandardCharsets.UTF_8)));
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("转写缓存不可读，重新转写：{}", ex.getMessage());
        }
        Path python = python();
        Path script = projectRoot().resolve("integrations").resolve("asr").resolve("transcribe.py");
        if (python == null || !Files.isRegularFile(script)) {
            return new Transcript(false, null, List.of(), "本机转写未安装（缺少 .venv 或 faster-whisper），口播未分析");
        }
        Path wav = null;
        try {
            wav = Files.createTempFile("vimix-asr-", ".wav");
            if (run(List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", video.toString(),
                    "-vn", "-ac", "1", "-ar", "16000", wav.toString()), 120) == null) {
                return new Transcript(false, null, List.of(), "音轨提取失败，口播未分析");
            }
            // 与其他服务同机运行时可能内存紧张：先用 2 线程，失败再以 1 线程重试一次
            String out = null;
            for (String threads : List.of("2", "1")) {
                out = run(List.of(python.toString(), "-I", script.toString(), "--audio", wav.toString(), "--models-dir",
                        properties.dataPath().resolve("models").resolve("whisper").toString(), "--threads", threads), 600);
                if (out != null) {
                    break;
                }
            }
            if (out == null) {
                return new Transcript(false, null, List.of(), "本机转写失败，口播未分析");
            }
            JsonNode node = json.readTree(out.substring(out.indexOf('{')));
            if (node.hasNonNull("error")) {
                // 脚本的明确失败（例如系统内存不足）：不缓存，下次分析时重试
                return new Transcript(false, null, List.of(), node.get("error").asString() + "，口播未分析");
            }
            Files.createDirectories(cache.getParent());
            Files.writeString(cache, json.writeValueAsString(node), StandardCharsets.UTF_8);
            return parse(node);
        } catch (IOException | RuntimeException ex) {
            log.warn("转写失败 object={}：{}", objectId, ex.getMessage());
            return new Transcript(false, null, List.of(), "本机转写失败，口播未分析");
        } finally {
            if (wav != null) {
                try {
                    Files.deleteIfExists(wav);
                } catch (IOException ignored) {
                    // 临时文件由系统清理
                }
            }
        }
    }

    private Transcript parse(JsonNode node) {
        List<TranscriptSegment> segments = new ArrayList<>();
        for (JsonNode s : node.path("segments")) {
            segments.add(new TranscriptSegment(s.path("startSec").asDouble(), s.path("endSec").asDouble(),
                    s.path("text").asString(), "ASR"));
        }
        String language = node.path("language").isString() ? node.path("language").asString() : null;
        return new Transcript(true, language, segments, segments.isEmpty() ? "未检测到人声（可能是纯音乐或环境声）"
                : "本机 Whisper（" + node.path("model").asString() + "）转写，可能有同音字错误");
    }

    private Path projectRoot() {
        return properties.dataPath().toAbsolutePath().normalize().getParent();
    }

    /** VIMIX_PYTHON 优先，其次项目 .venv（Windows／POSIX）。 */
    private Path python() {
        String env = System.getenv("VIMIX_PYTHON");
        if (env != null && !env.isBlank() && Files.isRegularFile(Path.of(env))) {
            return Path.of(env);
        }
        Path venv = projectRoot().resolve(".venv");
        for (Path p : List.of(venv.resolve("Scripts").resolve("python.exe"), venv.resolve("bin").resolve("python"))) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    /** 返回标准输出；超时或异常退出返回 null，脚本以 JSON {"error"} 说明的失败（退出码 3）照常返回。 */
    private static String run(List<String> command, int timeoutSeconds) {
        try {
            Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue() == 0 || process.exitValue() == 3 && out.contains("\"error\"") ? out : null;
        } catch (IOException ex) {
            log.warn("无法启动 {}：{}", command.get(0).toLowerCase(Locale.ROOT), ex.getMessage());
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
