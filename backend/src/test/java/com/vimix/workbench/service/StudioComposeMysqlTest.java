package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.*;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.*;
import com.vimix.work.mapper.WorkMapper;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.model.CreationStudioModels.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executor;
import javax.imageio.ImageIO;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** Private MySQL and actual FFmpeg, including two retry batches whose backend shot numbers both start at 1. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StudioComposeMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir static Path data;
    CreationStudioService studio;StudioVideoBindingService bindings;StudioCompositionMapper inputs;
    StudioComposeService service;StorageService storage;VimixProperties props;CandidateMediaAccess media;
    AudioTimelineService audio;ComposeService composer;
    @BeforeAll void studioFixture()throws Exception{
        Path root=Files.isDirectory(Path.of("database"))?Path.of("database"):Path.of("..","database");
        for(String migration:List.of("004_comment_avatar.sql","048_studio_exact_composition.sql","049_generation_method_capacity.sql","052_generation_source_audio.sql"))
            try(var c=jdbc.getDataSource().getConnection();var reader=Files.newBufferedReader(root.resolve("upgrade/"+migration))){
                var runner=new ScriptRunner(c);runner.setLogWriter(null);runner.setStopOnError(true);runner.runScript(reader);
            }
        inputs=mapper(StudioCompositionMapper.class);var documents=mapper(CreationStudioMapper.class);
        bindings=new StudioVideoBindingService(inputs,documents,json,clock);
        props=mock(VimixProperties.class);when(props.dataPath()).thenReturn(data);when(props.candidateTtlHours()).thenReturn(48);
        when(props.ffmpegTool(anyString())).thenAnswer(call->"E:/tools/ffmpeg-9.0.2-essentials_build/bin/"+call.getArgument(0)+".exe");
        storage=new StorageService(mapper(StorageMapper.class),new MediaProbe(props),props,clock);
        var assets=new AssetService(mapper(AssetMapper.class),storage,null,transaction(),clock);
        var studioPlans=proxy(new PlanService(plans,projectService,assets,clock,projects),PlanService.class);
        studio=new CreationStudioService(documents,projects,projectService,studioPlans,assets,json,clock);
        ReflectionTestUtils.setField(studio,"videoBindings",bindings);studio=proxy(studio,CreationStudioService.class);
        var works=new WorkService(mapper(WorkMapper.class),null,null,storage,transaction(),clock);
        media=new CandidateMediaAccess(tasks,storage,works,clock);audio=mock(AudioTimelineService.class);
        doAnswer(call->{jdbc.update("INSERT IGNORE INTO task_audio_input(task_id,object_id) VALUES(?,?)",call.getArgument(0,Long.class),call.getArgument(1,Long.class));return null;}).when(audio).pin(anyLong(),anyLong());
        doAnswer(call->{jdbc.update("DELETE FROM task_audio_input WHERE task_id=?",call.getArgument(0,Long.class));return null;}).when(audio).release(anyLong());
        composer=renderer(Runnable::run);service=service(composer);
    }
    private ComposeService renderer(Executor executor){
        return renderer(executor,mock(ElementCanvasService.class));
    }
    private ComposeService renderer(Executor executor,ElementCanvasService canvas){
        var candidates=new CandidateService(tasks,projects,projectService,planService,null,null,null,storage,props,clock,media,null,null);
        var result=new ComposeService(planService,candidates,tasks,projects,storage,props,executor,json,clock,canvas,mock(AssetService.class),
                new TaskCreationService(tasks,userTasks,projects,transaction()),audio,transaction());
        ReflectionTestUtils.setField(result,"sourceAudio",sourceAudio(canvas));
        return result;
    }
    private SourceAudioStrategy sourceAudio(ElementCanvasService canvas){
        return new SourceAudioStrategy(mapper(SourceAudioStrategyMapper.class),canvas,
            new com.vimix.creator.service.ReferenceService(mapper(com.vimix.creator.mapper.ReferenceMapper.class),null,null,null,null,clock),
            storage,audio,mapper(com.vimix.audio.mapper.AudioMapper.class),new VideoQualityMedia(props),mock(com.vimix.analysis.service.TranscriptService.class),planService,json,clock);
    }
    private StudioComposeService service(ComposeService renderer){return new StudioComposeService(projects,mapper(CreationStudioMapper.class),inputs,bindings,tasks,planService,media,renderer,transaction(),json,clock,storage,audio,mapper(com.vimix.asset.mapper.AssetMapper.class));}
    record Sample(long user,long project,Map<String,Object> document,Document saved,List<Long> candidates,List<Long> plans,long firstFrame){}
    private Sample sample()throws Exception{
        long user=user(),project=project(user).id();jdbc.update("UPDATE project SET workspace='STUDIO' WHERE id=?",project);
        Path frameFile=data.resolve("first-frame-"+project+".png");
        ImageIO.write(new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB),"png",frameFile.toFile());
        ObjectRow frame;
        try(var stream=Files.newInputStream(frameFile)){frame=storage.commit(user,Scope.PERSISTENT,storage.stage(stream,20_000_000));}
        var frameId=new GeneratedId();
        mapper(AssetMapper.class).insert(frameId,new AssetRow(0,user,"IMAGE","镜头首帧",null,frame.id(),null,"UPLOAD",null,clock.instant(),clock.instant()),clock.instant());
        var document=new LinkedHashMap<String,Object>();document.put("schemaVersion",1);document.put("script","两人先后推门");document.put("storyboardSourceScript","两人先后推门");
        document.put("settings",new LinkedHashMap<>(Map.of("aspectRatio","9:16","visualStyle","写实","video",Map.of("referenceMode","all"))));document.put("assets",List.of());
        document.put("shots",List.of(new LinkedHashMap<>(Map.of("id","local-1","durationSeconds",1,"visual","先看门","transition","rebuild","firstFrameAssetId",frameId.value())),
                new LinkedHashMap<>(Map.of("id","local-2","durationSeconds",1,"visual","再推门","transition","rebuild","firstFrameAssetId",frameId.value()))));
        var saved=studio.save(user,project,new SaveDocument(0,document));var candidateIds=new ArrayList<Long>();var planIds=new ArrayList<Long>();
        for(int i=0;i<2;i++){
            var plan=studio.mediaPlan(user,project,new MediaPlan("VIDEO","镜头"+i,"片段","9:16",List.of(),1,1,frameId.value(),saved.revision(),"local-"+(i+1)));
            plans.confirm(plan.plan().id(),clock.instant());planIds.add(plan.plan().id());
            long task=task(user,project,"GENERATE",i==0?"PARTIAL":"SUCCEEDED");jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan.plan().id(),task);
            var step=new GeneratedId();tasks.insertStep(step,task,1,"VIDEO",plan.shots().getFirst().id(),"test");tasks.updateStep(step.value(),"SUCCEEDED",null,null,null,clock.instant());
            Path file=data.resolve("clip-"+task+".mp4");run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-f","lavfi","-i","color=c="+(i==0?"red":"blue")+":s=90x160:r=30:d=1","-c:v","libx264","-pix_fmt","yuv420p",file.toString()));
            ObjectRow object;try(var stream=Files.newInputStream(file)){object=storage.commit(user,Scope.TEMPORARY,storage.stage(stream,20_000_000));}
            var candidate=new GeneratedId();tasks.insertCandidate(candidate,new CandidateRow(0,user,project,task,step.value(),1,"VIDEO","片段",object.id(),null,"AVAILABLE",false,false,clock.instant(),clock.instant().plusSeconds(3600)));candidateIds.add(candidate.value());
        }
        return new Sample(user,project,document,saved,List.copyOf(candidateIds),List.copyOf(planIds),frameId.value());
    }
    private StudioComposeService.Request request(Sample s,String key){return new StudioComposeService.Request(s.saved.revision(),key,List.of(new StudioComposeService.Item("local-1",s.candidates.get(0)),new StudioComposeService.Item("local-2",s.candidates.get(1))));}
    /** Reproduce the late-recovery service's durable receipt without reopening its failed source step. */
    private Sample recoverFirst(Sample s){
        var old=tasks.candidate(s.user,s.candidates.getFirst()).orElseThrow();
        tasks.updateStep(old.stepId(),"FAILED","original-provider-id","MEDIA_RECONCILIATION_EXPIRED","原单位已超时免除，保留失败事实",clock.instant());
        var recovered=new GeneratedId();
        tasks.insertCandidate(recovered,new CandidateRow(0,s.user,s.project,old.taskId(),old.stepId(),old.shotNo(),"VIDEO","找回原片段",old.objectId(),null,"AVAILABLE",false,false,clock.instant(),clock.instant().plusSeconds(3600)));
        var receipts=mapper(GenerationLateRecoveryMapper.class);String claim=UUID.randomUUID().toString();var now=clock.instant();
        receipts.claim(s.user,old.taskId(),old.stepId(),claim,now.plusSeconds(600),now);
        assertEquals(1,receipts.finish(old.stepId(),claim,"RECOVERED",recovered.value(),now,now,"原结果已找回，未新增扣费"));
        return new Sample(s.user,s.project,s.document,s.saved,List.of(recovered.value(),s.candidates.get(1)),s.plans,s.firstFrame);
    }
    @Test void recoveredAndOriginallyDeliveredClipsComposeWithoutChangingFailedSourceOrCreatingGeneration()throws Exception{
        var original=sample();var s=recoverFirst(original);
        var recovered=tasks.candidate(s.user,s.candidates.getFirst()).orElseThrow();var sourceTask=tasks.find(recovered.taskId()).orElseThrow();
        var sourceSteps=tasks.steps(recovered.taskId());var receipt=mapper(GenerationLateRecoveryMapper.class).find(recovered.stepId()).orElseThrow();
        long generations=tasks.byProject(s.project).stream().filter(task->"GENERATE".equals(task.taskType())).count();
        assertTrue(inputs.deliveredBinding(s.user,s.project,original.candidates.getFirst()).isEmpty(),"A different candidate on the failed step is not the recovered delivery");
        var done=service.compose(s.user,s.project,request(s,"recovered-and-delivered"));assertEquals("SUCCEEDED",done.status());
        assertEquals(sourceTask,tasks.find(recovered.taskId()).orElseThrow());assertEquals(sourceSteps,tasks.steps(recovered.taskId()));
        assertEquals(receipt,mapper(GenerationLateRecoveryMapper.class).find(recovered.stepId()).orElseThrow());
        assertEquals(generations,tasks.byProject(s.project).stream().filter(task->"GENERATE".equals(task.taskType())).count());
        var output=storage.object(tasks.candidatesByTask(done.id()).getFirst().objectId());
        assertTrue(Math.abs(output.durationMs()-2000)<100);assertTrue(redDominant(storage.path(output),.2));assertFalse(redDominant(storage.path(output),1.7));
        assertEquals(done.id(),service.compose(s.user,s.project,request(s,"recovered-and-delivered")).id());
    }
    @Test void recoveredBindingRequiresExactReceiptAndOriginalTimedOutProviderRequest()throws Exception{
        var s=recoverFirst(sample());var recovered=tasks.candidate(s.user,s.candidates.getFirst()).orElseThrow();long step=recovered.stepId();
        long before=tasks.byProject(s.project).size();
        for(String mutation:List.of("state='CHECKING'","retrieved_at=NULL","user_id=user_id+100000","task_id=task_id+100000","candidate_id=candidate_id+100000")){
            jdbc.update("UPDATE generation_late_recovery SET "+mutation+" WHERE step_id=?",step);
            assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"invalid-recovery-"+mutation.hashCode())));
            jdbc.update("UPDATE generation_late_recovery SET state='RECOVERED',retrieved_at=UTC_TIMESTAMP(3),user_id=?,task_id=?,candidate_id=? WHERE step_id=?",s.user,recovered.taskId(),recovered.id(),step);
        }
        for(String mutation:List.of("error_code='PROVIDER_FAILED'","provider_task_id=NULL","provider_task_id=' '","status='RUNNING'")){
            jdbc.update("UPDATE task_step SET "+mutation+" WHERE id=?",step);
            assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"invalid-source-"+mutation.hashCode())));
            jdbc.update("UPDATE task_step SET status='FAILED',error_code='MEDIA_RECONCILIATION_EXPIRED',provider_task_id='original-provider-id' WHERE id=?",step);
        }
        assertEquals(before,tasks.byProject(s.project).size(),"Rejected provenance never queues a local render");
    }
    @Test void recoveredResultStillRequiresLiveCandidateAndCurrentAuthoredShot()throws Exception{
        var s=recoverFirst(sample());long id=s.candidates.getFirst();
        jdbc.update("UPDATE candidate SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",id);
        assertEquals(ErrorCode.CANDIDATE_EXPIRED,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"expired-recovery"))).code());
        jdbc.update("UPDATE candidate SET expires_at=UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,status='DISCARDED' WHERE id=?",id);
        assertEquals(ErrorCode.CANDIDATE_EXPIRED,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"discarded-recovery"))).code());
        jdbc.update("UPDATE candidate SET status='AVAILABLE' WHERE id=?",id);
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.compose(user(),s.project,request(s,"foreign-recovery"))).code());
        var changed=bindings.read(json.writeValueAsString(s.document));
        @SuppressWarnings("unchecked")var shots=(List<Map<String,Object>>)changed.get("shots");shots.getFirst().put("visual","修改后的不同剧情");
        var updated=studio.save(s.user,s.project,new SaveDocument(s.saved.revision(),changed));
        var request=new StudioComposeService.Request(updated.revision(),"edited-recovery",request(s,"unused").items());
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request)).code());
        assertEquals(0,tasks.byProject(s.project).stream().filter(task->"COMPOSE".equals(task.taskType())).count());
    }
    private StudioComposeService.Request assetRequest(Sample s,String key,boolean mixed)throws Exception{
        var document=bindings.read(json.writeValueAsString(s.document));
        @SuppressWarnings("unchecked")var shots=(List<Map<String,Object>>)document.get("shots");var items=new ArrayList<StudioComposeService.Item>();
        for(int index=0;index<2;index++)if(mixed&&index==1)items.add(new StudioComposeService.Item("local-2",s.candidates.get(index)));
        else{
            var original=storage.object(tasks.candidate(s.user,s.candidates.get(index)).orElseThrow().objectId());
            ObjectRow object;try(var stream=Files.newInputStream(storage.path(original))){object=storage.commit(s.user,Scope.PERSISTENT,storage.stage(stream,20_000_000));}
            var asset=new GeneratedId();mapper(com.vimix.asset.mapper.AssetMapper.class).insert(asset,new com.vimix.asset.model.AssetRows.AssetRow(0,s.user,"VIDEO","导入镜头",null,object.id(),null,"IMPORT",null,clock.instant(),clock.instant()),clock.instant());
            shots.get(index).put("videoAssetId",asset.value());items.add(new StudioComposeService.Item("local-"+(index+1),null,asset.value()));
        }
        var saved=studio.save(s.user,s.project,new SaveDocument(s.saved.revision(),document));
        return new StudioComposeService.Request(saved.revision(),key,List.copyOf(items));
    }
    @Test void ownedImportedVideosComposeWithoutInventingCandidatesOrGenerationTasksAndKeepOrder()throws Exception{
        var s=sample();var request=assetRequest(s,"owned-assets-film",false);long candidatesBefore=jdbc.queryForObject("SELECT COUNT(*) FROM candidate WHERE user_id=?",Long.class,s.user);
        long generatedBefore=tasks.byProject(s.project).stream().filter(t->"GENERATE".equals(t.taskType())).count();
        var renderer=renderer(Runnable::run);ReflectionTestUtils.setField(renderer,"generationInputs",mock(GenerationInputMapper.class));var service=service(renderer);
        var result=service.compose(s.user,s.project,request);assertEquals("SUCCEEDED",result.status());
        assertEquals(generatedBefore,tasks.byProject(s.project).stream().filter(t->"GENERATE".equals(t.taskType())).count());
        assertEquals(candidatesBefore+1,jdbc.queryForObject("SELECT COUNT(*) FROM candidate WHERE user_id=?",Long.class,s.user),"Only genuine compose output is created");
        var object=storage.object(tasks.candidatesByTask(result.id()).getFirst().objectId());assertTrue(Math.abs(object.durationMs()-2000)<100);assertTrue(redDominant(storage.path(object),.2));assertFalse(redDominant(storage.path(object),1.7));
        assertEquals(result.id(),service.compose(s.user,s.project,request).id());
        var snapshot=json.readTree(inputs.existing(s.user,s.project,request.idempotencyKey()).orElseThrow().clipsJson());assertEquals(3,snapshot.get("version").asInt());assertTrue(snapshot.get("clips").get(0).get("candidateId").isNull());assertEquals(request.items().getFirst().assetId().longValue(),snapshot.get("clips").get(0).get("assetId").asLong());
    }
    @Test void mixedOwnedAssetAndGeneratedCandidateComposeTogether()throws Exception{
        var s=sample();var request=assetRequest(s,"mixed-clip-film",true);var result=service.compose(s.user,s.project,request);assertEquals("SUCCEEDED",result.status());
        var object=storage.object(tasks.candidatesByTask(result.id()).getFirst().objectId());assertTrue(redDominant(storage.path(object),.2));assertFalse(redDominant(storage.path(object),1.7));
    }
    @Test void oldCandidateOnlyVersionOneSnapshotStillResumesWithOriginalFingerprint()throws Exception{
        var s=sample();var queue=new ArrayList<Runnable>();var started=service(renderer(queue::add)).compose(s.user,s.project,request(s,"legacy-v1-film"));
        var input=inputs.existing(s.user,s.project,"legacy-v1-film").orElseThrow();
        @SuppressWarnings("unchecked")var saved=json.readValue(input.clipsJson(),Map.class);saved.put("version",1);
        for(var clip:(List<?>)saved.get("clips"))((Map<?,?>)clip).remove("assetId");
        jdbc.update("UPDATE project_studio_compose_input SET clips_json=? WHERE task_id=?",json.writeValueAsString(saved),started.id());
        service(renderer(Runnable::run)).recoverPending();assertEquals("SUCCEEDED",tasks.find(started.id()).orElseThrow().status());
        assertEquals(started.id(),service.compose(s.user,s.project,request(s,"legacy-v1-film")).id());
    }
    @Test void importedAssetSnapshotResumesPinnedObjectsAfterAssetRemovalAndDraftChange()throws Exception{
        var s=sample();var request=assetRequest(s,"resume-owned-film",false);var queue=new ArrayList<Runnable>();var started=service(renderer(queue::add)).compose(s.user,s.project,request);assertEquals("RUNNING",started.status());assertEquals(1,queue.size());
        jdbc.update("DELETE FROM asset WHERE id=?",request.items().getFirst().assetId());
        var document=bindings.read(json.writeValueAsString(s.document));@SuppressWarnings("unchecked")var settings=(Map<String,Object>)document.get("settings");settings.put("aspectRatio","16:9");studio.save(s.user,s.project,new SaveDocument(request.expectedRevision(),document));
        service(renderer(Runnable::run)).recoverPending();assertEquals("SUCCEEDED",tasks.find(started.id()).orElseThrow().status());
        var object=storage.object(tasks.candidatesByTask(started.id()).getFirst().objectId());assertEquals(720,object.width());assertEquals(1280,object.height());assertTrue(redDominant(storage.path(object),.2));assertFalse(redDominant(storage.path(object),1.7));
    }
    @Test void assetCompositionRejectsUnboundForeignAmbiguousOrWrongPhysicalMediaBeforeTaskCreation()throws Exception{
        var s=sample();var request=assetRequest(s,"validate-owned-film",false);long before=tasks.byProject(s.project).size();long asset=request.items().getFirst().assetId();
        var unbound=List.of(new StudioComposeService.Item("local-1",null,request.items().get(1).assetId()),new StudioComposeService.Item("local-2",null,asset));
        assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(request.expectedRevision(),"unbound-asset",unbound)));
        assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(request.expectedRevision(),"ambiguous-source",List.of(new StudioComposeService.Item("local-1",s.candidates.getFirst(),asset),request.items().get(1)))));
        jdbc.update("UPDATE asset SET user_id=? WHERE id=?",user(),asset);assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request));jdbc.update("UPDATE asset SET user_id=? WHERE id=?",s.user,asset);
        var object=mapper(com.vimix.asset.mapper.AssetMapper.class).find(s.user,asset).orElseThrow().objectId();jdbc.update("UPDATE storage_object SET duration_ms=5000 WHERE id=?",object);assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request));
        jdbc.update("UPDATE storage_object SET duration_ms=1000,width=160,height=90 WHERE id=?",object);assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request));
        assertEquals(before,tasks.byProject(s.project).size());
    }
    @Test void exactCrossBatchFilmUsesBothOrderedShotsAndSavesFrozenInputInsteadOfLatestPlan()throws Exception{
        var s=sample();var result=service.compose(s.user,s.project,request(s,"ordered-film-001"));assertEquals("SUCCEEDED",result.status());assertNull(result.planVersionId());
        var output=tasks.candidatesByTask(result.id()).getFirst();var object=storage.object(output.objectId());assertEquals(720,object.width());assertEquals(1280,object.height());assertTrue(Math.abs(object.durationMs()-2000)<100);
        var snapshot=inputs.existing(s.user,s.project,"ordered-film-001").orElseThrow();assertEquals(result.id(),snapshot.taskId());
        var clips=json.readTree(snapshot.clipsJson()).get("clips");assertEquals(s.candidates.get(0).longValue(),clips.get(0).get("candidateId").asLong());assertEquals(s.candidates.get(1).longValue(),clips.get(1).get("candidateId").asLong());
        assertEquals(1,clips.get(0).get("shot").get("shotNo").asInt());assertEquals(2,clips.get(1).get("shot").get("shotNo").asInt());
        assertEquals(result.id(),service.compose(s.user,s.project,request(s,"ordered-film-001")).id());assertEquals(1,tasks.byProject(s.project).stream().filter(t->"COMPOSE".equals(t.taskType())).count());
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(2,"ordered-film-001",request(s,"unused-key").items()))).code());
        // Actual first and last frames prove ordering rather than only an input list assertion.
        assertTrue(redDominant(storage.path(object),.2));assertFalse(redDominant(storage.path(object),1.7));
        verify(audio,atLeast(2)).pin(eq(result.id()),anyLong());verify(audio).release(result.id());
    }
    @Test void savedPersistentMediaStillComposesAfterItsOldTemporaryObjectIsGone()throws Exception{
        var s=sample();var candidate=tasks.candidate(s.user,s.candidates.get(0)).orElseThrow();var original=storage.object(candidate.objectId());
        ObjectRow persistent;try(var stream=Files.newInputStream(storage.path(original))){persistent=storage.commit(s.user,Scope.PERSISTENT,storage.stage(stream,20_000_000));}
        mapper(WorkMapper.class).insert(new GeneratedId(),new com.vimix.work.model.WorkRows.WorkRow(0,s.user,"VIDEO","已保存片段",persistent.id(),null,"ungrouped","未分组",null,null,
                s.project,candidate.id(),clock.instant(),null,true,0,null,null,"PERMANENT",null,0,false));
        jdbc.update("UPDATE candidate SET status='SAVED',expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 DAY WHERE id=?",candidate.id());
        jdbc.update("DELETE FROM storage_object WHERE id=?",original.id());
        var result=service.compose(s.user,s.project,request(s,"persistent-film"));assertEquals("SUCCEEDED",result.status());
        var clips=json.readTree(inputs.existing(s.user,s.project,"persistent-film").orElseThrow().clipsJson()).get("clips");assertEquals(persistent.id(),clips.get(0).get("objectId").asLong());
    }
    @Test void missingReorderedDuplicateForeignAndUnboundVideosNeverStartComposition()throws Exception{
        var s=sample();long before=tasks.byProject(s.project).size();
        assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(1,"missing-film",List.of(new StudioComposeService.Item("local-1",s.candidates.get(0))))));
        assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(1,"wrong-order",List.of(new StudioComposeService.Item("local-2",s.candidates.get(1)),new StudioComposeService.Item("local-1",s.candidates.get(0))))));
        assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(1,"duplicate-film",List.of(new StudioComposeService.Item("local-1",s.candidates.get(0)),new StudioComposeService.Item("local-2",s.candidates.get(0))))));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.compose(user(),s.project,request(s,"foreign-film"))).code());
        jdbc.update("DELETE FROM project_studio_video_binding WHERE shot_id=(SELECT id FROM plan_shot WHERE plan_version_id=? LIMIT 1)",s.plans.get(1));
        assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"unbound-film")));assertEquals(before,tasks.byProject(s.project).size());
    }
    @Test void staleRevisionOrEditedAuthorshipCannotUseOldVideoButGeneratedFieldsAndDefaultsDoNotInvalidate()throws Exception{
        var s=sample();var changed=bindings.read(json.writeValueAsString(s.document));
        @SuppressWarnings("unchecked")var shots=(List<Map<String,Object>>)changed.get("shots");shots.get(0).put("visual","用户修改为另一画面");
        studio.save(s.user,s.project,new SaveDocument(1,changed));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"old-revision"))).code());
        var latest=new StudioComposeService.Request(2,"changed-film",request(s,"unused-key").items());
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,latest)).code());
        shots.get(0).put("visual","先看门");shots.get(0).put("imageUrl","/generated-preview");shots.get(0).put("firstFrameSignature","client-preview-signature");
        @SuppressWarnings("unchecked")var settings=(Map<String,Object>)changed.get("settings");settings.put("inference",Map.of("directorRevision",4));
        studio.save(s.user,s.project,new SaveDocument(2,changed));
        assertEquals("SUCCEEDED",service.compose(s.user,s.project,new StudioComposeService.Request(3,"defaults-film",latest.items())).status());
        shots.get(0).put("firstFrameAssetId",123);studio.save(s.user,s.project,new SaveDocument(3,changed));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.compose(s.user,s.project,new StudioComposeService.Request(4,"changed-first-frame",latest.items()))).code());
    }
    @Test void expiredDiscardedDevOrMismatchedShotProofCannotBeComposed()throws Exception{
        for(String alteration:List.of("UPDATE candidate SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 DAY WHERE id=?","UPDATE candidate SET status='DISCARDED' WHERE id=?","UPDATE candidate SET is_dev=1 WHERE id=?","UPDATE candidate SET shot_no=2 WHERE id=?")){
            var s=sample();jdbc.update(alteration,s.candidates.get(1));assertThrows(BusinessException.class,()->service.compose(s.user,s.project,request(s,"invalid-proof")));
            assertEquals(0,tasks.byProject(s.project).stream().filter(t->"COMPOSE".equals(t.taskType())).count());
        }
    }
    @Test void prepareBindsOnlySavedExactRevisionAndRejectsWrongDurationOrUnknownLocalShot()throws Exception{
        var s=sample();long before=jdbc.queryForObject("SELECT COUNT(*) FROM plan_version WHERE project_id=?",Long.class,s.project);
        for(var input:List.of(new MediaPlan("VIDEO","画面","片段","9:16",List.of(),1,1,s.firstFrame,0L,"local-1"),
                new MediaPlan("VIDEO","画面","片段","9:16",List.of(),1,2,s.firstFrame,1L,"local-1"),
                new MediaPlan("VIDEO","画面","片段","9:16",List.of(),1,1,s.firstFrame,1L,"missing")))assertThrows(BusinessException.class,()->studio.mediaPlan(s.user,s.project,input));
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM plan_version WHERE project_id=?",Long.class,s.project));
    }
    @Test void realMultiReferenceBatchPersistsFullGenerationMethodAndBothCurrentShotBindings()throws Exception{
        var s=sample();var assets=mapper(AssetMapper.class);var ids=new ArrayList<Long>();
        for(String name:List.of("人物图","场景图")){var id=new GeneratedId();assets.insert(id,new AssetRow(0,s.user,"IMAGE",name,null,null,null,"UPLOAD",null,clock.instant(),clock.instant()),clock.instant());ids.add(id.value());}
        var result=studio.mediaPlans(s.user,s.project,new MediaBatchPlan("人物和场景参考",List.of(
                new MediaPlan("VIDEO","使用人物图和场景图生成第一镜","第一镜","9:16",ids,1,1,s.firstFrame,null,"local-1"),
                new MediaPlan("VIDEO","使用人物图和场景图生成第二镜","第二镜","9:16",ids,1,1,s.firstFrame,null,"local-2")),s.saved.revision()));
        assertEquals(2,result.shots().size());assertTrue(result.shots().stream().allMatch(shot->"IMAGE_TO_VIDEO".equals(shot.generationMethod())));
        assertEquals(ids,result.shotAssets().get(result.shots().getFirst().id()));
        assertEquals(s.firstFrame,result.firstFrameAssets().get(result.shots().getFirst().id()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM project_studio_video_binding b JOIN plan_shot s ON s.id=b.shot_id WHERE s.plan_version_id=?",Integer.class,result.plan().id()));
        assertEquals(0,tasks.byProject(s.project).stream().filter(task->Long.valueOf(result.plan().id()).equals(task.planVersionId())).count(),"free preparation does not submit or charge media");
    }
    @Test void restartedSchedulerUsesFrozenOrderRatioDurationAndExactAudioWithoutRereadingChangedProject()throws Exception{
        var s=sample();Path sound=data.resolve("frozen-music-"+s.project+".wav");
        run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-f","lavfi","-i","sine=frequency=440:duration=2","-c:a","pcm_s16le",sound.toString()));
        ObjectRow object;try(var stream=Files.newInputStream(sound)){object=storage.commit(s.user,Scope.TEMPORARY,storage.stage(stream,20_000_000));}
        when(audio.configured(s.project)).thenReturn(true);
        when(audio.snapshot(eq(s.user),eq(s.project),anyLong())).thenAnswer(call->{audio.pin(call.getArgument(2),object.id());return new com.vimix.audio.model.AudioModels.Mix(.3,
                List.of(new com.vimix.audio.model.AudioModels.MixTrack(storage.path(object),"MUSIC",0,2000,0,2000,.4,false,0,0)),List.of(),true);});
        var abandoned=new ArrayList<Runnable>();var before=service(renderer(abandoned::add));
        var started=before.compose(s.user,s.project,request(s,"restart-frozen-film"));assertEquals("RUNNING",started.status());assertEquals(1,abandoned.size());
        var changed=bindings.read(json.writeValueAsString(s.document));
        @SuppressWarnings("unchecked")var settings=(Map<String,Object>)changed.get("settings");settings.put("aspectRatio","16:9");
        @SuppressWarnings("unchecked")var shotRows=(List<Map<String,Object>>)changed.get("shots");Collections.reverse(shotRows);shotRows.get(0).put("durationSeconds",2);studio.save(s.user,s.project,new SaveDocument(1,changed));
        doThrow(new AssertionError("A resumed composition may not reread current project audio")).when(audio).snapshot(eq(s.user),eq(s.project),anyLong());
        var restored=service(renderer(Runnable::run));restored.recoverPending();var done=tasks.find(started.id()).orElseThrow();assertEquals("SUCCEEDED",done.status());
        var output=storage.object(tasks.candidatesByTask(done.id()).getFirst().objectId());assertEquals(720,output.width());assertEquals(1280,output.height());assertTrue(Math.abs(output.durationMs()-2000)<100);
        assertTrue(redDominant(storage.path(output),.2));assertFalse(redDominant(storage.path(output),1.7));
        Path pcm=data.resolve("restarted-audio.pcm");run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-i",storage.path(output).toString(),"-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString()));
        byte[] samples=Files.readAllBytes(pcm);double tone=0,other=0;
        for(int i=0;i<4000;i++){short value=(short)((samples[i*2]&255)|(samples[i*2+1]<<8));tone+=value*Math.sin(2*Math.PI*440*i/8000);other+=value*Math.sin(2*Math.PI*880*i/8000);}
        assertTrue(Math.abs(tone)>Math.abs(other)*4,"The frozen soundtrack must actually be present in the recovered output");
        assertEquals(1,tasks.candidatesByTask(done.id()).size());assertTrue(inputs.pinned(done.id()).isEmpty());
        assertEquals(done.id(),restored.compose(s.user,s.project,request(s,"restart-frozen-film")).id());
    }
    @Test void inProcessPendingReplayAndSchedulerCannotEnqueueSecondRenderer()throws Exception{
        var s=sample();var queue=new ArrayList<Runnable>();var renderer=renderer(queue::add);var orchestrator=service(renderer);
        var task=orchestrator.compose(s.user,s.project,request(s,"one-local-render"));assertEquals(1,queue.size());
        assertEquals(task.id(),orchestrator.compose(s.user,s.project,request(s,"one-local-render")).id());orchestrator.recoverPending();assertEquals(1,queue.size());
        assertEquals(2,inputs.pinned(task.id()).size());queue.getFirst().run();orchestrator.recoverPending();assertEquals(1,queue.size());assertEquals("SUCCEEDED",tasks.find(task.id()).orElseThrow().status());
    }
    @Test void restartAfterOutputCommitReconcilesOriginalTaskWithoutSecondRenderOrCandidate()throws Exception{
        var s=sample();var done=service.compose(s.user,s.project,request(s,"committed-output"));assertEquals("SUCCEEDED",done.status());
        var candidate=tasks.candidatesByTask(done.id()).getFirst();tasks.updateStatus(done.id(),"RUNNING",null,null,clock.instant());
        var queued=new ArrayList<Runnable>();var restarted=service(renderer(queued::add));restarted.recoverPending();
        assertTrue(queued.isEmpty());assertEquals("SUCCEEDED",tasks.find(done.id()).orElseThrow().status());assertEquals(List.of(candidate.id()),tasks.candidatesByTask(done.id()).stream().map(CandidateRow::id).toList());
    }
    record ReferenceSample(long id,ObjectRow object,ElementCanvasService canvas){}
    private ReferenceSample reference(Sample s,boolean withAudio,long objectOwner)throws Exception{
        Path file=data.resolve("reference-"+UUID.randomUUID()+".mp4");var command=new ArrayList<>(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-f","lavfi","-i","color=c=black:s=90x160:r=30:d=2"));
        if(withAudio)command.addAll(List.of("-f","lavfi","-i","sine=frequency=440:duration=2","-c:a","aac"));
        command.addAll(List.of("-c:v","libx264","-pix_fmt","yuv420p",file.toString()));run(command);
        ObjectRow object;try(var stream=Files.newInputStream(file)){object=storage.commit(objectOwner,Scope.REFERENCE,storage.stage(stream,20_000_000));}
        var references=mapper(com.vimix.creator.mapper.ReferenceMapper.class);var key=new GeneratedId();
        references.insert(key,new com.vimix.creator.model.CreatorRows.ReferenceRow(0,s.user,null,"DOUYIN",UUID.randomUUID().toString(),null,null,"原参考视频",null,"https://example.test/reference",null,null,"FETCHED",2000L,null,
                null,null,null,null,null,null,null,"SUCCEEDED",false,clock.instant()),clock.instant());references.updateMedia(key.value(),object.id(),"FETCHED",object.durationMs());
        jdbc.update("UPDATE project SET mode='REFERENCE',reference_video_id=? WHERE id=?",key.value(),s.project);
        var canvas=mock(ElementCanvasService.class);when(canvas.effectiveBindings(s.user,s.project)).thenReturn(List.of());
        when(canvas.view(s.user,s.project)).thenReturn(referenceView(s,key.value(),"KEEP","MUSIC"));
        return new ReferenceSample(key.value(),object,canvas);
    }
    private ElementCanvasService.CanvasView referenceView(Sample s,long referenceId,String action,String type){
        var element=new com.vimix.analysis.model.AnalysisModels.VideoElement("M1",type,"原混合音轨","真实参考声音",List.of(1,2),null,null,"参考原片");
        return new ElementCanvasService.CanvasView(s.project,"测试","REFERENCE","REFERENCE",referenceId,"原参考",2000L,null,null,null,null,List.of(),
                List.of(new ElementCanvasService.ElementView(element,action,null,false)),"ref-current",null,List.of());
    }
    @Test void unchangedReferenceSoundtrackIsFrozenAndActuallyRetainedWhileGeneratedMusicIsMuted()throws Exception{
        var s=sample();var source=reference(s,true,s.user);
        // Give the generated clips a competing 880Hz track. The final film must use only original 440Hz.
        for(long candidateId:s.candidates){var candidate=tasks.candidate(s.user,candidateId).orElseThrow();var object=storage.object(candidate.objectId());
            Path generated=data.resolve("generated-audio-"+candidateId+".mp4");run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-i",storage.path(object).toString(),"-f","lavfi","-i","sine=frequency=880:duration=1","-c:v","copy","-c:a","aac","-shortest",generated.toString()));
            ObjectRow changed;try(var stream=Files.newInputStream(generated)){changed=storage.commit(s.user,Scope.TEMPORARY,storage.stage(stream,20_000_000));}jdbc.update("UPDATE candidate SET object_id=? WHERE id=?",changed.id(),candidateId);
        }
        var queued=new ArrayList<Runnable>();var originalRenderer=renderer(queued::add,source.canvas);var originalService=service(originalRenderer);
        var task=originalService.compose(s.user,s.project,request(s,"keep-reference-audio"));assertEquals("RUNNING",task.status());
        assertTrue(inputs.pinned(task.id()).contains(source.object.id()));
        var snapshot=json.readTree(inputs.existing(s.user,s.project,"keep-reference-audio").orElseThrow().clipsJson());
        assertEquals(0,snapshot.get("mix").get("originalVolume").asDouble());assertEquals("REFERENCE_ORIGINAL",snapshot.get("mix").get("tracks").get(0).get("kind").asString());
        assertEquals(source.object.id(),snapshot.get("mix").get("tracks").get(0).get("objectId").asLong());
        // Restart recovery consumes the pinned reference object; it does not fetch or upload a replacement audio file.
        var restarted=service(renderer(Runnable::run,source.canvas));restarted.recoverPending();assertEquals("SUCCEEDED",tasks.find(task.id()).orElseThrow().status());
        var composed=storage.object(tasks.candidatesByTask(task.id()).getFirst().objectId());assertTrue(toneRatio(storage.path(composed),440,880)>8);
        assertTrue(inputs.pinned(task.id()).isEmpty());assertEquals(source.object.id(),mapper(com.vimix.creator.mapper.ReferenceMapper.class).find(s.user,source.id).orElseThrow().mediaObjectId());
    }
    @Test void explicitSoundChangesManualTimelineAndSyntheticVoiceNeverReinsertOriginalMixedAudio()throws Exception{
        for(String action:List.of("REMOVE","REPLACE")){
            var s=sample();var source=reference(s,true,s.user);when(source.canvas.view(s.user,s.project)).thenReturn(referenceView(s,source.id,action,"SFX"));
            var result=service(renderer(Runnable::run,source.canvas)).compose(s.user,s.project,request(s,"explicit-sound-"+action));assertEquals("SUCCEEDED",result.status());
            var snapshot=json.readTree(inputs.existing(s.user,s.project,"explicit-sound-"+action).orElseThrow().clipsJson());assertEquals(0,snapshot.get("mix").get("tracks").size());
        }
        var s=sample();var source=reference(s,true,s.user);var renderer=renderer(Runnable::run,source.canvas);
        var cue=new com.vimix.workbench.model.VideoExecution.Speech("旁白","alloy","新配音",0,900,"SYNTHESIZED","NARRATION");
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","室内","中景","站立","站立","点头",true,List.of(cue),List.of(),List.of());
        var original=planService.detail(s.user,s.plans.get(0)).shots().getFirst();var synthetic=new ShotRow(original.id(),original.planVersionId(),1,1000,original.visual(),"新配音",null,null,original.generationMethod(),original.prompt(),null,false,execution.json());
        long task=task(s.user,s.project,"COMPOSE","RUNNING");com.vimix.audio.model.AudioModels.Mix mix=ReflectionTestUtils.invokeMethod(renderer,"soundtrack",s.user,s.project,task,List.of(synthetic));assertTrue(mix.tracks().isEmpty());assertFalse(inputs.pinned(task).contains(source.object.id()));
        when(audio.configured(s.project)).thenReturn(true);when(audio.snapshot(eq(s.user),eq(s.project),anyLong())).thenReturn(new com.vimix.audio.model.AudioModels.Mix(.7,List.of(),List.of()));
        var result=service(renderer).compose(s.user,s.project,request(s,"manual-timeline"));assertEquals("SUCCEEDED",result.status());
        var snapshot=json.readTree(inputs.existing(s.user,s.project,"manual-timeline").orElseThrow().clipsJson());assertEquals(.7,snapshot.get("mix").get("originalVolume").asDouble());assertEquals(0,snapshot.get("mix").get("tracks").size());
    }
    @Test void silentReferenceAddsNoTrackAndForeignReferenceObjectCannotBeUsed()throws Exception{
        var s=sample();var silent=reference(s,false,s.user);var result=service(renderer(Runnable::run,silent.canvas)).compose(s.user,s.project,request(s,"silent-reference"));assertEquals("SUCCEEDED",result.status());
        var snapshot=json.readTree(inputs.existing(s.user,s.project,"silent-reference").orElseThrow().clipsJson());assertEquals(0,snapshot.get("mix").get("tracks").size());
        var other=sample();var foreign=reference(other,true,user());assertThrows(BusinessException.class,()->service(renderer(Runnable::run,foreign.canvas)).compose(other.user,other.project,request(other,"foreign-reference")));
        assertEquals(0,tasks.byProject(other.project).stream().filter(t->"COMPOSE".equals(t.taskType())).count());
    }
    @Test void automaticFrozenSoundtrackIsOwnedAndRemainsPinnedBetweenGenerationAndComposition()throws Exception{
        var s=sample();var source=reference(s,true,s.user);long plan=s.plans.getFirst();
        long generation=task(s.user,s.project,"GENERATE","SUCCEEDED");jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,generation);
        mapper(AutomaticVideoMapper.class).insert(generation,s.user,s.project,plan,"SMART",clock.instant());
        var strategy=sourceAudio(source.canvas);int before=mapper(StorageMapper.class).referenceCount(source.object.id());
        strategy.freeze(s.user,s.project,generation,plan,planService.detail(s.user,plan).shots());
        var stored=mapper(SourceAudioStrategyMapper.class).find(s.user,generation).orElseThrow();assertEquals("REFERENCE_ORIGINAL",stored.mode());assertEquals(source.object.id(),stored.sourceObjectId());
        assertTrue(mapper(SourceAudioStrategyMapper.class).find(user(),generation).isEmpty());
        assertEquals(before+1,mapper(StorageMapper.class).referenceCount(source.object.id()));
        var audioMapper=mapper(com.vimix.audio.mapper.AudioMapper.class);assertFalse(audioMapper.closedPinnedTasks().contains(generation),"WAITING must retain source bytes even after generation task succeeded");
        var composed=strategy.frozenMix(tasks.find(generation).orElseThrow(),task(s.user,s.project,"COMPOSE","RUNNING"));assertEquals(0,composed.originalVolume());assertEquals(1000,composed.tracks().getFirst().projectEndMs());
        mapper(AutomaticVideoMapper.class).finish(generation,"DONE",null,clock.instant());assertTrue(audioMapper.closedPinnedTasks().contains(generation));
        when(source.canvas.view(s.user,s.project)).thenReturn(referenceView(s,source.id,"REMOVE","MUSIC"));
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->strategy.frozenMix(tasks.find(generation).orElseThrow(),generation)).code());
    }
    private double toneRatio(Path file,int wanted,int unwanted)throws Exception{
        Path pcm=data.resolve(UUID.randomUUID()+".pcm");run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-i",file.toString(),"-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString()));
        byte[] bytes=Files.readAllBytes(pcm);double w=0,wc=0,u=0,uc=0;for(int i=0;i<Math.min(8000,bytes.length/2);i++){short v=(short)((bytes[i*2]&255)|(bytes[i*2+1]<<8));w+=v*Math.sin(2*Math.PI*wanted*i/8000);wc+=v*Math.cos(2*Math.PI*wanted*i/8000);u+=v*Math.sin(2*Math.PI*unwanted*i/8000);uc+=v*Math.cos(2*Math.PI*unwanted*i/8000);}return Math.hypot(w,wc)/Math.max(1,Math.hypot(u,uc));
    }
    private boolean redDominant(Path file,double at)throws Exception{
        Path rgb=data.resolve(UUID.randomUUID()+".rgb");run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-ss",Double.toString(at),"-i",file.toString(),"-vf","scale=1:1","-frames:v","1","-f","rawvideo","-pix_fmt","rgb24",rgb.toString()));
        byte[] bytes=Files.readAllBytes(rgb);return (bytes[0]&255)>(bytes[2]&255)*2;
    }
    private static void run(List<String> command)throws Exception{var p=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();assertTrue(p.waitFor(60,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,p.exitValue());}
}
