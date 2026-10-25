package com.vimix.audio.service;

import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.model.AudioModels.*;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.ProjectService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

@Service
public class AudioAnalysisService {
    private final AudioSourceService sources;
    private final ProjectService projects;
    private final PlanService plans;
    private final StorageService storage;
    private final TranscriptService transcripts;
    private final VimixProperties properties;
    public AudioAnalysisService(AudioSourceService sources,ProjectService projects,PlanService plans,
            StorageService storage,TranscriptService transcripts,VimixProperties properties) {
        this.sources=sources; this.projects=projects; this.plans=plans; this.storage=storage;
        this.transcripts=transcripts; this.properties=properties;
    }
    public Analysis analyze(long userId,long projectId,Source source) {
        projects.get(userId,projectId);
        var object=sources.resolve(userId,projectId,source);
        AudioSignalAnalyzer.Signal signal=signal(storage.path(object));
        var plan=plans.latest(projectId);
        long projectDuration=plan==null ? 15000 : plans.detail(userId,plan.id()).shots().stream().mapToLong(s -> s.durationMs()).sum();
        if (projectDuration<=0) projectDuration=15000;
        long sourceDuration=object.durationMs();
        long analyzedDuration=Math.min(600000,sourceDuration);
        long wanted=Math.min(analyzedDuration,"SFX".equals(source.kind()) ? 2000 : projectDuration);
        long start="VOICE".equals(source.kind()) ? 0 : AudioSignalAnalyzer.strongestStart(signal.energy(),analyzedDuration,wanted);
        List<Cue> cues=new ArrayList<>();
        if ("VOICE".equals(source.kind())) {
            var transcript=transcripts.cached(userId,object.id());
            if (transcript!=null && transcript.available()) {
                for (var segment:transcript.segments()) {
                    if (segment.startSec()==null || segment.endSec()==null || segment.text()==null
                            || !Double.isFinite(segment.startSec()) || !Double.isFinite(segment.endSec())) continue;
                    long from=Math.max(0,Math.round(segment.startSec()*1000)),to=Math.min(sourceDuration,Math.round(segment.endSec()*1000));
                    if (to>from) cues.add(new Cue(from,to,segment.text()));
                }
                if (!cues.isEmpty()) {
                    start=cues.getFirst().startMs();
                    wanted=Math.min(sourceDuration-start,cues.getLast().endMs()-start);
                }
            }
        }
        if (wanted<1) wanted=Math.min(1000,sourceDuration);
        boolean music="MUSIC".equals(source.kind());
        long end=music ? projectDuration : wanted;
        var track=new TrackInput(UUID.randomUUID().toString(),source.kind(),source.assetId(),source.candidateId(),
                music ? "背景音乐" : "VOICE".equals(source.kind()) ? "口播" : "音效",start,start+wanted,0,end,
                music ? .22 : "SFX".equals(source.kind()) ? .6 : 1,music && wanted<projectDuration,
                Math.min(music ? 500 : 50,end/3),Math.min(music ? 700 : 50,end/3),false,!cues.isEmpty());
        String note=music ? "依据本机音量能量和起音位置推荐片段，节拍为估计值；未识别音乐情绪或歌词，未调用转写模型。"
                : "VOICE".equals(source.kind()) ? cues.isEmpty() ? "没有可用的已有转写时间段，保留原录音节奏；未发起转写或扣积分。"
                    : "按已有转写的真实时间段裁切口播并映射字幕；没有加速或伪造词级对齐。"
                : "按本机能量推荐音效片段，默认从项目开头放置，请按镜头需要调整。";
        if (sourceDuration>600000) note+=" 节拍与能量仅分析前 10 分钟。";
        return new Analysis(sourceDuration,signal.bpm(),signal.beatsMs(),signal.energy(),track,List.copyOf(cues),note);
    }
    private AudioSignalAnalyzer.Signal signal(Path source) {
        Path pcm=null,error=null; Process process=null;
        try {
            Path dir=properties.dataPath().resolve("temporary").resolve("audio-analysis"); Files.createDirectories(dir);
            pcm=Files.createTempFile(dir,"signal-",".pcm"); error=Files.createTempFile(dir,"signal-",".log");
            process=new ProcessBuilder(properties.ffmpegTool("ffmpeg"),"-hide_banner","-loglevel","error","-y",
                    "-i",source.toString(),"-t","600","-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString())
                    .redirectError(error.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(60,TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IOException("音频分析超时"); }
            if (process.exitValue()!=0 || Files.size(pcm)>10_000_000) throw new IOException("音频无法解码");
            return AudioSignalAnalyzer.analyze(Files.readAllBytes(pcm));
        } catch (IOException ex) { throw new BusinessException(ErrorCode.FILE_REJECTED,"音频分析失败，请检查音频文件后重试"); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new BusinessException(ErrorCode.BAD_REQUEST,"音频分析已中断"); }
        finally {
            if (process!=null && process.isAlive()) process.destroyForcibly();
            delete(pcm); delete(error);
        }
    }
    private static void delete(Path file) {
        if (file!=null) try { Files.deleteIfExists(file); } catch (IOException ignored) { }
    }
}
