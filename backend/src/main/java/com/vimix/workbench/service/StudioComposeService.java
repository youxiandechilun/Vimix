package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.nio.file.Path;
import com.vimix.asset.service.StorageService;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.audio.model.AudioModels.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Compose the full current Studio film, including videos delivered by different retry batches. */
@Service
public class StudioComposeService {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(StudioComposeService.class);
    private static final int LOSSLESS_RGB_SNAPSHOT = 3;
    public record Item(String shotId,Long candidateId,Long assetId) { public Item(String shotId,Long candidateId){this(shotId,candidateId,null);} }
    public record Request(long expectedRevision,String idempotencyKey,List<Item> items) { }
    public record FrozenClip(String studioShotId,Long candidateId,Long assetId,long objectId,ShotRow shot) { }
    public record FrozenTrack(long objectId,String kind,long sourceStartMs,long sourceEndMs,long projectStartMs,long projectEndMs,
            double volume,boolean loop,long fadeInMs,long fadeOutMs) { }
    public record FrozenMix(double originalVolume,List<FrozenTrack> tracks,List<Cue> subtitles,boolean replacePlanSubtitles) { }
    public record FrozenInput(int version,List<FrozenClip> clips,FrozenMix mix) { }
    private final ProjectMapper projects;
    private final CreationStudioMapper documents;
    private final StudioCompositionMapper inputs;
    private final StudioVideoBindingService bindings;
    private final TaskMapper tasks;
    private final PlanService plans;
    private final CandidateMediaAccess media;
    private final ComposeService compose;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private final Clock clock;
    private final StorageService storage;
    private final AudioTimelineService audio;
    private final AssetMapper assets;
    public StudioComposeService(ProjectMapper projects,CreationStudioMapper documents,StudioCompositionMapper inputs,
            StudioVideoBindingService bindings,TaskMapper tasks,PlanService plans,CandidateMediaAccess media,
            ComposeService compose,TransactionTemplate transactions,JsonMapper json,Clock clock,StorageService storage,AudioTimelineService audio,AssetMapper assets){
        this.projects=projects;this.documents=documents;this.inputs=inputs;this.bindings=bindings;this.tasks=tasks;this.plans=plans;
        this.media=media;this.compose=compose;this.transactions=transactions;this.json=json;this.clock=clock;this.storage=storage;this.audio=audio;this.assets=assets;
    }
    public TaskRow compose(long userId,long projectId,Request request){
        validate(request);
        var prepared=transactions.execute(tx->prepare(userId,projectId,request));
        compose.queue(userId,projectId,prepared);
        return tasks.find(prepared.task().id()).orElseThrow(BusinessException::notFound);
    }
    private ComposeService.Prepared prepare(long userId,long projectId,Request request){
        projects.lock(projectId).filter(p->p.userId()==userId&&"STUDIO".equals(p.workspace())).orElseThrow(BusinessException::notFound);
        String fingerprint=requestFingerprint(request.expectedRevision(),request.items());
        var existing=inputs.existing(userId,projectId,request.idempotencyKey());
        if(existing.isPresent()){
            if(!fingerprint.equals(existing.get().requestFingerprint()))throw new BusinessException(ErrorCode.VERSION_CONFLICT,"原合成请求已使用其他输入，请先核实原任务");
            var task=tasks.find(existing.get().taskId()).filter(t->t.userId()==userId&&Long.valueOf(projectId).equals(t.projectId())).orElseThrow(BusinessException::notFound);
            return recover(existing.get(),task);
        }
        var row=documents.lock(projectId).orElseThrow(()->bad("请先保存当前分镜"));
        if(row.revision()!=request.expectedRevision())throw new BusinessException(ErrorCode.VERSION_CONFLICT,"创作空间已更新，请同步当前分镜后重试合成");
        var document=bindings.read(row.documentJson());var authored=bindings.shots(document);StudioTargetDuration.validateAuthored(document);String ratio=bindings.ratio(document);
        if(authored.size()!=request.items().size())throw bad("合成必须包含当前全部分镜");
        var ordered=new ArrayList<ComposeService.MediaClip>();var shots=new ArrayList<ShotRow>();var frozen=new ArrayList<FrozenClip>();
        for(int index=0;index<authored.size();index++){
            var item=request.items().get(index);var current=authored.get(index);
            if(!item.shotId().equals(current.get("id")))throw bad("合成顺序与当前分镜不同，请按当前完整分镜重试");
            if(item.assetId()!=null){
                if(!(current.get("videoAssetId") instanceof Number selected)||selected.longValue()!=item.assetId())throw bad("该视频素材未绑定到当前镜头，请同步分镜后重试");
                var object=assetObject(userId,item.assetId());
                int duration=bindings.durationMs(current);validateAssetMedia(object,ratio,duration,index+1);
                var shot=new ShotRow(0,0,index+1,duration,text(current.get("visual")),"","","","LOCAL_VIDEO","",null,false,null);
                ordered.add(new ComposeService.MediaClip(object.id(),null));shots.add(shot);frozen.add(new FrozenClip(item.shotId(),null,item.assetId(),object.id(),shot));continue;
            }
            var candidate=tasks.candidate(userId,item.candidateId()).filter(c->c.projectId()==projectId&&"VIDEO".equals(c.kind())&&!c.isDev()).orElseThrow(BusinessException::notFound);
            var binding=inputs.deliveredBinding(userId,projectId,item.candidateId()).orElseThrow(()->bad("该视频没有当前分镜的有效生成关联，请先生成该镜视频"));
            if(!item.shotId().equals(binding.studioShotId())||!bindings.fingerprint(document,item.shotId()).equals(binding.sourceFingerprint()))
                throw new BusinessException(ErrorCode.VERSION_CONFLICT,"镜头 "+(index+1)+" 的视频与当前分镜不同，请生成更新后的视频");
            var context=tasks.candidateContext(userId,item.candidateId()).filter(c->c.shotId()!=null&&c.shotId()==binding.shotId()&&c.planVersionId()!=null).orElseThrow(BusinessException::notFound);
            var detail=plans.detail(userId,context.planVersionId());
            if(detail.plan().projectId()!=projectId||!ratio.equals(detail.plan().aspectRatio()))throw bad("视频画幅与当前分镜不同");
            var source=detail.shots().stream().filter(s->s.id()==binding.shotId()).findFirst().orElseThrow(BusinessException::notFound);
            int duration=bindings.durationMs(current);if(source.durationMs()!=duration)throw bad("镜头 "+(index+1)+" 的视频时长与当前分镜不同");
            var object=media.resolve(userId,candidate.id());
            if(object.ownerUserId()!=userId||!"VIDEO".equals(object.kind().name()))throw BusinessException.notFound();
            var resolved=new CandidateRow(candidate.id(),candidate.userId(),candidate.projectId(),candidate.taskId(),candidate.stepId(),candidate.shotNo(),candidate.kind(),candidate.title(),object.id(),candidate.textContent(),candidate.status(),candidate.selectedForCompose(),false,candidate.generatedAt(),candidate.expiresAt());
            var shot=new ShotRow(source.id(),source.planVersionId(),index+1,duration,source.visual(),source.copyText(),source.subtitle(),source.audioNote(),source.generationMethod(),source.prompt(),source.sourceRange(),source.needsUpdate(),source.executionJson());
            ordered.add(ComposeService.MediaClip.candidate(resolved));shots.add(shot);frozen.add(new FrozenClip(item.shotId(),candidate.id(),null,object.id(),shot));
        }
        var prepared=compose.prepareStudioSources(userId,projectId,"studio-compose:"+projectId+":"+request.idempotencyKey(),ordered,shots,ratio);
        var snapshot=new FrozenInput(LOSSLESS_RGB_SNAPSHOT,List.copyOf(frozen),freezeMix(prepared.task().id(),prepared.mix()));
        if(inputs.insert(new StudioCompositionMapper.Input(prepared.task().id(),userId,projectId,request.idempotencyKey(),fingerprint,row.revision(),ratio,json.writeValueAsString(snapshot)),clock.instant())!=1)
            throw new IllegalStateException("合成输入快照未保存");
        return prepared;
    }
    /** Recover local composition after a process restart; never reread the current draft, audio settings, or provider. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=5000,initialDelay=5000)
    public void recoverPending(){
        for(var input:inputs.pending())try{
            var prepared=transactions.execute(tx->{
                projects.lock(input.projectId()).filter(p->p.userId()==input.userId()&&"STUDIO".equals(p.workspace())).orElseThrow(BusinessException::notFound);
                var task=tasks.lockTask(input.taskId()).filter(t->t.userId()==input.userId()&&Long.valueOf(input.projectId()).equals(t.projectId())).orElseThrow(BusinessException::notFound);
                return recover(input,task);
            });
            compose.queue(input.userId(),input.projectId(),prepared);
        }catch(BusinessException invalid){
            transactions.executeWithoutResult(tx->{
                projects.lock(input.projectId()).filter(p->p.userId()==input.userId()).orElseThrow(BusinessException::notFound);
                var task=tasks.lockTask(input.taskId()).orElseThrow(BusinessException::notFound);
                if("RUNNING".equals(task.status())&&!compose.running(task.id())){
                    tasks.updateStatus(task.id(),"FAILED","COMPOSE_FAILED","原合成输入已不可用，片段仍保留；请按当前分镜重新合成",clock.instant());audio.release(task.id());
                }
            });
        }catch(RuntimeException transientFailure){log.warn("稍后核实工坊原合成任务 task={}",input.taskId(),transientFailure);}
    }
    private ComposeService.Prepared recover(StudioCompositionMapper.Input input,TaskRow task){
        if(!"RUNNING".equals(task.status())||compose.running(task.id()))return new ComposeService.Prepared(task,null,null,false,null,null);
        // A crash may occur between committing the output and marking the task complete.
        for(var delivered:tasks.candidatesByTask(task.id()))if(delivered.userId()==task.userId()&&delivered.projectId()==input.projectId()&&"VIDEO".equals(delivered.kind())&&!delivered.isDev()){
            try{media.resolve(task.userId(),delivered.id());tasks.updateProgress(task.id(),1,1,clock.instant());tasks.updateStatus(task.id(),"SUCCEEDED",null,null,clock.instant());audio.release(task.id());
                return new ComposeService.Prepared(tasks.find(task.id()).orElseThrow(),null,null,false,null,null);
            }catch(BusinessException unavailable){/* A missing output can be rebuilt from its retained, exact local inputs. */}
        }
        FrozenInput snapshot;
        try{snapshot=json.readValue(input.clipsJson(),FrozenInput.class);}catch(RuntimeException malformed){throw bad("原合成快照不可读取");}
        if(snapshot==null||snapshot.version()<1||snapshot.version()>LOSSLESS_RGB_SNAPSHOT||snapshot.clips()==null||snapshot.clips().isEmpty()||snapshot.clips().size()>300||snapshot.mix()==null)throw bad("原合成快照不完整");
        var requested=snapshot.clips().stream().map(c->new Item(c.studioShotId(),c.candidateId(),c.assetId())).toList();
        if(!input.requestFingerprint().equals(requestFingerprint(input.sourceRevision(),requested)))throw bad("原合成顺序快照不匹配");
        var pinned=new HashSet<>(inputs.pinned(task.id()));var ordered=new ArrayList<ComposeService.MediaClip>();var shots=new ArrayList<ShotRow>();
        for(var clip:snapshot.clips()){
            if(clip.assetId()!=null){
                if(clip.candidateId()!=null||clip.shot().shotNo()!=shots.size()+1||clip.shot().planVersionId()!=0||clip.shot().id()!=0)throw bad("原素材合成快照无效");
                var object=pinnedObject(task.userId(),clip.objectId(),"VIDEO",pinned);
                // Resume uses the exact pinned owned object, even if the current draft or asset was later edited/deleted.
                validateAssetMedia(object,input.aspectRatio(),clip.shot().durationMs(),clip.shot().shotNo());
                ordered.add(new ComposeService.MediaClip(object.id(),null));shots.add(clip.shot());continue;
            }
            if(clip.candidateId()==null)throw bad("原合成来源缺失");
            var candidate=tasks.candidate(task.userId(),clip.candidateId()).filter(c->c.projectId()==input.projectId()&&"VIDEO".equals(c.kind())&&!c.isDev()).orElseThrow(BusinessException::notFound);
            var proof=tasks.candidateContext(task.userId(),candidate.id()).filter(c->c.shotId()!=null&&c.shotId()==clip.shot().id()&&c.planVersionId()!=null&&c.planVersionId()==clip.shot().planVersionId()).orElseThrow(BusinessException::notFound);
            if(clip.shot().shotNo()!=shots.size()+1||clip.shot().durationMs()<1||clip.shot().durationMs()>30000||plans.planRow(proof.planVersionId()).projectId()!=input.projectId())throw bad("原合成镜头快照无效");
            var object=pinnedObject(task.userId(),clip.objectId(),"VIDEO",pinned);
            ordered.add(new ComposeService.MediaClip(object.id(),candidate.taskId()));
            shots.add(clip.shot());
        }
        var frozen=snapshot.mix();var tracks=new ArrayList<MixTrack>();
        if(frozen.tracks()==null||frozen.subtitles()==null||frozen.tracks().size()>300)throw bad("原合成声音快照无效");
        for(var track:frozen.tracks()){
            boolean reference="REFERENCE_ORIGINAL".equals(track.kind());
            var object=pinnedObject(task.userId(),track.objectId(),reference?"VIDEO":"AUDIO",pinned);
            if(reference&&!"REFERENCE".equals(object.scope()))throw bad("原参考音轨快照关联无效");
            tracks.add(new MixTrack(storage.path(object),track.kind(),track.sourceStartMs(),track.sourceEndMs(),track.projectStartMs(),track.projectEndMs(),track.volume(),track.loop(),track.fadeInMs(),track.fadeOutMs()));
        }
        return new ComposeService.Prepared(task,List.copyOf(ordered),List.copyOf(shots),false,
                new Mix(frozen.originalVolume(),List.copyOf(tracks),frozen.subtitles(),frozen.replacePlanSubtitles()),input.aspectRatio(),
                snapshot.version()==LOSSLESS_RGB_SNAPSHOT);
    }
    private FrozenMix freezeMix(long taskId,Mix mix){
        var objects=inputs.pinned(taskId).stream().map(storage::object).collect(java.util.stream.Collectors.toMap(o->storage.path(o).toAbsolutePath().normalize(),o->o));
        var tracks=new ArrayList<FrozenTrack>();
        for(var track:mix.tracks()){
            var object=objects.get(track.file().toAbsolutePath().normalize());if(object==null)throw bad("合成声音输入未固定");
            tracks.add(new FrozenTrack(object.id(),track.kind(),track.sourceStartMs(),track.sourceEndMs(),track.projectStartMs(),track.projectEndMs(),track.volume(),track.loop(),track.fadeInMs(),track.fadeOutMs()));
        }
        return new FrozenMix(mix.originalVolume(),List.copyOf(tracks),mix.subtitles(),mix.replacePlanSubtitles());
    }
    private ObjectRow pinnedObject(long userId,long id,String kind,java.util.Set<Long> pinned){
        if(!pinned.contains(id))throw bad("原合成输入已解除固定");var object=storage.object(id);
        if(object.ownerUserId()!=userId||!kind.equals(object.kind().name())||!storage.exists(object))throw bad("原合成文件已不可用");return object;
    }
    private void validate(Request request){
        if(request==null||request.expectedRevision()<1||request.idempotencyKey()==null||!request.idempotencyKey().matches("[A-Za-z0-9_-]{8,64}")
                ||request.items()==null||request.items().isEmpty()||request.items().size()>300)throw bad("合成请求或完整分镜列表无效");
        var ids=new HashSet<String>();var sources=new HashSet<String>();
        for(var item:request.items())if(item==null||item.shotId()==null||item.shotId().isBlank()||item.shotId().length()>100||((item.candidateId()==null)==(item.assetId()==null))
                ||item.candidateId()!=null&&item.candidateId()<1||item.assetId()!=null&&item.assetId()<1
                ||!ids.add(item.shotId())||!sources.add(item.candidateId()!=null?"candidate:"+item.candidateId():"asset:"+item.assetId()))throw bad("合成镜头或视频重复、缺失");
    }
    private String requestFingerprint(long revision,List<Item> items){
        var values=items.stream().map(item->item.assetId()==null?Map.<String,Object>of("shotId",item.shotId(),"candidateId",item.candidateId()):Map.<String,Object>of("shotId",item.shotId(),"assetId",item.assetId())).toList();
        return bindings.hash(Map.of("revision",revision,"items",values));
    }
    private ObjectRow assetObject(long userId,long assetId){
        var asset=assets.find(userId,assetId).filter(a->"VIDEO".equals(a.assetType())&&a.objectId()!=null).orElseThrow(BusinessException::notFound);
        var object=storage.object(asset.objectId());
        if(object.ownerUserId()!=userId||!"PERSISTENT".equals(object.scope())||!"VIDEO".equals(object.kind().name())||!storage.exists(object))throw bad("镜头视频素材已不可用");
        return object;
    }
    private void validateAssetMedia(ObjectRow object,String ratio,int duration,int shotNo){
        if(duration<1||duration>30000||object.durationMs()==null||Math.abs(object.durationMs()-duration)>150)throw bad("镜头 "+shotNo+" 的素材时长与分镜不同，请调整分镜后合成");
        if(object.width()==null||object.height()==null||object.width()<1||object.height()<1)throw bad("视频素材缺少有效画幅信息");
        double actual=(double)object.width()/object.height(),expected="9:16".equals(ratio)?9d/16:16d/9;
        if(Math.abs(actual-expected)>.01)throw bad("镜头 "+shotNo+" 的素材画幅与项目不同");
    }
    private String text(Object value){return value instanceof String s?s:"";}
    private static BusinessException bad(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
}
