package com.vimix.analysis.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.process.BoundedProcess;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 视频证据：真实切镜时间轴与镜内多时点取证，逐页限制实际图片数。
 * 物理切镜不等于语义段落；口播转写与音频解释不在此处推断。
 */
@Service
public class MediaEvidenceService {

    public record Shot(double startSec, double endSec) {
    }

    public record Frame(String label, int shotIndex, double atSec, String jpegBase64) {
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
        return extractPage(video, durationSec, maxFrames, 1, null);
    }

    /** 每页连续查看真实镜头；保留开头、中间、结尾，长镜补充四分位。 */
    public Evidence extractPage(Path video, double durationSec, int maxFrames, int startShot, List<Shot> knownShots) {
        if (!Files.isRegularFile(video)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "参考视频文件不可用");
        }
        double duration = durationSec > 0 ? durationSec : probeDuration(video);
        if (!Double.isFinite(duration) || duration <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "无法确认视频时长，未抽取视觉证据");
        }
        List<Shot> shots = knownShots == null || knownShots.isEmpty() ? detectShots(video, duration) : knownShots;
        List<Frame> frames = new ArrayList<>();
        int limit = Math.max(1, Math.min(maxFrames, 24));
        int from = Math.max(0, startShot - 1);
        if (from >= shots.size()) throw new BusinessException(ErrorCode.BAD_REQUEST, "镜头起始序号超过视频镜头总数");
        int end = pageEnd(shots, startShot, limit);
        for (int i = from; i < end; i++) {
            Shot shot = shots.get(i);
            for (Sample sample : samples(shot, limit)) {
                String data = frame(video, sample.atSec());
                if (data != null) frames.add(new Frame("frame-" + (i + 1) + sample.suffix(), i + 1, round(sample.atSec()), data));
            }
        }
        return new Evidence(round(duration), hasAudio(video), shots, frames,
                "FFmpeg scene>" + SCENE_THRESHOLD + "，连续分页镜内起点/中点/终点取证，6秒以上镜头补充四分位；每页最多24张真实帧。多帧只证明采样时点的可见变化，不等于连续视频或音频证据");
    }

    private record Sample(String suffix,double atSec) { }

    /** One page's cursor is determined by its actual frame budget, never by assuming one frame per shot. */
    public static int pageEnd(List<Shot> shots,int startShot,int maxFrames) {
        int limit=Math.max(1,Math.min(maxFrames,24)),used=0,end=Math.max(0,startShot-1);
        while(end<shots.size()){
            int required=samples(shots.get(end),limit).size();
            if(used+required>limit)break;
            used+=required;end++;
        }
        return end;
    }

    private static List<Sample> samples(Shot shot,int budget) {
        double length=shot.endSec()-shot.startSec(),middle=(shot.startSec()+shot.endSec())/2;
        if(length<.4||budget==1)return List.of(new Sample("",middle));
        double margin=Math.min(.04,length/8),start=shot.startSec()+margin,end=shot.endSec()-margin;
        if(budget==2)return List.of(new Sample("-start",start),new Sample("-end",end));
        if(length>=6&&budget>=5)return List.of(new Sample("-start",start),new Sample("-quarter",shot.startSec()+length*.25),
                new Sample("",middle),new Sample("-three-quarter",shot.startSec()+length*.75),new Sample("-end",end));
        return List.of(new Sample("-start",start),new Sample("",middle),new Sample("-end",end));
    }

    private List<Shot> detectShots(Path video, double duration) {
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
        return List.copyOf(shots);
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

    String frame(Path video, double atSec) {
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

    boolean hasAudio(Path video) {
        return !run(List.of(properties.ffmpegTool("ffprobe"), "-v", "error", "-select_streams", "a", "-show_entries",
                "stream=index", "-of", "csv=p=0", video.toString()), 20).isBlank();
    }

    private static String run(List<String> command, int timeoutSeconds) {
        try {
            var result = BoundedProcess.run(command, timeoutSeconds, 8 * 1024 * 1024, true);
            if (result.exitCode() != 0) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体处理失败");
            return result.output();
        } catch (TimeoutException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体处理超时");
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体工具不可用或输出异常");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体处理被中断");
        }
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
