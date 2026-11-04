package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.audio.model.AudioModels.Mix;
import com.vimix.audio.model.AudioModels.MixTrack;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.asset.service.AssetService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.ElementBindingRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationService.TaskCard;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 合成：只拼接用户明确选定、仍有效的镜头候选（受控 FFmpeg，固定参数），不调用模型、不扣积分、不加水印。
 * 缺镜头时拒绝并列出缺项，不无提示输出不完整成片。音轨保留各镜原声，并叠加元素画布里替换的口播／背景音乐；
 * 方案中的每镜字幕烧录进画面（见 ComposeCommand）。
 */
@Service
public class ComposeService {

    public record MissingShots(List<Integer> shotNos) {
    }

    private static final Logger log = LoggerFactory.getLogger(ComposeService.class);

    private final PlanService plans;
    private final CandidateService candidates;
    private final TaskMapper tasks;
    private final TaskCreationService taskCreation;
    private final ProjectMapper projectMapper;
    private final StorageService storage;
    private final VimixProperties properties;
    private final Executor executor;
    private final JsonMapper json;
    private final Clock clock;
    private final ElementCanvasService canvas;
    private final AssetService assets;
    private final AudioTimelineService audio;
    private final TransactionTemplate transactions;
    private final java.util.Set<Long> running = java.util.concurrent.ConcurrentHashMap.newKeySet();
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationInputMapper generationInputs;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationQualityMapper quality;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.analysis.service.TranscriptService transcripts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SpeechTimingService speechTiming;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SourceAudioStrategy sourceAudio;
    record MediaClip(long objectId,Long sourceTaskId) {
        static MediaClip candidate(CandidateRow row){return new MediaClip(row.objectId(),row.taskId());}
    }
    record Prepared(TaskRow task,List<MediaClip> ordered,List<ShotRow> shots,boolean isDev,Mix mix,String aspectRatio,boolean studioLossless) {
        Prepared(TaskRow task,List<MediaClip> ordered,List<ShotRow> shots,boolean isDev,Mix mix,String aspectRatio) {
            this(task,ordered,shots,isDev,mix,aspectRatio,false);
        }
    }

    public ComposeService(PlanService plans, CandidateService candidates, TaskMapper tasks, ProjectMapper projectMapper,
            StorageService storage, VimixProperties properties, @Qualifier("jobExecutor") Executor executor,
            JsonMapper json, Clock clock, ElementCanvasService canvas, AssetService assets,
            TaskCreationService taskCreation, AudioTimelineService audio, TransactionTemplate transactions) {
        this.audio=audio; this.transactions=transactions;
        this.canvas = canvas;
        this.assets = assets;
        this.plans = plans;
        this.candidates = candidates;
        this.tasks = tasks;
        this.taskCreation = taskCreation;
        this.projectMapper = projectMapper;
        this.storage = storage;
        this.properties = properties;
        this.executor = executor;
        this.json = json;
        this.clock = clock;
    }

    public TaskRow compose(long userId, long projectId, String idempotencyKey) {
        Prepared prepared=transactions.execute(tx -> prepare(userId,projectId,idempotencyKey));
        queue(userId, projectId, prepared);
        return tasks.find(prepared.task().id()).orElseThrow();
    }

    /** 自动链仅拼接该次确认的方案与该任务精确交付的视频，不读取其他版本的手工选用。 */
    public TaskRow composeAutomatic(long userId, long projectId, long planId, long sourceTaskId) {
        Prepared prepared = transactions.execute(tx -> prepare(userId, projectId, "automatic-" + sourceTaskId, planId, sourceTaskId));
        queue(userId, projectId, prepared);
        return tasks.find(prepared.task().id()).orElseThrow();
    }

    void queue(long userId, long projectId, Prepared prepared) {
        if (prepared.ordered() == null || !running.add(prepared.task().id())) return;
        if (prepared.ordered()!=null) {
            try { executor.execute(() -> {
                try { run(userId,projectId,prepared.task().id(),prepared.ordered(),prepared.shots(),prepared.isDev(),prepared.mix(),prepared.aspectRatio(),prepared.studioLossless()); }
                finally { running.remove(prepared.task().id()); }
            }); }
            catch (RuntimeException ex) {
                running.remove(prepared.task().id());
                tasks.updateStatus(prepared.task().id(),"FAILED","COMPOSE_FAILED","合成未能进入队列，请重新提交",clock.instant());
                audio.release(prepared.task().id());
            }
        }
    }
    boolean running(long taskId) { return running.contains(taskId); }

    /** Called under the owned project transaction, after exact Studio candidate validation. */
    Prepared prepareStudio(long userId,long projectId,String key,List<CandidateRow> ordered,List<ShotRow> shots,String aspectRatio) {
        return prepareStudioSources(userId,projectId,key,ordered.stream().map(MediaClip::candidate).toList(),shots,aspectRatio);
    }
    /** Local owned media needs no fabricated generation candidate or source task. */
    Prepared prepareStudioSources(long userId,long projectId,String key,List<MediaClip> ordered,List<ShotRow> shots,String aspectRatio) {
        Instant now=clock.instant();var taskId=new GeneratedId();
        taskCreation.create(taskId,new TaskRow(0,userId,projectId,null,"COMPOSE","RUNNING",key,null,null,null,null,null,
                0,1,null,null,null,null,false,now,now),now);
        var message=new GeneratedId();
        projectMapper.insertMessage(message,projectId,"AGENT","TASK","正在合成当前全部分镜（不调用模型、不扣积分）。",
                json.writeValueAsString(new TaskCard(taskId.value())),null,"DONE",now);
        tasks.link(taskId.value(),message.value(),null,null,null,now);
        Mix mix=audio.configured(projectId)?audio.snapshot(userId,projectId,taskId.value()):soundtrack(userId,projectId,taskId.value(),shots);
        mix=generatedVoice(userId,projectId,null,taskId.value(),shots,ordered,mix);
        for(var candidate:ordered)audio.pin(taskId.value(),candidate.objectId());
        return new Prepared(tasks.find(taskId.value()).orElseThrow(),List.copyOf(ordered),List.copyOf(shots),false,mix,aspectRatio,true);
    }

    private Prepared prepare(long userId,long projectId,String idempotencyKey) {
        return prepare(userId, projectId, idempotencyKey, null, null);
    }

    private Prepared prepare(long userId,long projectId,String idempotencyKey,Long automaticPlanId,Long sourceTaskId) {
        projectMapper.lock(projectId).filter(p -> p.userId()==userId).orElseThrow(BusinessException::notFound);
        String key = "compose:" + projectId + ":" + idempotencyKey;
        var existing = tasks.findByKey(userId, key);
        if (existing.isPresent() && (sourceTaskId == null || !"RUNNING".equals(existing.get().status())
                || running.contains(existing.get().id()))) {
            return new Prepared(existing.get(),null,null,false,null,null);
        }
        PlanRow plan = automaticPlanId == null ? plans.versions(userId, projectId).stream().filter(p -> "CONFIRMED".equals(p.status())).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "还没有已确认的方案"))
                : plans.detail(userId, automaticPlanId).plan();
        if (plan.projectId() != projectId || !"CONFIRMED".equals(plan.status())) throw BusinessException.notFound();
        List<ShotRow> shots = plans.detail(userId, plan.id()).shots();
        List<CandidateRow> available;
        if (sourceTaskId == null) available = candidates.selectedForCompose(projectId);
        else {
            var source = tasks.find(sourceTaskId).orElseThrow(BusinessException::notFound);
            if (source.userId() != userId || !Long.valueOf(projectId).equals(source.projectId())
                    || !Long.valueOf(plan.id()).equals(source.planVersionId()) || !"SUCCEEDED".equals(source.status())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "自动合成的生成任务尚未完整交付");
            }
            var stepShots = tasks.steps(sourceTaskId).stream().filter(s -> "VIDEO".equals(s.stepType()) && "SUCCEEDED".equals(s.status()))
                    .collect(Collectors.toMap(s -> s.id(), s -> s.shotId()));
            available = tasks.candidatesByTask(sourceTaskId).stream().filter(c -> "VIDEO".equals(c.kind())
                    && c.userId() == userId && c.projectId() == projectId && c.stepId() != null && stepShots.containsKey(c.stepId())
                    && c.objectId() != null && (existing.isPresent() || "SAVED".equals(c.status()) || "AVAILABLE".equals(c.status()) && c.expiresAt().isAfter(clock.instant()))
                    && shots.stream().anyMatch(s -> Long.valueOf(s.id()).equals(stepShots.get(c.stepId())) && Integer.valueOf(s.shotNo()).equals(c.shotNo())))
                    .toList();
        }
        Map<Integer, CandidateRow> chosen = available.stream()
                .collect(Collectors.toMap(CandidateRow::shotNo, Function.identity(), (a, b) -> b));
        List<Integer> missing = shots.stream().map(ShotRow::shotNo).filter(n -> !chosen.containsKey(n)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "以下镜头尚未选定视频：" + missing, new MissingShots(missing));
        }
        List<CandidateRow> ordered = shots.stream().map(s -> chosen.get(s.shotNo())).toList();
        if (sourceTaskId!=null && quality!=null && quality.byTask(sourceTaskId).stream().anyMatch(r->!java.util.Set.of("PASS","ACCEPTED").contains(r.state())))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"镜头内容验收尚未通过，不能自动合成");
        Instant now = clock.instant();
        if (existing.isPresent()) {
            long taskId = existing.get().id();
            Mix mix = compositionMix(userId,projectId,taskId,sourceTaskId,shots);
            mix=generatedVoice(userId,projectId,sourceTaskId,taskId,shots,ordered.stream().map(MediaClip::candidate).toList(),mix);
            for (var candidate : ordered) audio.pin(taskId, candidate.objectId());
            return new Prepared(existing.get(),ordered.stream().map(MediaClip::candidate).toList(),shots,ordered.stream().allMatch(CandidateRow::isDev),mix,plan.aspectRatio());
        }
        GeneratedId taskId = new GeneratedId();
        boolean isDev = ordered.stream().allMatch(CandidateRow::isDev);
        taskCreation.create(taskId, new TaskRow(0, userId, projectId, null, "COMPOSE", "RUNNING", key, plan.id(), null, null, null,
                null, 0, 1, null, null, null, null, isDev, now, now), now);
        GeneratedId message = new GeneratedId();
        projectMapper.insertMessage(message, projectId, "AGENT", "TASK", "正在合成成片（不调用模型、不扣积分）。",
                json.writeValueAsString(new TaskCard(taskId.value())), null, "DONE", now);
        tasks.link(taskId.value(), message.value(), null, null, null, now);
        Mix mix=compositionMix(userId,projectId,taskId.value(),sourceTaskId,shots);
        mix=generatedVoice(userId,projectId,sourceTaskId,taskId.value(),shots,ordered.stream().map(MediaClip::candidate).toList(),mix);
        for (var candidate:ordered) audio.pin(taskId.value(),candidate.objectId());
        return new Prepared(tasks.find(taskId.value()).orElseThrow(),ordered.stream().map(MediaClip::candidate).toList(),shots,isDev,mix,plan.aspectRatio());
    }

    private void run(long userId, long projectId, long taskId, List<MediaClip> ordered, List<ShotRow> shots,
            boolean isDev, Mix mix,String aspectRatio,boolean studioLossless) {
        Path dir = properties.dataPath().resolve("temporary").resolve("compose").resolve(String.valueOf(taskId));
        Process process=null;
        try {
            Files.createDirectories(dir);
            List<ComposeCommand.Clip> clips = new ArrayList<>();
            List<com.vimix.audio.model.AudioModels.Cue> aligned=new ArrayList<>(mix.subtitles());
            long at=0;
            for (int i = 0; i < ordered.size(); i++) {
                var object=storage.object(ordered.get(i).objectId());
                Path file = storage.path(object);
                ShotRow shot = shots.get(i);
                String subtitle = ComposeCommand.subtitleText(shot.subtitle(), shot.copyText());
                var execution=com.vimix.workbench.model.VideoExecution.read(shot.executionJson());
                if (!mix.replacePlanSubtitles() && subtitle!=null && execution!=null && !execution.speech().isEmpty()
                        && com.vimix.workbench.model.VideoExecution.normalized(subtitle).equals(com.vimix.workbench.model.VideoExecution.normalized(shot.copyText()))) {
                    List<com.vimix.audio.model.AudioModels.Cue> measured=new ArrayList<>();
                    var cached=transcripts==null || execution.speech().stream().noneMatch(c->"NATIVE".equals(c.source()))
                            ? null : transcripts.cached(userId,object.id());
                    if (cached!=null && cached.available()) for (var segment:cached.segments()) {
                        if (segment.startSec()==null || segment.endSec()==null || !Double.isFinite(segment.startSec()) || !Double.isFinite(segment.endSec())) continue;
                        long begin=Math.max(0,Math.round(segment.startSec()*1000)),end=Math.min(shot.durationMs(),Math.round(segment.endSec()*1000));
                        if (end>begin) measured.add(new com.vimix.audio.model.AudioModels.Cue(begin,end,segment.text()));
                    }
                    aligned.addAll(ComposeCommand.speechCues(execution,at,mix,measured));
                    subtitle=null;
                }
                // 所有音轨按方案的项目时间定位；短片补末帧，长片裁切，防止各镜小误差累计导致口播错位。
                double seconds=shot.durationMs()>0 ? shot.durationMs()/1000.0 : duration(file,1);
                clips.add(new ComposeCommand.Clip(file,seconds,hasAudio(file),subtitle,execution==null ? List.of() : execution.effects()));
                at+=Math.round(seconds*1000);
            }
            mix=new Mix(mix.originalVolume(),mix.tracks(),List.copyOf(aligned),mix.replacePlanSubtitles());
            if (ComposeCommand.hasSubtitles(clips) || !mix.subtitles().isEmpty()) {
                Files.writeString(dir.resolve(ComposeCommand.SUBTITLE_FILE), ComposeCommand.ass(clips,mix,aspectRatio), StandardCharsets.UTF_8);
            }
            Path out = dir.resolve("composed.mp4");
            List<String> cmd = ComposeCommand.build(properties.ffmpegTool("ffmpeg"), clips, mix, out,aspectRatio,studioLossless);
            Path error=dir.resolve("ffmpeg.log");
            process = new ProcessBuilder(cmd).directory(dir.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(error.toFile()).start();
            if (!process.waitFor(600, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("FFmpeg 合成失败或超时");
            }
            ObjectRow object;
            try (InputStream in = Files.newInputStream(out)) {
                object = storage.commit(userId, Scope.TEMPORARY, storage.stage(in, 4L * 1024 * 1024 * 1024));
            }
            candidates.addComposed(userId, projectId, taskId, object, isDev);
            tasks.updateProgress(taskId, 1, 1, clock.instant());
            tasks.updateStatus(taskId, "SUCCEEDED", null, null, clock.instant());
        } catch (IOException | RuntimeException ex) {
            log.warn("合成失败 task={}：{}", taskId, ex.getMessage());
            tasks.updateStatus(taskId, "FAILED", "COMPOSE_FAILED", "合成失败，可重新合成；不会重新生成镜头", clock.instant());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            tasks.updateStatus(taskId, "FAILED", "COMPOSE_FAILED", "合成被中断", clock.instant());
        } finally {
            if (process!=null && process.isAlive()) process.destroyForcibly();
            try { audio.release(taskId); }
            catch (RuntimeException ex) { log.warn("合成输入清理暂未完成 task={}",taskId); }
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (IOException ignored) {
                // 临时目录清理失败不影响结果
            }
        }
    }

    /** 只读取本次源任务实际交付的配音及冻结时码，不把旧轮次或项目当前候选混入。 */
    private Mix generatedVoice(long userId,long projectId,Long sourceTaskId,long composeTaskId,List<ShotRow> shots,List<MediaClip> ordered,Mix base) {
        if (generationInputs==null) return base;
        List<MixTrack> tracks=new ArrayList<>(base.tracks());
        long at=0;
        for (int index=0;index<shots.size();index++) {
            var shot=shots.get(index);
            Long selectedTask=sourceTaskId==null ? ordered.get(index).sourceTaskId() : sourceTaskId;
            if(selectedTask==null){at+=shot.durationMs();continue;}
            var sourceSteps=tasks.steps(selectedTask);
            var candidates=tasks.candidatesByTask(selectedTask);
            var execution=com.vimix.workbench.model.VideoExecution.read(shot.executionJson());
            long expected=execution==null ? 0 : execution.speech().stream().filter(c->"SYNTHESIZED".equals(c.source())).count();
            long delivered=sourceSteps.stream().filter(s->"SPEECH".equals(s.stepType()) && Long.valueOf(shot.id()).equals(s.shotId())).count();
            if (delivered<expected) throw new BusinessException(ErrorCode.BAD_REQUEST,"镜头 "+shot.shotNo()+" 的独立配音尚未交付，请生成该镜配音后再合成");
            for (var step:sourceSteps) if ("SPEECH".equals(step.stepType()) && Long.valueOf(shot.id()).equals(step.shotId())) {
                var input=generationInputs.find(step.id()).orElseThrow();
                var cue=json.readValue(input.executionJson(),com.vimix.workbench.model.VideoExecution.Speech.class);
                var candidate=candidates.stream().filter(c->c.userId()==userId && c.projectId()==projectId
                        && Long.valueOf(step.id()).equals(c.stepId()) && "AUDIO".equals(c.kind())).findFirst().orElseThrow();
                var object=speechTiming!=null ? speechTiming.source(tasks.find(selectedTask).orElseThrow(),step) : storage.object(candidate.objectId());
                if(speechTiming!=null) object=speechTiming.effective(tasks.find(selectedTask).orElseThrow(),step,object);
                if (object.ownerUserId()!=userId || !SpeechTimingService.fits(cue.endMs()-cue.startMs(),object.durationMs()))
                    throw new BusinessException(ErrorCode.BAD_REQUEST,SpeechTimingService.message(shot.shotNo(),cue.endMs()-cue.startMs(),object.durationMs()));
                long start=at+cue.startMs(),end=at+cue.endMs();
                if (base.tracks().stream().anyMatch(t->"VOICE".equals(t.kind()) && t.projectStartMs()<end && t.projectEndMs()>start))
                    throw new BusinessException(ErrorCode.BAD_REQUEST,"手动口播音轨与镜头 "+shot.shotNo()+" 的独立配音重叠，请保留一套声音后再合成");
                audio.pin(composeTaskId,object.id());
                boolean onScreen="DIALOGUE".equals(cue.kind());
                tracks.add(new MixTrack(storage.path(object),onScreen ? "DUB" : "NARRATION_DUB",0,object.durationMs(),start,
                        onScreen ? end : Math.min(end,start+object.durationMs()),1,false,0,0));
            }
            at+=shot.durationMs();
        }
        return new Mix(base.originalVolume(),List.copyOf(tracks),base.subtitles(),base.replacePlanSubtitles());
    }
    /**
     * 画布里的声音替换：口播／背景音乐用音频素材替换时混入成片；替换或去掉原音乐、换口播时，各镜原声压低为环境声。
     * 素材已删除时明确提示重新选择，不输出缺失音轨的成片。
     */
    private Mix compositionMix(long userId,long projectId,long taskId,Long sourceTaskId,List<ShotRow> shots) {
        if(sourceTaskId!=null&&sourceAudio!=null){
            var source=tasks.find(sourceTaskId).orElseThrow(BusinessException::notFound);
            var frozen=sourceAudio.frozenMix(source,taskId); // Validates even a GENERATED_NATIVE policy before using current settings.
            if(frozen!=null)return frozen;
        }
        return audio.configured(projectId)?audio.snapshot(userId,projectId,taskId):soundtrack(userId,projectId,taskId,shots);
    }
    private Mix soundtrack(long userId,long projectId,long taskId,List<ShotRow> shots) {
        List<MixTrack> tracks=new ArrayList<>();
        boolean musicRemoved=false;
        long total=shots.stream().mapToLong(ShotRow::durationMs).sum();
        var bindings=canvas.effectiveBindings(userId,projectId);
        for (ElementBindingRow binding:bindings) {
            if ("REMOVE".equals(binding.action()) && "MUSIC".equals(binding.elementType())) musicRemoved=true;
            if (!"REPLACE".equals(binding.action()) || binding.assetId()==null
                    || !java.util.Set.of("VOICE","MUSIC","SFX").contains(binding.elementType())) continue;
            var asset=assets.get(userId,binding.assetId());
            if (!"AUDIO".equals(asset.assetType()) || asset.objectId()==null) throw new BusinessException(ErrorCode.BAD_REQUEST,"画布声音素材不是有效音频");
            var object=storage.object(asset.objectId());
            if (object.durationMs()==null || object.durationMs()<=0 || !storage.exists(object)) throw new BusinessException(ErrorCode.BAD_REQUEST,"画布声音素材已不可用，请重新选择");
            String kind=binding.elementType(); boolean music="MUSIC".equals(kind);
            long length=music ? total : Math.min(total,object.durationMs());
            tracks.add(new MixTrack(storage.path(object),kind,0,object.durationMs(),0,length,
                    music ? .25 : 1,music,0,0));
            audio.pin(taskId,object.id());
        }
        Mix retained=referenceSoundtrack(userId,projectId,taskId,shots);
        if(retained!=null)return retained;
        double original=tracks.isEmpty() ? musicRemoved ? .15 : 1 : .25;
        return new Mix(original,List.copyOf(tracks),List.of());
    }

    /** A reference soundtrack is one mixed source, not separable music/voice.
     * Preserve it only when all sound elements remain unchanged, and never mix
     * it over explicit replacement/removal or independent generated speech. */
    private Mix referenceSoundtrack(long userId,long projectId,long taskId,List<ShotRow> shots){
        return sourceAudio==null?null:sourceAudio.currentMix(userId,projectId,taskId,shots);
    }

    private double duration(Path file, double fallback) {
        String out = probe(file, List.of("-show_entries", "format=duration"));
        try {
            double value = Double.parseDouble(out.trim());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException ex) {
            return fallback > 0 ? fallback : 1;
        }
    }

    private boolean hasAudio(Path file) {
        return !probe(file, List.of("-select_streams", "a", "-show_entries", "stream=index")).isBlank();
    }

    private String probe(Path file, List<String> args) {
        List<String> cmd = new ArrayList<>(List.of(properties.ffmpegTool("ffprobe"), "-v", "error"));
        cmd.addAll(args);
        cmd.addAll(List.of("-of", "csv=p=0", file.toString()));
        Process process=null; Path output=null;
        try {
            Path folder=properties.dataPath().resolve("temporary").resolve("compose-probe"); Files.createDirectories(folder);
            output=Files.createTempFile(folder,"probe-",".txt");
            process = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(output.toFile()).start();
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue()!=0 || Files.size(output)>1024*1024) return "";
            return Files.readString(output,StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "";
        } finally {
            if (process!=null && process.isAlive()) process.destroyForcibly();
            if (output!=null) try { Files.deleteIfExists(output); } catch (IOException ignored) { }
        }
    }
}
