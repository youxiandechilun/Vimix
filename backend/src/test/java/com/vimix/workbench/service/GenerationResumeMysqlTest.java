package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.*;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.work.service.WorkService;
import com.vimix.work.model.WorkRows.WorkRow;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.GenerationPlanner.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationResumeMysqlTest extends ProjectConversationMysqlFixture {
    @BeforeAll void avatarColumnForRealStorageReferenceChecks() {
        jdbc.execute("ALTER TABLE reference_comment ADD COLUMN author_avatar_object_id BIGINT NULL");
    }
    private record Fixture(long owner,long project,long plan,long source,long image,long video,
            GenerationResumeService service,BillingService billing,GenerationRunner runner,StorageService storage,
            CandidateMediaAccess media,WorkService works,Map<String,AuthorizationRow> authorizations) {}
    private Fixture source() {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        jdbc.update("UPDATE plan_version SET status='CONFIRMED' WHERE id=?",plan);
        long shot=planService.detail(owner,plan).shots().getFirst().id();
        var now=clock.instant(); GeneratedId source=new GeneratedId();
        tasks.insert(source,new TaskRow(0,owner,project.id(),null,"GENERATE","PARTIAL","generate:"+plan+":continuous:first",plan,
                null,null,null,null,2,2,null,null,null,null,false,now,now),now);
        GeneratedId image=new GeneratedId(),video=new GeneratedId();
        tasks.insertStep(image,source.value(),1,"IMAGE",shot,"model:41");
        tasks.insertStep(video,source.value(),2,"VIDEO",shot,"model:42");
        tasks.updateStep(image.value(),"SUCCEEDED",null,null,null,now);
        tasks.updateStep(video.value(),"FAILED",null,"MEDIA_RECONCILIATION_EXPIRED","未交付",now);
        generationInputs.insert(new InputRow(image.value(),"IMAGES",41,"首帧冻结提示",3000,1,null,null,null,"[]",now,null,"DIRECT","16:9"));
        generationInputs.insert(new InputRow(video.value(),"VIDEOS",42,"视频冻结提示",3000,1,null,null,null,"[]",now,image.value(),"GENERATED_IMAGE","16:9"));
        tasks.insertCandidate(new GeneratedId(),new CandidateRow(0,owner,project.id(),source.value(),image.value(),1,"IMAGE","原首帧",50L,null,"AVAILABLE",false,false,now,now.plus(Duration.ofHours(2))));
        var automatic=mapper(AutomaticVideoMapper.class); automatic.insert(source.value(),owner,project.id(),plan,"CONTINUOUS",now);
        automatic.finish(source.value(),"FAILED","生成暂停",now);
        var planner=mock(GenerationPlanner.class);
        when(planner.quoteRetry(eq(owner),eq(plan),anyList(),any(),any(),any(),eq("CONTINUOUS"),anyList(),anyBoolean())).thenAnswer(call->{
            List<UnitPlan> units=call.getArgument(2);
            List<QuoteLine> lines=units.isEmpty()?List.of():List.of(new QuoteLine("VIDEO",42,"原视频模型",91,1_400_000,units.size(),1_400_000L*units.size(),false,"EXPLICIT"));
            return new Quote(plan,lines,1_400_000L*units.size(),100_000_000,0,call.getArgument(7),units,"CONTINUOUS");
        });
        var billing=mock(BillingService.class); Map<String,AuthorizationRow> auths=new ConcurrentHashMap<>();
        var ids=new java.util.concurrent.atomic.AtomicLong(70);
        when(billing.authorize(any())).thenAnswer(call->auths.computeIfAbsent(call.<BillingService.AuthorizationRequest>getArgument(0).idempotencyKey(),key->{
            var auth=mock(AuthorizationRow.class); when(auth.id()).thenReturn(ids.incrementAndGet()); return auth;
        }));
        var storage=mock(StorageService.class);
        when(storage.object(anyLong())).thenAnswer(call->{long id=call.getArgument(0);String scope=id==60?"PERSISTENT":"TEMPORARY";return new ObjectRow(id,owner,scope,"hash",10,id==51?"video/mp4":"image/png",scope.toLowerCase()+"/"+owner+"/fixture-"+id,720,1280,null,now);});
        when(storage.exists(any())).thenReturn(true);
        when(storage.signedUrl(anyLong())).thenAnswer(call->"/fixture/media/"+call.getArgument(0));
        var works=mock(WorkService.class); var media=new CandidateMediaAccess(tasks,storage,works,clock);
        org.springframework.test.util.ReflectionTestUtils.setField(media,"continuations",mapper(GenerationContinuationMapper.class));
        var catalog=mock(ModelCatalogService.class); var model=mock(ModelRow.class); when(model.protocol()).thenReturn("yuanai-video"); when(catalog.model(anyLong())).thenReturn(model);
        var runner=mock(GenerationRunner.class); var tx=new TransactionTemplate(manager);
        var service=new GenerationResumeService(tasks,projects,mapper(GenerationReviewMapper.class),generationInputs,
                mapper(GenerationContinuationMapper.class),automatic,planner,billing,new TaskCreationService(tasks,userTasks,projects,tx),
                runner,storage,catalog,media,tx,json,clock);
        return new Fixture(owner,project.id(),plan,source.value(),image.value(),video.value(),service,billing,runner,storage,media,works,auths);
    }

    @Test void retryQuotesOnlyUndeliveredVideoAndSharesImageWithoutChargingAgain() {
        var f=source(); plan(f.project,2); // 新草稿不改变原任务和冻结输入。
        var sourceAudio=mock(SourceAudioStrategy.class);when(sourceAudio.frozen(any())).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(f.service,"sourceAudio",sourceAudio);
        Quote quote=f.service.quote(f.owner,f.source);
        assertEquals(1,quote.units().size()); assertEquals("VIDEO",quote.units().getFirst().stepType());
        assertEquals("视频冻结提示",quote.units().getFirst().prompt()); assertEquals(1_400_000,quote.totalMicro());
        var next=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("retry",quote.totalMicro()));
        assertEquals(f.plan,next.planVersionId()); assertEquals("QUEUED",next.status());
        verify(sourceAudio).inherit(argThat(t->t.id()==f.source&&t.userId()==f.owner),argThat(t->t.id()==next.id()&&Objects.equals(t.planVersionId(),f.plan)));
        var steps=tasks.steps(next.id()); assertEquals(List.of("SUCCEEDED","QUEUED"),steps.stream().map(StepRow::status).toList());
        assertEquals("REUSED_RESULT",steps.getFirst().errorCode());
        var dependency=generationInputs.dependency(f.owner,steps.get(1).id()).orElseThrow();
        assertEquals(steps.getFirst().id(),dependency.sourceStepId()); assertEquals(50L,dependency.objectId());
        assertEquals(50L,tasks.candidatesByTask(next.id()).getFirst().objectId());
        assertEquals("16:9",generationInputs.find(steps.get(1).id()).orElseThrow().aspectRatio());
        assertEquals("PARTIAL",tasks.find(f.source).orElseThrow().status());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM automatic_video_run WHERE plan_version_id=?",Integer.class,f.plan));
        var captured=ArgumentCaptor.forClass(BillingService.AuthorizationRequest.class); verify(f.billing).authorize(captured.capture());
        assertEquals(1,captured.getValue().mediaUnits()); assertEquals(42,captured.getValue().modelConfigId());
        assertTrue(tasks.taskAuthorization(next.id(),"IMAGE").isEmpty()); verify(f.runner).start(next.id());
        assertEquals(next.id(),f.service.resume(f.owner,f.source,new GenerationResumeService.Request("another-key",99L)).id());
        verify(f.billing,times(1)).authorize(any());
        verify(f.billing,never()).releaseUnused(anyLong());
    }

    @Test void continuedQuotesAndNewSnapshotsUseTheRealFramePolicyWithoutRewritingSourceRequests() {
        var f=source();var now=clock.instant();
        tasks.updateStep(f.video,"SUCCEEDED",null,null,null,now);
        tasks.insertCandidate(new GeneratedId(),new CandidateRow(0,f.owner,f.project,f.source,f.video,1,"VIDEO","前段真实视频",51L,null,"AVAILABLE",false,false,now,now.plus(Duration.ofHours(1))));
        var shot=new GeneratedId();mapper(PlanMapper.class).insertShot(shot,new ShotRow(0,f.plan,2,3000,"继续攻防",null,null,null,"IMAGE_TO_VIDEO","继续攻防",null,false));
        var tail=new GeneratedId();tasks.insertStep(tail,f.source,3,"VIDEO",shot.value(),"model:42");
        tasks.updateStep(tail.value(),"FAILED",null,"VIDEO_QUALITY_BLOCKED","尚未提交",now);
        generationInputs.insert(new InputRow(tail.value(),"VIDEOS",42,"计划起始姿势为低剑守势",3000,2,null,null,null,"[]",now,f.video,"PREVIOUS_VIDEO_LAST_FRAME","16:9"));
        tasks.updateProgress(f.source,3,3,now);
        var quote=f.service.quote(f.owner,f.source);
        assertEquals(1,quote.units().size());
        assertTrue(quote.units().getFirst().prompt().contains("输入图是已经交付的真实0秒状态"));
        assertEquals("计划起始姿势为低剑守势",generationInputs.find(tail.value()).orElseThrow().prompt());
        var next=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("actual-frame",quote.totalMicro()));
        var continued=tasks.steps(next.id());
        var frozen=generationInputs.find(continued.getLast().id()).orElseThrow();
        assertEquals(quote.units().getFirst().prompt(),frozen.prompt(),"新任务实际执行与用户审阅报价一致");
        assertEquals(continued.get(1).id(),frozen.sourceStepId());
        assertEquals("视频冻结提示",generationInputs.find(continued.get(1).id()).orElseThrow().prompt(),"复用片段的原请求不改写");
        assertEquals("计划起始姿势为低剑守势",generationInputs.find(tail.value()).orElseThrow().prompt(),"源任务冻结请求不改写");
        var charge=ArgumentCaptor.forClass(BillingService.AuthorizationRequest.class);verify(f.billing).authorize(charge.capture());
        assertEquals(1,charge.getValue().mediaUnits(),"已交付的前段不重新计费");
    }
    @Test void unknownOrCrossOwnerNeverStartsNewAuthorization() {
        var f=source(); jdbc.update("UPDATE task_step SET status='UNKNOWN' WHERE id=?",f.video);
        jdbc.update("UPDATE automatic_video_run SET state='WAITING' WHERE task_id=?",f.source);
        assertTrue(projects.hasPausedGeneration(f.owner,f.project));
        assertThrows(BusinessException.class,()->f.service.quote(f.owner,f.source));
        assertThrows(BusinessException.class,()->f.service.resume(f.owner,f.source,new GenerationResumeService.Request("retry",1_400_000L)));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->f.service.quote(user(),f.source)).code());
        verifyNoInteractions(f.billing,f.runner);
    }

    @Test void audioTimingPauseRequiresAnEditedPlanAndCannotChargeAContinuationAgainstTheSameWindow() {
        var f=source(); jdbc.update("UPDATE business_task SET error_code='AUDIO_TIMING_BLOCKED' WHERE id=?",f.source);
        var frozen=generationInputs.find(f.video).orElseThrow();
        var quote=f.service.quote(f.owner,f.source);
        assertTrue(quote.blockers().stream().anyMatch(text->text.contains("调整时长或语速")));
        assertEquals(ErrorCode.CAPABILITY_UNSUPPORTED,assertThrows(BusinessException.class,
                ()->f.service.resume(f.owner,f.source,new GenerationResumeService.Request("blocked-audio",quote.totalMicro()))).code());
        var views=new WorkbenchViewService(projects,tasks,planService,f.media,json,clock,mapper(GenerationReviewMapper.class),mapper(AutomaticVideoMapper.class));
        var view=views.task(tasks.find(f.source).orElseThrow());
        assertFalse(view.canResume()); assertTrue(view.resumeUnavailableReason().contains("保存新方案"));
        assertEquals(frozen,generationInputs.find(f.video).orElseThrow());
        assertTrue(mapper(GenerationContinuationMapper.class).next(f.source).isEmpty());
        verifyNoInteractions(f.billing,f.runner);
    }

    @Test void expiredOrDiscardedSuccessCannotBeSilentlyReplacedAndRecharged() {
        var f=source(); jdbc.update("UPDATE candidate SET status='DISCARDED' WHERE task_id=?",f.source);
        assertThrows(BusinessException.class,()->f.service.quote(f.owner,f.source)); verifyNoInteractions(f.billing,f.runner);
    }

    @Test void changedQuoteDoesNotReserveOrCreateTask() {
        var f=source(); assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,
                ()->f.service.resume(f.owner,f.source,new GenerationResumeService.Request("retry",0L))).code());
        assertTrue(mapper(GenerationContinuationMapper.class).next(f.source).isEmpty()); verifyNoInteractions(f.billing,f.runner);
    }

    @Test void concurrentRequestsCreateOnlyOneContinuationAndOneFrozenChain() throws Exception {
        var f=source(); var pool=Executors.newFixedThreadPool(2); var gate=new CountDownLatch(1);
        var authorizing=new CountDownLatch(2); var ids=new java.util.concurrent.atomic.AtomicLong(100);
        doAnswer(call->{
            var request=call.<BillingService.AuthorizationRequest>getArgument(0);
            var auth=f.authorizations.computeIfAbsent(request.idempotencyKey(),key->{var value=mock(AuthorizationRow.class);when(value.id()).thenReturn(ids.incrementAndGet());return value;});
            authorizing.countDown(); assertTrue(authorizing.await(5,TimeUnit.SECONDS)); return auth;
        }).when(f.billing).authorize(any());
        try {
            var a=pool.submit(()->{gate.await();return f.service.resume(f.owner,f.source,new GenerationResumeService.Request("a",1_400_000L));});
            var b=pool.submit(()->{gate.await();return f.service.resume(f.owner,f.source,new GenerationResumeService.Request("b",1_400_000L));});
            gate.countDown(); var winner=a.get(10,TimeUnit.SECONDS); assertEquals(winner.id(),b.get(10,TimeUnit.SECONDS).id());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM generation_continuation WHERE source_task_id=?",Integer.class,f.source));
            long kept=tasks.taskAuthorization(winner.id(),"VIDEO").orElseThrow();
            var released=ArgumentCaptor.forClass(Long.class); verify(f.billing).releaseUnused(released.capture());
            assertNotEquals(kept,released.getValue());
        } finally { pool.shutdownNow(); }
    }

    @Test void savedImageUsesItsPersistentWorkAndKeepsPreviewInTheContinuedTask() {
        var f=source(); var original=tasks.candidatesByTask(f.source).getFirst();
        jdbc.update("UPDATE candidate SET status='SAVED',expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?",original.id());
        when(f.storage.exists(any())).thenAnswer(call->call.<ObjectRow>getArgument(0).id()!=50);
        var work=mock(WorkRow.class); when(work.status()).thenReturn("PERMANENT"); when(work.objectId()).thenReturn(60L);
        when(f.works.savedFromCandidate(f.owner,original.id())).thenReturn(Optional.of(work));
        var next=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("saved",1_400_000L));
        var copied=tasks.candidatesByTask(next.id()).getFirst();
        assertEquals("SAVED",copied.status()); assertEquals(60L,copied.objectId());
        assertEquals(original.id(),f.media.savedSource(f.owner,copied.id()));
        assertEquals(60L,f.media.resolve(f.owner,copied.id()).id()); assertNotNull(f.media.previewUrl(copied));
        var video=tasks.steps(next.id()).get(1);
        assertEquals(60L,generationInputs.dependency(f.owner,video.id()).orElseThrow().objectId());
        assertTrue(tasks.taskAuthorization(next.id(),"IMAGE").isEmpty());
        tasks.updateStatus(next.id(),"SUCCEEDED",null,null,clock.instant());
        assertTrue(mapper(com.vimix.asset.mapper.StorageMapper.class).referenceCount(60)>0,
                "生成结束到自动拼接之间，已保存复用对象仍需保持冻结引用");
    }

    @Test void failedCompositionReusesAllClipsWithZeroSupplierAuthorization() {
        var f=source(); var now=clock.instant(); tasks.updateStep(f.video,"SUCCEEDED",null,null,null,now);
        tasks.updateStatus(f.source,"SUCCEEDED",null,null,now);
        tasks.insertCandidate(new GeneratedId(),new CandidateRow(0,f.owner,f.project,f.source,f.video,1,"VIDEO","已交付片段",51L,null,"AVAILABLE",false,false,now,now.plus(Duration.ofHours(1))));
        var quote=f.service.quote(f.owner,f.source); assertEquals(0,quote.totalMicro()); assertTrue(quote.units().isEmpty());
        var next=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("compose",0L));
        assertEquals("SUCCEEDED",next.status()); assertEquals(2,tasks.candidatesByTask(next.id()).size());
        assertTrue(tasks.steps(next.id()).stream().allMatch(s->"REUSED_RESULT".equals(s.errorCode())));
        verifyNoInteractions(f.billing,f.runner);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"CANCELLED","NEEDS_REVIEW"})
    void lateRecoveredVideoNeedsReviewButNeverAnotherVideoAuthorization(String reviewState) {
        var f=source(); var now=clock.instant();
        var recoveredId=new GeneratedId();
        tasks.insertCandidate(recoveredId,new CandidateRow(0,f.owner,f.project,f.source,f.video,1,"VIDEO","找回的原视频",51L,null,"AVAILABLE",false,false,now,now.plus(Duration.ofHours(1))));
        var recovery=mock(GenerationLateRecoveryMapper.class);
        when(recovery.byTask(f.source)).thenReturn(List.of(new GenerationLateRecoveryMapper.RecoveryRow(f.video,f.source,f.owner,"RECOVERED",null,null,recoveredId.value(),now,now,"已找回")));
        var quality=mock(GenerationQualityMapper.class);
        when(quality.byTask(f.source)).thenReturn(List.of(new GenerationQualityMapper.Row(f.video,f.source,f.owner,99,98,"{}",null,reviewState,null,now,now)));
        org.springframework.test.util.ReflectionTestUtils.setField(f.service,"lateRecoveries",recovery);
        org.springframework.test.util.ReflectionTestUtils.setField(f.service,"quality",quality);
        var planner=(GenerationPlanner)org.springframework.test.util.ReflectionTestUtils.getField(f.service,"planner");
        var review=new ReviewQuote(98,"验收模型",97,2_000_000,1,2_000_000,"high","fixture",false);
        when(planner.quoteRetry(eq(f.owner),eq(f.plan),anyList(),any(),any(),any(),eq("CONTINUOUS"),anyList(),eq(true),eq(1)))
                .thenAnswer(call->new Quote(f.plan,List.of(),2_000_000,100_000_000,0,List.of(),call.getArgument(2),"CONTINUOUS",review));
        var quote=f.service.quote(f.owner,f.source);
        assertTrue(quote.units().isEmpty()); assertTrue(quote.lines().isEmpty()); assertEquals(1,quote.review().units());
        var next=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("recover-review",quote.totalMicro(),quote.review()));
        assertEquals("QUEUED",next.status(),"即使所有文件都已找回，也要启动尚未完成的内容验收");
        assertTrue(tasks.steps(next.id()).stream().allMatch(s->"SUCCEEDED".equals(s.status())));
        var inserted=ArgumentCaptor.forClass(GenerationQualityMapper.Row.class); verify(quality).insert(inserted.capture());
        assertEquals("PENDING",inserted.getValue().state()); assertEquals(next.id(),inserted.getValue().taskId());
        var authorization=ArgumentCaptor.forClass(BillingService.AuthorizationRequest.class); verify(f.billing).authorize(authorization.capture());
        assertEquals("VIDEO_REVIEW",authorization.getValue().purpose()); assertEquals(0,authorization.getValue().mediaUnits());
        assertTrue(tasks.taskAuthorization(next.id(),"VIDEO").isEmpty()); verify(f.runner).start(next.id());
    }

    @Test void previouslyPassedVideoDoesNotNeedAnotherReview() {
        var f=source(); var now=clock.instant(); tasks.updateStep(f.video,"SUCCEEDED",null,null,null,now);
        tasks.insertCandidate(new GeneratedId(),new CandidateRow(0,f.owner,f.project,f.source,f.video,1,"VIDEO","已验收视频",51L,null,"AVAILABLE",false,false,now,now.plus(Duration.ofHours(1))));
        var quality=mock(GenerationQualityMapper.class);
        when(quality.byTask(f.source)).thenReturn(List.of(new GenerationQualityMapper.Row(f.video,f.source,f.owner,99,98,"{}",null,"PASS","{}",now,now)));
        org.springframework.test.util.ReflectionTestUtils.setField(f.service,"quality",quality);
        var quote=f.service.quote(f.owner,f.source); assertEquals(0,quote.totalMicro());
        var next=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("reviewed",0L));
        assertEquals("SUCCEEDED",next.status());
        var copied=ArgumentCaptor.forClass(GenerationQualityMapper.Row.class);verify(quality).insert(copied.capture());
        assertEquals("PASS",copied.getValue().state());assertNull(copied.getValue().reviewTaskId());verifyNoInteractions(f.billing,f.runner);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"PASS,true","ACCEPTED,true","PASS,false"})
    void olderApprovalSurvivesAGapInTheContinuationChain(String state,boolean sameFile) {
        var f=source();var now=clock.instant();tasks.updateStep(f.video,"SUCCEEDED",null,null,null,now);
        tasks.insertCandidate(new GeneratedId(),new CandidateRow(0,f.owner,f.project,f.source,f.video,1,"VIDEO","已审阅片段",51L,null,"AVAILABLE",false,false,now,now.plus(Duration.ofHours(1))));
        // 先模拟旧版续跑：共享文件，但没有把之前已通过的验收复制到子任务。
        var middle=f.service.resume(f.owner,f.source,new GenerationResumeService.Request("old-middle",0L));
        mapper(AutomaticVideoMapper.class).finish(middle.id(),"FAILED","旧版合成暂停",now);
        var pending=new GeneratedId();tasks.insertStep(pending,middle.id(),3,"VIDEO",tasks.steps(f.source).get(1).shotId(),"model:42");
        tasks.updateStep(pending.value(),"FAILED",null,"VIDEO_QUALITY_BLOCKED","未提交",now);
        generationInputs.insert(new InputRow(pending.value(),"VIDEOS",42,"剩余片段",3000,2,null,null,null,"[]",now,null,"DIRECT","16:9"));
        tasks.updateStatus(middle.id(),"PARTIAL",null,null,now);
        var quality=mock(GenerationQualityMapper.class);
        var original=new GenerationQualityMapper.Row(f.video,f.source,f.owner,99,98,"{}",123L,state,"{\"summary\":\"原记录\"}",now,now);
        when(quality.byTask(f.source)).thenReturn(List.of(original));
        when(quality.byTask(middle.id())).thenReturn(List.of(new GenerationQualityMapper.Row(pending.value(),middle.id(),f.owner,100,98,"{}",null,"CANCELLED",null,now,now)));
        org.springframework.test.util.ReflectionTestUtils.setField(f.service,"quality",quality);
        if (!sameFile) {
            long copiedVideo=tasks.candidatesByTask(middle.id()).stream().filter(c->"VIDEO".equals(c.kind())).findFirst().orElseThrow().id();
            jdbc.update("UPDATE candidate SET object_id=52 WHERE id=?",copiedVideo);
            when(f.storage.object(52)).thenReturn(new ObjectRow(52,f.owner,"TEMPORARY","different-hash",10,"video/mp4","temporary/"+f.owner+"/different.mp4",1280,720,3000L,now));
            var planner=(GenerationPlanner)org.springframework.test.util.ReflectionTestUtils.getField(f.service,"planner");
            var review=new ReviewQuote(98,"验收模型",97,2_000_000,2,4_000_000,"high","fixture",false);
            when(planner.quoteRetry(eq(f.owner),eq(f.plan),anyList(),any(),any(),any(),eq("CONTINUOUS"),anyList(),eq(true),eq(1)))
                    .thenAnswer(call->new Quote(f.plan,List.of(),4_000_000,100_000_000,0,List.of(),call.getArgument(2),"CONTINUOUS",review));
            var changed=f.service.quote(f.owner,middle.id());
            assertNotNull(changed.review());assertEquals(2,changed.review().units(),"不同文件不能沿用旧的验收证明");return;
        }
        var quote=f.service.quote(f.owner,middle.id());
        assertEquals(1,quote.units().size());assertEquals(3,quote.units().getFirst().stepNo());
        var next=f.service.resume(f.owner,middle.id(),new GenerationResumeService.Request("carry-proof",quote.totalMicro()));
        var copied=ArgumentCaptor.forClass(GenerationQualityMapper.Row.class);verify(quality).insert(copied.capture());
        assertEquals(state,copied.getValue().state());assertEquals(original.reportJson(),copied.getValue().reportJson());
        assertNull(copied.getValue().reviewTaskId(),"不能把唯一的旧验收子任务链接复制到新步骤");
        assertEquals(next.id(),copied.getValue().taskId());assertEquals(99,copied.getValue().authorizationId());
        assertTrue(tasks.taskAuthorization(next.id(),"VIDEO").isPresent(),"只授权尚未交付的新视频");
    }
}
