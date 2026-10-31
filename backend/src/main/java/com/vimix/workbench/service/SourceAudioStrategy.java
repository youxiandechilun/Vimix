package com.vimix.workbench.service;

import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.mapper.AudioMapper;
import com.vimix.audio.model.AudioModels.*;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.common.web.*;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.SourceAudioStrategyMapper;
import com.vimix.workbench.mapper.SourceAudioStrategyMapper.Row;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** The final audio strategy is frozen before generation and shared by review and composition. */
@Service
public class SourceAudioStrategy {
    private static final Set<String> SOUND=Set.of("VOICE","MUSIC","SFX");
    private final SourceAudioStrategyMapper mapper;
    private final ElementCanvasService canvas;
    private final ReferenceService references;
    private final StorageService storage;
    private final AudioTimelineService audio;
    private final AudioMapper timelines;
    private final VideoQualityMedia media;
    private final TranscriptService transcripts;
    private final PlanService plans;
    private final JsonMapper json;
    private final Clock clock;
    record Choice(String mode,Long referenceId,ObjectRow object,long total,String fingerprint) { }
    public SourceAudioStrategy(SourceAudioStrategyMapper mapper,ElementCanvasService canvas,ReferenceService references,StorageService storage,
        AudioTimelineService audio,AudioMapper timelines,VideoQualityMedia media,TranscriptService transcripts,PlanService plans,JsonMapper json,Clock clock) {
        this.mapper=mapper;this.canvas=canvas;this.references=references;this.storage=storage;this.audio=audio;this.timelines=timelines;
        this.media=media;this.transcripts=transcripts;this.plans=plans;this.json=json;this.clock=clock;
    }
    public void freeze(long userId,long projectId,long taskId,long planId,List<ShotRow> shots) {
        var choice=choose(userId,projectId,shots);long at=0;var windows=new LinkedHashMap<String,Object>();
        for(var shot:shots){windows.put(Long.toString(shot.id()),List.of(at,at+shot.durationMs()));at+=shot.durationMs();}
        var object=choice.object();
        var row=new Row(taskId,userId,projectId,planId,choice.mode(),choice.referenceId(),object==null?null:object.id(),object==null?null:object.sha256(),
            object==null?0:Math.min(choice.total(),object.durationMs()),choice.total(),choice.fingerprint(),json.writeValueAsString(windows));
        if(mapper.insert(row,clock.instant())!=1)throw new IllegalStateException("原声音频策略未保存");
        if(object!=null)audio.pin(taskId,object.id());
    }
    /** Rework may regroup shots, but its new per-shot windows must refer to the same approved global soundtrack. */
    public void inherit(TaskRow source,TaskRow target) {
        if(source.userId()!=target.userId()||!Objects.equals(source.projectId(),target.projectId())||target.planVersionId()==null)throw BusinessException.notFound();
        var row=validated(source);if(row==null)return;
        if(mapper.find(target.userId(),target.id()).isEmpty())freeze(target.userId(),target.projectId(),target.id(),target.planVersionId(),plans.detail(target.userId(),target.planVersionId()).shots());
        var child=validated(target);
        if(child==null||!row.mode().equals(child.mode())||!Objects.equals(row.referenceId(),child.referenceId())||!Objects.equals(row.sourceObjectId(),child.sourceObjectId())
            ||!Objects.equals(row.sourceSha256(),child.sourceSha256())||row.sourceEndMs()!=child.sourceEndMs()||row.totalDurationMs()!=child.totalDurationMs()
            ||!row.policyFingerprint().equals(child.policyFingerprint()))throw changed();
    }
    public String finalAudioEvidence(TaskRow task,StepRow step,VideoExecution execution,String expected) {
        var row=validated(task);if(row==null||!"REFERENCE_ORIGINAL".equals(row.mode()))return null;
        if(execution!=null&&execution.speech().stream().anyMatch(c->"SYNTHESIZED".equals(c.source())))throw changed();
        var window=json.readTree(row.windowsJson()).path(Long.toString(step.shotId()));
        if(!window.isArray()||window.size()!=2)throw changed();
        long start=window.get(0).asLong(),end=window.get(1).asLong();var object=source(row);
        if(!VideoExecution.normalized(expected).isBlank()) {
            var transcript=transcripts.transcribe(task.userId(),object.id(),storage.path(object),true,object.durationMs(),null);
            if(!transcript.available())throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,"保留的原参考台词尚未转写核对，不能确认本镜对白");
            if(transcript.segments().stream().anyMatch(s->s.startSec()==null||s.endSec()==null))throw new BusinessException(ErrorCode.BAD_REQUEST,"原参考台词缺少分句时间，不能核对本镜对白");
            String actual=String.join("",transcript.segments().stream().filter(s->s.endSec()*1000>start&&s.startSec()*1000<Math.min(end,row.sourceEndMs())).map(s->s.text()).toList());
            if(!GenerationQualityService.sameSpeech(expected,actual))throw new AudioMismatch("保留原参考的实际台词与确认原文不匹配：确认『"+expected+"』，识别『"+actual+"』");
        }
        return "已冻结最终声音策略：REFERENCE_ORIGINAL。所有生成视频原生音轨在最终合成中的音量严格为0；其音乐、音效或人声不会进入成片，不能以被舍弃的音轨判定最终AUDIO失败。"
            +"最终仅使用用户保留的原参考混合音轨，原文件SHA256="+row.sourceSha256()+"；源区间0—"+row.sourceEndMs()+"ms，本镜项目区间"+start+"—"+end+"ms，原音量1、不循环。"
            +(!VideoExecution.normalized(expected).isBlank()?"本镜原参考台词已按实际转写核对通过。":"此证据证明选用音轨与原参考一致，不声称原参考没有音乐或已分离音乐/环境声。")
            +"AUDIO按上述最终音轨选用与时序证据判断；身份、动作、构图及实际画内讲话行为仍须检查，不能因此自动通过其他检查。";
    }
    public Mix frozenMix(TaskRow generation,long composeTaskId) {
        var row=validated(generation);if(row==null||!"REFERENCE_ORIGINAL".equals(row.mode()))return null;
        var object=source(row);audio.pin(composeTaskId,object.id());
        return new Mix(0,List.of(new MixTrack(storage.path(object),"REFERENCE_ORIGINAL",0,row.sourceEndMs(),0,row.totalDurationMs(),1,false,0,0)),List.of());
    }
    public boolean frozen(TaskRow task){return mapper.find(task.userId(),task.id()).isPresent();}
    /** Compatibility for a manual composition of pre-existing clips; new automatic tasks always use frozenMix. */
    public Mix currentMix(long userId,long projectId,long composeTaskId,List<ShotRow> shots) {
        var choice=choose(userId,projectId,shots);if(choice.object()==null)return null;
        var object=choice.object();audio.pin(composeTaskId,object.id());
        return new Mix(0,List.of(new MixTrack(storage.path(object),"REFERENCE_ORIGINAL",0,Math.min(choice.total(),object.durationMs()),0,choice.total(),1,false,0,0)),List.of());
    }
    private Row validated(TaskRow task) {
        var row=mapper.find(task.userId(),task.id()).orElse(null);if(row==null)return null;
        if(!Objects.equals(task.projectId(),row.projectId())||!Objects.equals(task.planVersionId(),row.planId()))throw BusinessException.notFound();
        var shots=plans.detail(task.userId(),row.planId()).shots();
        if(!row.policyFingerprint().equals(choose(task.userId(),row.projectId(),shots).fingerprint()))throw changed();
        if("REFERENCE_ORIGINAL".equals(row.mode()))source(row);
        return row;
    }
    private ObjectRow source(Row row) {
        var object=storage.object(row.sourceObjectId());
        if(object.ownerUserId()!=row.userId()||!"REFERENCE".equals(object.scope())||!"VIDEO".equals(object.kind().name())
            ||!Objects.equals(object.sha256(),row.sourceSha256())||object.durationMs()==null||object.durationMs()<row.sourceEndMs()||!storage.exists(object))throw changed();
        return object;
    }
    private Choice choose(long userId,long projectId,List<ShotRow> shots) {
        long total=shots.stream().mapToLong(ShotRow::durationMs).sum();var current=new LinkedHashMap<String,Object>();current.put("totalDurationMs",total);
        var settings=timelines.settings(projectId);current.put("timelineSettings",settings.orElse(null));current.put("timelineTracks",timelines.tracks(projectId));
        var bindings=canvas.effectiveBindings(userId,projectId);current.put("soundBindings",bindings.stream().filter(b->SOUND.contains(b.elementType())).toList());
        var view=canvas.view(userId,projectId);var elements=view==null?List.<ElementCanvasService.ElementView>of():view.elements().stream().filter(e->SOUND.contains(e.element().type())).toList();
        current.put("soundElements",elements.stream().map(e->{var item=new LinkedHashMap<String,Object>();item.put("id",e.element().id());item.put("type",e.element().type());item.put("action",e.action());
            if(e.replacement()!=null){var replacement=new LinkedHashMap<String,Object>();replacement.put("kind",e.replacement().kind());replacement.put("id",e.replacement().id());replacement.put("text",e.replacement().text());item.put("replacement",replacement);}return item;}).toList());
        current.put("referenceId",view==null?null:view.referenceId());
        boolean synth=shots.stream().map(s->VideoExecution.read(s.executionJson())).filter(Objects::nonNull).flatMap(e->e.speech().stream()).anyMatch(c->"SYNTHESIZED".equals(c.source()));current.put("synthetic",synth);
        ObjectRow object=null;Long referenceId=null;
        if(total>0&&settings.isEmpty()&&!synth&&bindings.stream().noneMatch(b->SOUND.contains(b.elementType())&&!"KEEP".equals(b.action()))
            &&view!=null&&"REFERENCE".equals(view.source())&&view.referenceId()!=null&&elements.stream().allMatch(e->"KEEP".equals(e.action()))) {
            var reference=references.get(userId,view.referenceId());if(reference.userId()!=userId||reference.isDev())throw BusinessException.notFound();
            if(reference.mediaObjectId()!=null&&"FETCHED".equals(reference.mediaStatus())) {
                var candidate=storage.object(reference.mediaObjectId());
                if(candidate.ownerUserId()!=userId||!"REFERENCE".equals(candidate.scope())||!"VIDEO".equals(candidate.kind().name()))throw BusinessException.notFound();
                if(candidate.durationMs()==null||candidate.durationMs()<=0||!storage.exists(candidate))throw new BusinessException(ErrorCode.BAD_REQUEST,"参考视频的原声文件不可用，请重新获取参考视频");
                if(media.hasAudio(storage.path(candidate))){object=candidate;referenceId=reference.id();}
            }
        }
        String mode=object==null?"GENERATED_NATIVE":"REFERENCE_ORIGINAL";current.put("mode",mode);current.put("objectId",object==null?null:object.id());current.put("sourceHash",object==null?null:object.sha256());
        return new Choice(mode,referenceId,object,total,hash(current));
    }
    private String hash(Object value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(value).getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private static BusinessException changed(){return new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"声音设置或原参考音轨已变化，原生成结果保留，请按当前声音策略重新生成或合成");}
    public static class AudioMismatch extends BusinessException { public AudioMismatch(String message){super(ErrorCode.BAD_REQUEST,message);} }
}
