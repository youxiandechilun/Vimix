package com.vimix.analysis.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 视频证据：复用 FFmpeg 的场景检测滤镜得到镜头边界，在每段中点抽取证据帧。
 * 物理切镜不等于语义段落；口播转写与音频解释不在此处推断。
 */
@Service
public class MediaEvidenceService {

    public record Shot(double startSec, double endSec) {
    }

    public record Frame(String label, double atSec, String jpegBase64) {
    }

    public record Evidence(double durationSec, boolean hasAudio, List<Shot> shots, List<Frame> frames, String method) {
    }

    private static final Pattern PTS = Pattern.compile("pts_time:([0-9.]+)");
    private static final double SCENE_THRESHOLD = 0.3;

    private final VimixProperties properties;

    public MediaEvidenceService(VimixProperties properties) {
        this.properties = properties;
    }

    public Evidence extract(Path video, double durationSec, int maxFrames) {
        if (!Files.isRegularFile(video)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "参考视频文件不可用");
        }
        double duration = durationSec > 0 ? durationSec : probeDuration(video);
        List<Double> cuts = sceneCuts(video);
        List<Shot> shots = new ArrayList<>();
        double start = 0;
        for (double cut : cuts) {
            if (cut - start >= 0.4 && cut < duration) {
                shots.add(new Shot(round(start), round(cut)));
                start = cut;
            }
        }
        shots.add(new Shot(round(start), round(duration)));
        List<Frame> frames = new ArrayList<>();
        int limit = Math.max(1, Math.min(maxFrames, 12));
        List<Shot> sampled = sample(shots, limit);
        for (int i = 0; i < sampled.size(); i++) {
            Shot shot = sampled.get(i);
            double at = (shot.startSec() + shot.endSec()) / 2;
            String data = frame(video, at);
            if (data != null) {
                frames.add(new Frame("frame-" + (i + 1), round(at), data));
            }
        }
        return new Evidence(round(duration), hasAudio(video), shots, frames,
                "FFmpeg scene>" + SCENE_THRESHOLD + "，每段中点抽帧");
    }

    private List<Double> sceneCuts(Path video) {
        String output = run(List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-nostats", "-i", video.toString(),
                "-vf", "select='gt(scene," + SCENE_THRESHOLD + ")',showinfo", "-an", "-f", "null", "-"), 180);
        List<Double> cuts = new ArrayList<>();
        Matcher m = PTS.matcher(output);
        while (m.find()) {
            cuts.add(Double.parseDouble(m.group(1)));
        }
        return cuts;
    }

    private String frame(Path video, double atSec) {
        try {
            Path out = Files.createTempFile("vimix-frame-", ".jpg");
            try {
                run(List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-ss",
                        String.format(Locale.ROOT, "%.2f", atSec), "-i", video.toString(), "-frames:v", "1", "-vf",
                        "scale=480:-2", "-q:v", "5", out.toString()), 30);
                byte[] bytes = Files.readAllBytes(out);
                return bytes.length == 0 ? null : Base64.getEncoder().encodeToString(bytes);
            } finally {
                Files.deleteIfExists(out);
            }
        } catch (IOException ex) {
            return null;
        }
    }

    private double probeDuration(Path video) {
        String out = run(List.of(properties.ffmpegTool("ffprobe"), "-v", "error", "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1", video.toString()), 20).trim();
        try {
            return Double.parseDouble(out);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private boolean hasAudio(Path video) {
        return !run(List.of(properties.ffmpegTool("ffprobe"), "-v", "error", "-select_streams", "a", "-show_entries",
                "stream=index", "-of", "csv=p=0", video.toString()), 20).isBlank();
    }

    private static List<Shot> sample(List<Shot> shots, int limit) {
        if (shots.size() <= limit) {
            return shots;
        }
        List<Shot> result = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            result.add(shots.get((int) Math.round(i * (shots.size() - 1) / (double) (limit - 1))));
        }
        return result;
    }

    private static String run(List<String> command, int timeoutSeconds) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体处理超时");
            }
            return output;
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体工具不可用（未找到 FFmpeg）");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体处理被中断");
        }
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
