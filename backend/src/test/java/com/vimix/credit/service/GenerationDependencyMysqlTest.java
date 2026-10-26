package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.*;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 私有 MySQL 验证持久依赖、所有者隔离、重启和两种媒体各自释放预算。 */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationDependencyMysqlTest extends SdkBillingMysqlFixture {
    @TempDir Path dir;
    private final Clock clock=Clock.systemUTC();

    @Test void interruptionKeepsQueuedDependenciesAndSourceFailureReleasesBothMediaAuthorizations() {
        var f=pipeline(); long first=f.steps.getFirst();
        assertTrue(f.completion.begin(f.task,first));
        assertTrue(f.completion.submitted(f.task,first,"original-request"));
        f.completion.interrupted(f.task);
        var states=tasks.steps(f.task);
        assertEquals(List.of("UNKNOWN","QUEUED","QUEUED","QUEUED"),states.stream().map(s -> s.status()).toList());
        assertEquals("original-request",states.getFirst().providerTaskId());
        assertEquals(4_000,credits.account(f.user).orElseThrow().reservedMicro());
        assertFalse(generationInputs.resumableTasks(100).contains(f.task));
        assertEquals("GENERATED_IMAGE",generationInputs.find(f.steps.get(1)).orElseThrow().inputMode());
        assertEquals(first,generationInputs.find(f.steps.get(1)).orElseThrow().sourceStepId());

        f.completion.finish(f.task,first,"FAILED","original-request","KEYFRAME_FAILED","原请求已确认失败");
        assertTrue(generationInputs.resumableTasks(100).contains(f.task));
        f.runner.resume(f.task);
        assertEquals("FAILED",tasks.find(f.task).orElseThrow().status());
        assertTrue(tasks.steps(f.task).stream().allMatch(s -> "FAILED".equals(s.status())));
        assertEquals(0,credits.account(f.user).orElseThrow().reservedMicro());
        assertEquals(1_000_000,credits.account(f.user).orElseThrow().balanceMicro());
        assertEquals("RELEASED",billing.authorization(f.imageAuth).status());
        assertEquals("RELEASED",billing.authorization(f.videoAuth).status());
        assertFalse(f.completion.begin(f.task,first));
        long ledger=credits.ledgerCount(f.user,null); f.runner.resume(f.task);
        assertEquals(ledger,credits.ledgerCount(f.user,null));
    }

    @Test void dependencyMapperRejectsForeignUserOtherTaskAndForwardDependency() {
        var first=pipeline(); var second=pipeline(); long target=first.steps.get(1);
        assertEquals(first.steps.getFirst(),generationInputs.dependency(first.user,target).orElseThrow().sourceStepId());
        assertTrue(generationInputs.dependency(second.user,target).isEmpty());
        sql("UPDATE task_media_input SET source_step_id="+second.steps.getFirst()+" WHERE step_id="+target);
        assertTrue(generationInputs.dependency(first.user,target).isEmpty());
        sql("UPDATE task_media_input SET source_step_id="+first.steps.get(2)+" WHERE step_id="+target);
        assertTrue(generationInputs.dependency(first.user,target).isEmpty());
    }

    @Test void administratorClosingUnknownImageAlsoCancelsLaterQueuedImagesAndReleasesVideos() {
        var f=pipeline(); long first=f.steps.getFirst();
        assertTrue(f.completion.begin(f.task,first));
        assertTrue(f.completion.submitted(f.task,first,"original-admin-closed"));
        f.completion.finish(f.task,first,"UNKNOWN","original-admin-closed","RESULT_UNKNOWN","等待原请求核实");
        f.completion.complete(f.task);
        assertEquals("RUNNING",tasks.find(f.task).orElseThrow().status(),"尚有后续排队单位");
        // 模拟对账人员已将该阶段纳入待核；关闭授权不能遗留未来排队的同类步骤。
        authorizations.updateStatus(f.imageAuth,"RECONCILING",clock.instant());
        billing.waivePending(f.imageAuth);
        var closed=generationInputs.closedUnknownSteps(100).stream().filter(s -> s.taskId()==f.task).map(s -> s.id()).toList();
        assertEquals(List.of(first,f.steps.get(2)),closed,"已关闭授权覆盖未知原图和未来尚未提交图片");

        f.runner.recoverUnknown();

        assertEquals(List.of("CANCELLED","FAILED","CANCELLED","FAILED"),tasks.steps(f.task).stream().map(s -> s.status()).toList());
        assertEquals("CANCELLED",tasks.find(f.task).orElseThrow().status());
        assertEquals(0,credits.account(f.user).orElseThrow().reservedMicro());
        assertEquals(1_000_000,credits.account(f.user).orElseThrow().balanceMicro());
        assertEquals("RELEASED",billing.authorization(f.imageAuth).status());
        assertEquals("RELEASED",billing.authorization(f.videoAuth).status());
    }

    @Test void queuedPipelineSurvivesRestartAndKeepsExpiredSourceObjectReferencedUntilFinished() {
        var f=pipeline(); f.completion.interrupted(f.task);
        assertTrue(tasks.steps(f.task).stream().allMatch(s -> "QUEUED".equals(s.status())));
        assertTrue(generationInputs.resumableTasks(100).contains(f.task));
        var objectId=new GeneratedId();
        storageObjects.insert(objectId,new ObjectRow(0,f.user,"TEMPORARY","a".repeat(64),1,"image/png",
                "temporary/test-source-"+f.task,720,1280,null,clock.instant()),clock.instant());
        tasks.updateStep(f.steps.getFirst(),"SUCCEEDED",null,null,null,clock.instant());
        var candidateId=new GeneratedId();
        tasks.insertCandidate(candidateId,new CandidateRow(0,f.user,1,f.task,f.steps.getFirst(),1,"IMAGE","原步骤",
                objectId.value(),null,"EXPIRED",false,false,clock.instant(),clock.instant()));
        assertEquals(candidateId.value(),generationInputs.dependency(f.user,f.steps.get(1)).orElseThrow().candidateId());
        assertTrue(storageObjects.referenceCount(objectId.value())>0,"候选过期仍须保留活动依赖使用的原文件");
        tasks.updateStatus(f.task,"FAILED",null,null,clock.instant());
        assertEquals(0,storageObjects.referenceCount(objectId.value()));
    }

    private record Fixture(long user,long task,long imageAuth,long videoAuth,List<Long> steps,
            MediaTaskCompletionService completion,GenerationRunner runner) { }

    private Fixture pipeline() {
        var owner=unit(0); billing.finalizeAuthorization(owner.taskId());
        long imageModel=owner.userId()*10,videoModel=imageModel+1;
        for (long model:List.of(imageModel,videoModel)) {
            String kind=model==imageModel ? "IMAGE" : "VIDEO";
            sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,created_at,updated_at) VALUES ("
                    +model+",'dependency-"+model+"','私库媒体','"+kind+"','local-test','test','model',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        }
        var image=billing.authorize(new BillingService.AuthorizationRequest(owner.userId(),"dep-image-"+imageModel,
                "GENERATE",null,null,null,imageModel,imageModel,2_000,2,1_000,false));
        var video=billing.authorize(new BillingService.AuthorizationRequest(owner.userId(),"dep-video-"+videoModel,
                "GENERATE",null,null,null,videoModel,videoModel,2_000,2,1_000,false));
        var taskId=new GeneratedId();
        tasks.insert(taskId,new TaskRow(0,owner.userId(),null,null,"GENERATE","RUNNING","dep-task-"+imageModel,
                null,null,null,null,null,0,4,null,null,null,null,false,clock.instant(),clock.instant()),clock.instant());
        tasks.insertTaskAuthorization(taskId.value(),"IMAGE",image.id()); tasks.insertTaskAuthorization(taskId.value(),"VIDEO",video.id());
        List<Long> ids=new ArrayList<>();
        for (int number=1;number<=4;number++) {
            boolean isImage=number%2==1; var id=new GeneratedId();
            tasks.insertStep(id,taskId.value(),number,isImage ? "IMAGE" : "VIDEO",null,"local-test"); ids.add(id.value());
            generationInputs.insert(new InputRow(id.value(),isImage ? "IMAGES" : "VIDEOS",isImage ? imageModel : videoModel,
                    "镜头"+number,3000,(number+1)/2,null,null,null,"[]",Instant.now(),isImage ? null : ids.get(number-2),
                    isImage ? "DIRECT" : "GENERATED_IMAGE"));
        }
        var storage=mock(StorageService.class);
        var inputService=new GenerationInputService(generationInputs,mock(AssetService.class),storage,
                mock(CandidateMediaAccess.class),JsonMapper.builder().build(),clock);
        var completion=new MediaTaskCompletionService(tasks,projects,billing,inputService,mock(AdminAuthService.class),
                new TransactionTemplate(manager),clock,new MediaRecoveryProperties(5,5));
        var properties=mock(VimixProperties.class); when(properties.dataPath()).thenReturn(dir);
        var runner=new GenerationRunner(tasks,projects,mock(PlanService.class),generationInputs,catalog,List.of(),inputService,
                storage,billing,properties,Runnable::run,clock,completion);
        return new Fixture(owner.userId(),taskId.value(),image.id(),video.id(),List.copyOf(ids),completion,runner);
    }
}
