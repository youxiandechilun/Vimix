package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.StorageService;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.*;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.GenerationPlanner.*;
import com.vimix.workbench.service.media.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 随机私有 MySQL 库、fake adapter；不连接真实供应商或修改日常业务数据。 */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationLateRecoveryMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir Path dir;
    private record Fixture(long owner,long project,long plan,long source,long video,long auth,
            GenerationLateRecoveryService service,GenerationResumeService resume,MediaAdapter adapter,
            VideoFramePreparation frames,StorageService storage,BillingService billing,GenerationRunner runner) {}

    private Fixture source() throws Exception {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        long shot=planService.detail(owner,plan).shots().getFirst().id(); var now=clock.instant();
        GeneratedId source=new GeneratedId();
        tasks.insert(source,new TaskRow(0,owner,project.id(),null,"GENERATE","PARTIAL","late-test-"+key(),plan,
                null,null,null,null,1,10,null,null,"MEDIA_RECONCILIATION_EXPIRED","原五分钟截止",false,now,now),now);
        GeneratedId image=new GeneratedId(); tasks.insertStep(image,source.value(),1,"IMAGE",shot,"model:41");
        tasks.updateStep(image.value(),"SUCCEEDED",null,null,null,now);
        generationInputs.insert(new InputRow(image.value(),"IMAGES",41,"frozen",2000,1,null,null,null,"[]",now,null,"DIRECT","16:9"));
        tasks.insertCandidate(new GeneratedId(),new CandidateRow(0,owner,project.id(),source.value(),image.value(),1,"IMAGE","首帧",50L,null,"AVAILABLE",false,false,now,now.plusSeconds(3600)));
        long firstVideo=0,previous=image.value();
        for (int i=1;i<=9;i++) {
            GeneratedId video=new GeneratedId(); tasks.insertStep(video,source.value(),i+1,"VIDEO",shot,"model:42");
            tasks.updateStep(video.value(),"FAILED",i==1 ? "original-provider-id" : null,
                    i==1 ? "MEDIA_RECONCILIATION_EXPIRED" : "DEPENDENCY_FAILED","原截止记录",now);
            generationInputs.insert(new InputRow(video.value(),"VIDEOS",42,"frozen",2000,i,null,null,null,"[]",now,
                    previous,i==1 ? "GENERATED_IMAGE" : "PREVIOUS_VIDEO_LAST_FRAME","16:9"));
            if (i==1) firstVideo=video.value(); previous=video.value();
        }
        var automatic=mapper(AutomaticVideoMapper.class);
        automatic.insert(source.value(),owner,project.id(),plan,"CONTINUOUS",now); automatic.finish(source.value(),"FAILED","暂停",now);
        String authKey=key();
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,plan_version_id,model_config_id,price_version_id,max_micro,media_units,media_unit_price_micro,status,created_at,updated_at) VALUES(?,?,'GENERATION',?,?,42,91,12600000,9,1400000,'RELEASED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                owner,authKey,project.id(),plan);
        long auth=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",Long.class,owner,authKey);
        tasks.insertTaskAuthorization(source.value(),"VIDEO",auth);
        jdbc.update("INSERT INTO media_delivery_unit(authorization_id,unit_key,task_step_id,model_code,unit_price_micro,status,created_at,updated_at) VALUES(?,?,?,'original-model',1400000,'WAIVED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",auth,key(),firstVideo);
        var catalog=mock(ModelCatalogService.class); var model=mock(ModelRow.class);
        when(model.id()).thenReturn(42L); when(model.protocol()).thenReturn("yuanai-video"); when(catalog.model(anyLong())).thenReturn(model);
        var adapter=mock(MediaAdapter.class); when(adapter.supports(model)).thenReturn(true);
        Path videoFile=Files.createTempFile(dir,"fake-result-",".mp4"); Files.writeString(videoFile,"fake media bytes");
        when(adapter.poll(any(),eq("original-provider-id"))).thenReturn(new MediaAdapter.Poll("SUCCEEDED",videoFile,null));
        var frames=mock(VideoFramePreparation.class); when(frames.video(any(),any(),anyString(),anyString())).thenReturn(videoFile);
        var storage=mock(StorageService.class);
        when(storage.stage(any(),anyLong())).thenAnswer(call->new StorageService.Staged(Files.createTempFile(dir,"staged-",".part"),"fakehash",15,
                new ProbeResult("video/mp4","mp4",MediaKind.VIDEO,1280,720,2000L)));
        when(storage.commitTransactional(eq(owner),eq(Scope.TEMPORARY),any())).thenReturn(object(owner,51));
        when(storage.object(anyLong())).thenAnswer(call->object(owner,call.getArgument(0)));
        when(storage.exists(any())).thenReturn(true);
        var properties=mock(VimixProperties.class); when(properties.dataPath()).thenReturn(dir); when(properties.candidateTtlHours()).thenReturn(48);
        var mapper=mapper(GenerationLateRecoveryMapper.class);
        var service=new GenerationLateRecoveryService(tasks,projects,generationInputs,mapper(GenerationContinuationMapper.class),mapper,
                catalog,List.of(adapter),frames,storage,properties,transaction(),clock);
        var planner=mock(GenerationPlanner.class);
        when(planner.quoteRetry(eq(owner),eq(plan),anyList(),any(),any(),any(),eq("CONTINUOUS"),anyList(),anyBoolean())).thenAnswer(call->{
            List<UnitPlan> units=call.getArgument(2);
            return new Quote(plan,List.of(new QuoteLine("VIDEO",42,"原模型",91,1400000,units.size(),1400000L*units.size(),false,"EXPLICIT")),
                    1400000L*units.size(),100000000,0,call.getArgument(7),units,"CONTINUOUS");
        });
        var billing=mock(BillingService.class); var runner=mock(GenerationRunner.class);
        var media=new CandidateMediaAccess(tasks,storage,mock(WorkService.class),clock);
        var resume=new GenerationResumeService(tasks,projects,mapper(GenerationReviewMapper.class),generationInputs,
                mapper(GenerationContinuationMapper.class),automatic,planner,billing,new TaskCreationService(tasks,userTasks,projects,transaction()),
                runner,storage,catalog,media,transaction(),json,clock);
        ReflectionTestUtils.setField(resume,"lateRecoveries",mapper);
        return new Fixture(owner,project.id(),plan,source.value(),firstVideo,auth,service,resume,adapter,frames,storage,billing,runner);
    }
    private ObjectRow object(long owner,long id) {
        return new ObjectRow(id,owner,"TEMPORARY","hash",15,id==50 ? "image/png" : "video/mp4","temporary/"+owner+"/fixture-"+id,
                1280,720,id==50 ? null : 2000L,clock.instant());
    }
    private List<Map<String,Object>> billingSnapshot(long auth) {
        var rows=new ArrayList<>(jdbc.queryForList("SELECT * FROM billing_authorization WHERE id=?",auth));
        rows.addAll(jdbc.queryForList("SELECT * FROM media_delivery_unit WHERE authorization_id=?",auth)); return rows;
    }

    @Test void retrievesOriginalRequestOncePreservesWaiverAndQuotesOnlyEightRemainingVideos() throws Exception {
        var f=source(); var originalTask=tasks.find(f.source).orElseThrow(); var originalSteps=tasks.steps(f.source);
        var billing=billingSnapshot(f.auth); assertEquals(9,f.resume.quote(f.owner,f.source).units().size());
        var before=clock.instant(); var recovered=f.service.recover(f.owner,f.source).items().getFirst();
        assertEquals("RECOVERED",recovered.status()); assertNotNull(recovered.candidateId());
        assertFalse(recovered.retrievedAt().isBefore(before));
        assertEquals(Duration.ofHours(24),Duration.between(recovered.retrievedAt(),recovered.expiresAt()));
        assertEquals(originalTask,tasks.find(f.source).orElseThrow()); assertEquals(originalSteps,tasks.steps(f.source));
        assertEquals(billing,billingSnapshot(f.auth));
        assertEquals(8,f.resume.quote(f.owner,f.source).units().size()); assertEquals(11200000,f.resume.quote(f.owner,f.source).totalMicro());
        var repeated=f.service.recover(f.owner,f.source).items().getFirst();
        assertEquals(recovered.candidateId(),repeated.candidateId()); assertEquals(recovered.expiresAt().toEpochMilli(),repeated.expiresAt().toEpochMilli());
        verify(f.adapter,times(1)).poll(any(),eq("original-provider-id")); verify(f.adapter,never()).submit(any());
        verify(f.frames).video(any(),any(),eq("recovered"),eq("16:9")); verifyNoInteractions(f.billing,f.runner);
        var request=org.mockito.ArgumentCaptor.forClass(MediaAdapter.Input.class); verify(f.adapter).poll(request.capture(),anyString());
        assertEquals(2000,request.getValue().durationMs()); assertEquals("16:9",request.getValue().aspectRatio());
        assertNull(request.getValue().inputImage()); assertTrue(request.getValue().referenceImages().isEmpty());
    }

    @Test void ownerChildAndNonWaivedGuardsNeverPollOrCreateCandidate() throws Exception {
        var f=source();
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->f.service.recover(user(),f.source)).code());
        jdbc.update("UPDATE media_delivery_unit SET status='UNKNOWN' WHERE authorization_id=?",f.auth);
        assertEquals("UNAVAILABLE",f.service.recover(f.owner,f.source).items().getFirst().status());
        mapper(GenerationContinuationMapper.class).insert(f.source,99999,clock.instant());
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->f.service.recover(f.owner,f.source)).code());
        verifyNoInteractions(f.adapter); assertEquals(1,tasks.candidatesByTask(f.source).size());
    }

    @Test void removedOrExpiredRecoveredResultIsNeverFetchedAgainOrExtended() throws Exception {
        for (String status:List.of("DISCARDED","EXPIRED")) {
            var f=source(); var recovered=f.service.recover(f.owner,f.source).items().getFirst();
            jdbc.update("UPDATE candidate SET status=? WHERE id=?",status,recovered.candidateId());
            var result=f.service.recover(f.owner,f.source).items().getFirst(); assertEquals("UNAVAILABLE",result.status());
            assertEquals(recovered.candidateId(),result.candidateId()); assertEquals(recovered.expiresAt().toEpochMilli(),result.expiresAt().toEpochMilli());
            verify(f.adapter,times(1)).poll(any(),anyString()); verify(f.adapter,never()).submit(any());
            assertThrows(BusinessException.class,()->f.resume.quote(f.owner,f.source));
        }
    }

    @Test void activeClaimBlocksPaidContinuationAndDuplicateClickWhileNetworkDoesNotHoldProjectLock() throws Exception {
        var f=source(); var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        var file=Files.createTempFile(dir,"provider-",".mp4");
        doAnswer(call->{entered.countDown(); assertTrue(release.await(10,TimeUnit.SECONDS)); return new MediaAdapter.Poll("SUCCEEDED",file,null);})
                .when(f.adapter).poll(any(),anyString());
        var executor=Executors.newSingleThreadExecutor();
        try {
            var first=executor.submit(()->f.service.recover(f.owner,f.source)); assertTrue(entered.await(5,TimeUnit.SECONDS));
            assertEquals("CHECKING",f.service.recover(f.owner,f.source).items().getFirst().status());
            assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->f.resume.quote(f.owner,f.source)).code());
            assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,
                    ()->f.resume.resume(f.owner,f.source,new GenerationResumeService.Request("blocked",12600000L))).code());
            verifyNoInteractions(f.billing,f.runner); release.countDown();
            assertEquals("RECOVERED",first.get(10,TimeUnit.SECONDS).items().getFirst().status());
            assertFalse(mapper(GenerationLateRecoveryMapper.class).checking(f.source,clock.instant()));
            verify(f.adapter,times(1)).poll(any(),anyString());
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test void runningAndDownloadFailuresRemainRetryableWithoutAnyGenerationOrBilling() throws Exception {
        var f=source();
        when(f.adapter.poll(any(),anyString())).thenReturn(new MediaAdapter.Poll("RUNNING",null,null),
                new MediaAdapter.Poll("UNKNOWN",null,"原请求已完成，但下载结果失败（HTTP 502）","RESULT_DOWNLOAD_FAILED"),
                new MediaAdapter.Poll("RUNNING",null,"原请求已完成，下载预算已用尽","RESULT_DOWNLOAD_PENDING"),
                new MediaAdapter.Poll("UNKNOWN",null,"原请求已完成，文件尚未取得","RESULT_DOWNLOAD_PENDING"));
        assertEquals("RUNNING",f.service.recover(f.owner,f.source).items().getFirst().status());
        for (int i=0;i<3;i++) {
            var failure=f.service.recover(f.owner,f.source).items().getFirst();
            assertEquals("UNKNOWN",failure.status()); assertTrue(failure.message().contains("上游已完成"));
            assertTrue(failure.message().contains("文件尚未取回")); assertTrue(failure.message().contains("未新增扣费"));
            assertFalse(failure.message().contains("仍在处理"));
        }
        when(f.adapter.poll(any(),anyString())).thenThrow(new MediaAdapter.UnknownResultException("private detail","fixture","RESULT_DOWNLOAD_PENDING"));
        var thrown=f.service.recover(f.owner,f.source).items().getFirst();
        assertEquals("UNKNOWN",thrown.status()); assertTrue(thrown.message().contains("上游已完成")); assertFalse(thrown.message().contains("private"));
        assertEquals(1,tasks.candidatesByTask(f.source).size());
        assertEquals("WAIVED",jdbc.queryForObject("SELECT status FROM media_delivery_unit WHERE authorization_id=?",String.class,f.auth));
        verify(f.adapter,never()).submit(any()); verifyNoInteractions(f.billing,f.runner,f.frames);
    }

    @Test void stolenExpiredClaimCannotWriteCandidateAfterAReplacementOrChild() throws Exception {
        var f=source(); var file=Files.createTempFile(dir,"late-",".mp4");
        doAnswer(call->{
            transaction().executeWithoutResult(tx->{projects.lock(f.project); mapper(GenerationLateRecoveryMapper.class).claim(
                    f.owner,f.source,f.video,"replacement-token",clock.instant().plusSeconds(600),clock.instant());});
            return new MediaAdapter.Poll("SUCCEEDED",file,null);
        }).when(f.adapter).poll(any(),anyString());
        assertEquals("CHECKING",f.service.recover(f.owner,f.source).items().getFirst().status());
        verify(f.storage,never()).commitTransactional(anyLong(),any(),any()); assertEquals(1,tasks.candidatesByTask(f.source).size());
        verify(f.adapter,never()).submit(any());
    }

    @Test void recoveryBetweenQuoteAndContinuationTransactionInvalidatesAuthorizationAndDoesNotStartChild() throws Exception {
        var f=source(); var authorization=mock(com.vimix.credit.model.CreditModels.AuthorizationRow.class);
        when(authorization.id()).thenReturn(900L); when(authorization.status()).thenReturn("RESERVED");
        when(f.billing.authorize(any())).thenAnswer(call->{
            assertEquals("RECOVERED",f.service.recover(f.owner,f.source).items().getFirst().status()); return authorization;
        });
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,
                ()->f.resume.resume(f.owner,f.source,new GenerationResumeService.Request("stale-quote",12600000L))).code());
        assertTrue(mapper(GenerationContinuationMapper.class).next(f.source).isEmpty());
        verify(f.billing).releaseUnused(900); verifyNoInteractions(f.runner);
        assertEquals(8,f.resume.quote(f.owner,f.source).units().size());
    }

    @Test void renewalKeepsAnInFlightDownloadExclusivePastItsOriginalLease() throws Exception {
        var f=source(); var time=new java.util.concurrent.atomic.AtomicReference<>(clock.instant());
        Clock moving=mock(Clock.class); when(moving.instant()).thenAnswer(call->time.get());
        ReflectionTestUtils.setField(f.service,"clock",moving); ReflectionTestUtils.setField(f.resume,"clock",moving);
        var timer=mock(ScheduledThreadPoolExecutor.class); var scheduled=mock(ScheduledFuture.class);
        doReturn(scheduled).when(timer).scheduleAtFixedRate(any(Runnable.class),eq(30L),eq(30L),eq(TimeUnit.SECONDS));
        ReflectionTestUtils.setField(f.service,"heartbeat",timer);
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        doAnswer(call->{entered.countDown(); assertTrue(release.await(10,TimeUnit.SECONDS));
            return new MediaAdapter.Poll("RUNNING",null,null);}).when(f.adapter).poll(any(),anyString());
        var executor=Executors.newSingleThreadExecutor();
        try {
            var running=executor.submit(()->f.service.recover(f.owner,f.source)); assertTrue(entered.await(5,TimeUnit.SECONDS));
            var renewal=org.mockito.ArgumentCaptor.forClass(Runnable.class);
            verify(timer).scheduleAtFixedRate(renewal.capture(),eq(30L),eq(30L),eq(TimeUnit.SECONDS));
            var original=mapper(GenerationLateRecoveryMapper.class).find(f.video).orElseThrow().leaseUntil();
            time.set(time.get().plus(Duration.ofMinutes(9))); renewal.getValue().run();
            time.set(time.get().plus(Duration.ofMinutes(2))); assertTrue(time.get().isAfter(original));
            assertTrue(mapper(GenerationLateRecoveryMapper.class).checking(f.source,time.get()));
            assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->f.resume.quote(f.owner,f.source)).code());
            verifyNoInteractions(f.billing,f.runner); release.countDown(); running.get(10,TimeUnit.SECONDS);
            verify(scheduled).cancel(false);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test void candidateTransactionRollbackCleansOnlyItsNewFileAndLeavesNoOrphanMetadata() throws Exception {
        assertRollbackStorage(false);
    }

    @Test void candidateTransactionRollbackNeverDeletesAnExistingDeduplicatedObject() throws Exception {
        assertRollbackStorage(true);
    }

    private void assertRollbackStorage(boolean deduplicate) throws Exception {
        var f=source(); Path data=Files.createTempDirectory(dir,"real-storage-");
        var properties=mock(VimixProperties.class); when(properties.dataPath()).thenReturn(data);
        var probe=mock(MediaProbe.class);
        when(probe.probe(any())).thenReturn(new ProbeResult("video/mp4","mp4",MediaKind.VIDEO,1280,720,2000L));
        var realStorage=new StorageService(mapper(StorageMapper.class),probe,properties,clock);
        ObjectRow existing=null;
        if (deduplicate) {
            try (var in=new java.io.ByteArrayInputStream("fake media bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                existing=realStorage.commit(f.owner,Scope.TEMPORARY,realStorage.stage(in,1000));
            }
        }
        ReflectionTestUtils.setField(f.service,"storage",realStorage);
        var realRows=mapper(GenerationLateRecoveryMapper.class);
        var failedRows=mock(GenerationLateRecoveryMapper.class,org.mockito.AdditionalAnswers.delegatesTo(realRows));
        doThrow(new IllegalStateException("injected candidate transaction failure")).when(failedRows)
                .finish(eq(f.video),anyString(),eq("RECOVERED"),anyLong(),any(),any(),anyString());
        ReflectionTestUtils.setField(f.service,"recoveries",failedRows);
        var before=billingSnapshot(f.auth);
        assertEquals("UNKNOWN",f.service.recover(f.owner,f.source).items().getFirst().status());
        assertEquals(1,tasks.candidatesByTask(f.source).size()); assertEquals(before,billingSnapshot(f.auth));
        assertEquals(deduplicate ? 1 : 0,jdbc.queryForObject("SELECT COUNT(*) FROM storage_object WHERE owner_user_id=?",Integer.class,f.owner));
        long files;
        try (var stream=Files.walk(data)) { files=stream.filter(Files::isRegularFile).count(); }
        assertEquals(deduplicate ? 1 : 0,files);
        if (deduplicate) assertTrue(Files.isRegularFile(realStorage.path(existing)));
        assertNull(realRows.find(f.video).orElseThrow().candidateId());
        verify(f.adapter,never()).submit(any());
    }
}
