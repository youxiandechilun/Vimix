package com.vimix.workbench.service;

import com.vimix.asset.service.StorageService;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.SpeechTimingAdaptationMapper;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.math.BigDecimal;
import java.util.Objects;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.InputStream;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** Read-only repair evidence from this task's frozen input and its complete delivered audio. */
@Service
public class SpeechTimingService {
    public record Repair(int shotNo, int windowDurationMs, Long actualDurationMs, Integer shotDurationMs,
            int startMs, int endMs, double speed, Double suggestedSpeed, boolean autoAdaptable) {
        public Repair(int shotNo,int windowDurationMs,Long actualDurationMs,Integer shotDurationMs,int startMs,int endMs,double speed,Double suggestedSpeed) {
            this(shotNo,windowDurationMs,actualDurationMs,shotDurationMs,startMs,endMs,speed,suggestedSpeed,false);
        }
    }
    public static final double MAX_TEMPO=1.35;
    private final TaskMapper tasks;
    private final GenerationInputMapper inputs;
    private final StorageService storage;
    private final JsonMapper json;
    private SpeechTimingAdaptationMapper adaptations;
    private AutomaticVideoMapper automatic;
    private VimixProperties properties;
    private Clock clock;
    private CandidateMediaAccess media;

    public SpeechTimingService(TaskMapper tasks, GenerationInputMapper inputs, StorageService storage, JsonMapper json) {
        this.tasks = tasks; this.inputs = inputs; this.storage = storage; this.json = json;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureAdaptation(SpeechTimingAdaptationMapper adaptations,AutomaticVideoMapper automatic,VimixProperties properties,Clock clock) {
        this.adaptations=adaptations; this.automatic=automatic; this.properties=properties; this.clock=clock;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureMedia(CandidateMediaAccess media) { this.media=media; }

    public static boolean canAdapt(int windowMs,Long actualMs) {
        return windowMs>=100 && windowMs<=60_000 && actualMs!=null && actualMs>windowMs
                && actualMs/(double)windowMs<=MAX_TEMPO;
    }
    private boolean automatic(TaskRow task) {
        return automatic!=null && automatic.find(task.id()).filter(run->run.userId()==task.userId()
                && Objects.equals(task.projectId(),run.projectId()) && Objects.equals(task.planVersionId(),run.planVersionId())
                && List.of("AUTO","SMART","CONTINUOUS").contains(run.mode())).isPresent();
    }
    private boolean supportedCue(GenerationInputMapper.InputRow input) {
        try {
            var cue=json.readValue(input.executionJson(),VideoExecution.Speech.class);
            return "SYNTHESIZED".equals(cue.source()) && List.of("NARRATION","OFFSCREEN_DIALOGUE").contains(cue.kind())
                    && cue.endMs()-cue.startMs()==input.durationMs();
        } catch(RuntimeException invalid) { return false; }
    }

    /** GET/quote is read-only: predict whether every delivered speech can be reused and fitted locally. */
    public boolean canAutoResume(TaskRow task) {
        if (!"AUDIO_TIMING_BLOCKED".equals(task.errorCode()) || adaptations==null || !automatic(task)) return false;
        boolean delivered=false;
        for (var step:tasks.steps(task.id())) if ("SPEECH".equals(step.stepType()) && "SUCCEEDED".equals(step.status())) {
            delivered=true;
            try {
                var input=inputs.find(step.id()).orElseThrow(); var original=source(task,step);
                var effective=effective(task,step,original);
                if (!fits(input.durationMs(),effective.durationMs()) && (!supportedCue(input) || !canAdapt(input.durationMs(),original.durationMs()))) return false;
                if (!storage.exists(effective)) return false;
            } catch (RuntimeException missing) { return false; }
        }
        return delivered;
    }

    public ObjectRow source(TaskRow task,StepRow step) {
        if(step.taskId()!=task.id()) throw BusinessException.notFound();
        var candidate=candidate(task,step);
        var source=media==null ? storage.object(candidate.objectId()) : media.resolve(task.userId(),candidate.id());
        if(source.ownerUserId()!=task.userId() || source.kind()!=com.vimix.asset.model.StorageRows.MediaKind.AUDIO)
            throw BusinessException.notFound();
        return source;
    }
    private com.vimix.workbench.model.WorkbenchRows.CandidateRow candidate(TaskRow task,StepRow step) {
        return tasks.candidatesByTask(task.id()).stream().filter(c->c.userId()==task.userId() && c.taskId()==task.id()
                && Objects.equals(task.projectId(),c.projectId()) && Objects.equals(c.stepId(),step.id())
                && "AUDIO".equals(c.kind()) && c.objectId()!=null
                && ("SAVED".equals(c.status()) || "AVAILABLE".equals(c.status()) && c.expiresAt().isAfter(clock.instant())))
                .findFirst().orElseThrow(BusinessException::notFound);
    }

    /** All consumers resolve the same effective file; the original candidate and frozen input are never changed. */
    public ObjectRow effective(TaskRow task,StepRow step,ObjectRow original) {
        if (step.taskId()!=task.id() || original.ownerUserId()!=task.userId()) throw BusinessException.notFound();
        if (adaptations==null) return original;
        var row=adaptations.find(step.id(),task.id(),task.userId()).orElse(null);
        if(row==null) return original;
        var input=inputs.find(step.id()).orElseThrow();
        var recordedSource=storage.object(row.sourceObjectId());
        if(recordedSource.ownerUserId()!=task.userId() || !Objects.equals(recordedSource.sha256(),original.sha256()) || row.windowDurationMs()!=input.durationMs()
                || !canAdapt(row.windowDurationMs(),row.sourceDurationMs()) || row.tempo()<1 || row.tempo()>MAX_TEMPO)
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"配音适配记录与原冻结输入不符");
        var derived=storage.object(row.derivedObjectId());
        if(derived.ownerUserId()!=task.userId() || derived.kind()!=com.vimix.asset.model.StorageRows.MediaKind.AUDIO
                || !fits(input.durationMs(),derived.durationMs()) || !Objects.equals(derived.durationMs(),row.derivedDurationMs()))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"完整适配配音尚未交付");
        return derived;
    }

    public String adaptationNote(TaskRow task,StepRow step) {
        if(adaptations==null) return "";
        return adaptations.find(step.id(),task.id(),task.userId()).map(row->"本机完整配音语速适配（未裁切输入）："
                +row.sourceDurationMs()+"ms → "+row.derivedDurationMs()+"ms，tempo="+row.tempo()+"；原文件和冻结台词保留。")
                .orElse("");
    }

    /** Execution only, no provider or TTS call. atempo consumes the whole input; no trim, cut or word replacement. */
    public ObjectRow adapt(TaskRow task,StepRow step,ObjectRow original) {
        var current=effective(task,step,original); var input=inputs.find(step.id()).orElseThrow();
        if(fits(input.durationMs(),current.durationMs())) return current;
        var active=tasks.find(task.id()).filter(t->t.userId()==task.userId() && Objects.equals(t.projectId(),task.projectId())
                && Objects.equals(t.planVersionId(),task.planVersionId()) && List.of("QUEUED","RUNNING").contains(t.status())).orElse(null);
        if(adaptations==null || !automatic(task) || !supportedCue(input) || !canAdapt(input.durationMs(),original.durationMs())
                || active==null || !"SUCCEEDED".equals(step.status()) || original.sizeBytes()>64L*1024*1024 || !storage.exists(original)) return current;
        Path folder=properties.dataPath().resolve("temporary/speech-adaptation").resolve(task.id()+"-"+step.id()+"-"+UUID.randomUUID());
        ObjectRow created=null;
        try {
            Files.createDirectories(folder);
            double tempo=Math.min(MAX_TEMPO,Math.ceil(original.durationMs()/(input.durationMs()*.99)*1_000_000)/1_000_000.0);
            for(int attempt=0;attempt<3;attempt++) {
                Path output=folder.resolve("complete-"+attempt+".wav"),log=folder.resolve("ffmpeg-"+attempt+".log");
                var command=List.of(properties.ffmpegTool("ffmpeg"),"-hide_banner","-loglevel","error","-y","-i",storage.path(original).toString(),
                        "-vn","-af","atempo="+String.format(java.util.Locale.ROOT,"%.6f",tempo),"-ar","48000","-c:a","pcm_s16le",output.toString());
                Process process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
                try { if(!process.waitFor(30,TimeUnit.SECONDS) || process.exitValue()!=0) throw new IllegalStateException("本机配音适配未完成"); }
                finally { if(process.isAlive()) process.destroyForcibly(); }
                try(InputStream stream=Files.newInputStream(output)) {
                    var staged=storage.stage(stream,64L*1024*1024);
                    if(!fits(input.durationMs(),staged.probe().durationMs())) {
                        Long actual=staged.probe().durationMs(); storage.discard(staged.path());
                        if(actual==null || actual<=0 || tempo>=MAX_TEMPO) break;
                        tempo=Math.min(MAX_TEMPO,Math.ceil(tempo*actual/input.durationMs()*1.01*1_000_000)/1_000_000.0); continue;
                    }
                    created=storage.commit(task.userId(),Scope.TEMPORARY,staged);
                }
                var source=candidate(task,step);
                Long workSource="SAVED".equals(source.status()) && media!=null ? media.savedSource(task.userId(),source.id()) : null;
                adaptations.insert(new SpeechTimingAdaptationMapper.Row(step.id(),task.id(),task.userId(),source.id(),workSource,original.id(),created.id(),
                        original.durationMs(),input.durationMs(),created.durationMs(),tempo,"atempo-full-v1",clock.instant(),source.expiresAt()));
                var delivered=effective(task,step,original);
                if(delivered.id()==created.id()) created=null;
                return delivered;
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (java.io.IOException | RuntimeException failed) { /* Preserve the complete original and pause without new provider calls. */ }
        finally {
            if(created!=null) storage.deleteIfUnreferenced(created.id());
            if(Files.isDirectory(folder)) try(var paths=Files.walk(folder)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path->{try{Files.deleteIfExists(path);}catch(java.io.IOException ignored){}});
            } catch(java.io.IOException ignored) { }
        }
        return current;
    }

    /** Bounded expiry cleanup; no task, candidate, frozen input or billing record is rewritten. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=300_000L,initialDelay=90_000L)
    public void expireAdaptations() {
        if(adaptations==null) return;
        for(var row:adaptations.expired(clock.instant())) if(adaptations.deleteExpired(row.stepId(),clock.instant())==1) {
            storage.deleteIfUnreferenced(row.derivedObjectId()); storage.deleteIfUnreferenced(row.sourceObjectId());
        }
    }

    public static boolean fits(int windowMs, Long actualMs) {
        // Do not permit a nominal 100ms overrun: the mixer would otherwise trim the delivered file at the cue end.
        return windowMs > 0 && actualMs != null && actualMs > 0 && actualMs <= windowMs;
    }

    public static String message(int shotNo, int windowMs, Long actualMs) {
        String timing = actualMs == null || actualMs <= 0 ? "实际时长尚未确认"
                : "实际配音 " + seconds(actualMs) + " 秒，确认窗口 " + seconds(windowMs) + " 秒"
                    + (actualMs > windowMs ? "，超出 " + seconds(actualMs - windowMs) + " 秒" : "");
        return (shotNo > 0 ? "镜头 " + shotNo : "本镜") + "：" + timing
                + "。完整原音频已保留，本机自动语速适配未能安全完成，后续生成已停止；未裁掉台词或追加配音费用。";
    }

    /** Suggested speed is only an estimate for a new, explicitly submitted plan; it never alters an old request. */
    public static Double suggestedSpeed(double speed, int windowMs, Long actualMs) {
        if (windowMs <= 0 || actualMs == null || actualMs <= 0 || !Double.isFinite(speed) || speed <= 0) return null;
        double result = Math.ceil(speed * actualMs / windowMs * 100.0) / 100.0;
        return result >= .25 && result <= 4 ? result : null;
    }

    public Repair repair(TaskRow task) {
        if (!"AUDIO_TIMING_BLOCKED".equals(task.errorCode())) return null;
        var steps = tasks.steps(task.id());
        var candidates = tasks.candidatesByTask(task.id());
        for (var step : steps) {
            if (!"SPEECH".equals(step.stepType()) || !"SUCCEEDED".equals(step.status())) continue;
            var input = inputs.find(step.id()).orElse(null);
            if (input == null) continue;
            var candidate = candidates.stream().filter(c -> c.userId() == task.userId()
                    && Objects.equals(c.projectId(), task.projectId()) && c.taskId() == task.id()
                    && Objects.equals(c.stepId(), step.id()) && "AUDIO".equals(c.kind()) && c.objectId() != null).findFirst().orElse(null);
            Long actual = null;
            if (candidate != null) try {
                var file = media==null ? storage.object(candidate.objectId()) : media.resolve(task.userId(),candidate.id());
                if (file.ownerUserId() == task.userId() && file.kind() == com.vimix.asset.model.StorageRows.MediaKind.AUDIO) actual = file.durationMs();
            } catch (com.vimix.common.web.BusinessException missing) { /* A missing file must not break task history. */ }
            if (fits(input.durationMs(), actual)) continue;
            int start = 0, end = input.durationMs(); double speed = 1;
            if (input.executionJson() != null) try {
                var cue = json.readValue(input.executionJson(), VideoExecution.Speech.class);
                start = cue.startMs(); end = cue.endMs(); speed = cue.speed();
            } catch (RuntimeException legacy) { /* The frozen duration remains usable for legacy repair evidence. */ }
            Integer shotDuration = null;
            for (var other : steps) if (Objects.equals(other.shotId(), step.shotId()) && "VIDEO".equals(other.stepType())) {
                shotDuration = inputs.find(other.id()).map(GenerationInputMapper.InputRow::durationMs).orElse(null); break;
            }
            return new Repair(input.shotNo(), input.durationMs(), actual, shotDuration, start, end, speed,
                    suggestedSpeed(speed, input.durationMs(), actual),adaptations!=null && automatic(task) && supportedCue(input) && canAdapt(input.durationMs(),actual));
        }
        return null;
    }

    private static String seconds(long millis) { return BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString(); }
}
