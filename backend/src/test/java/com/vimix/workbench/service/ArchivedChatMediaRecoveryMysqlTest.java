package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.ProbeResult;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.common.config.VimixProperties;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.service.media.MediaAdapter;
import com.vimix.workbench.service.media.MediaAdapter.Input;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionTemplate;

/** 私有 MySQL 验证：聊天与方案删除后，原供应商任务仍能补交付并记录结算；不调用外部模型。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchivedChatMediaRecoveryMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir Path dataDir;

    @Test void deletedArchivedChatStillReceivesItsOriginalProviderResultAndCompletesTheTask() throws Exception {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        long task=task(owner,project.id(),"GENERATE","UNKNOWN"), shot=plans.shots(plan).getFirst().id();
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,task);
        String authKey=key(), providerTask="original-provider-"+key();
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,model_config_id,price_version_id,"
                + "max_micro,status,created_at,updated_at) VALUES (?,?,'IMAGE',?,99,1,100,'RECONCILING',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                owner,authKey,project.id());
        long authorization=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",
                Long.class,owner,authKey);
        tasks.insertTaskAuthorization(task,"IMAGE",authorization);
        // Use the same Instant/JDBC conversion as platform requests; a naked UTC_TIMESTAMP
        // in a non-UTC session would make this fresh result appear eight hours overdue.
        var submitted=java.sql.Timestamp.from(clock.instant());
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,shot_id,status,provider_task_id,started_at,finished_at)"
                + " VALUES (?,1,'IMAGE',?,'UNKNOWN',?,?,?)",task,shot,providerTask,submitted,submitted);
        long step=tasks.steps(task).getFirst().id();
        service.archive(owner,project.id(),true); projectService.delete(owner,project.id());
        assertTrue(projects.find(owner,project.id()).isEmpty()); assertTrue(plans.find(plan).isEmpty());
        assertEquals("图片提示词",generationInputs.find(step).orElseThrow().prompt());

        Path result=dataDir.resolve("provider-result.png");
        assertTrue(ImageIO.write(new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB),"png",result.toFile()));
        var storage=mock(StorageService.class); var billing=mock(BillingService.class);
        var catalog=mock(ModelCatalogService.class); var adapter=mock(MediaAdapter.class);
        var properties=mock(VimixProperties.class); var missingPlans=mock(PlanService.class);
        var auth=mock(AuthorizationRow.class); var model=mock(ModelRow.class);
        when(auth.id()).thenReturn(authorization);
        when(auth.status()).thenReturn("RECONCILING"); when(auth.modelConfigId()).thenReturn(99L);
        when(billing.authorization(authorization)).thenReturn(auth);
        when(billing.lockAuthorization(authorization)).thenReturn(auth);
        when(catalog.model(99)).thenReturn(model); when(model.id()).thenReturn(99L);
        when(adapter.supports(model)).thenReturn(true);
        when(adapter.poll(any(Input.class),eq(providerTask))).thenReturn(new MediaAdapter.Poll("SUCCEEDED",result,null));
        when(properties.dataPath()).thenReturn(dataDir); when(properties.candidateTtlHours()).thenReturn(24);
        var staged=new StorageService.Staged(result,"fixture-sha",Files.size(result),
                new ProbeResult("image/png","png",MediaKind.IMAGE,1,1,null));
        var object=new ObjectRow(901,owner,"TEMPORARY","fixture-sha",Files.size(result),"image/png",
                "fixture/result.png",1,1,null,clock.instant());
        when(storage.stage(any(InputStream.class),anyLong())).thenReturn(staged);
        when(storage.commit(owner,Scope.TEMPORARY,staged)).thenReturn(object);
        var inputs=new GenerationInputService(generationInputs,mock(AssetService.class),storage,
                mock(CandidateMediaAccess.class),json,clock);
        var completion=new MediaTaskCompletionService(tasks,projects,billing,inputs,mock(AdminAuthService.class),
                new TransactionTemplate(manager),clock,new MediaRecoveryProperties(5,5));
        var runner=new GenerationRunner(tasks,projects,missingPlans,generationInputs,catalog,List.of(adapter),inputs,
                storage,billing,properties,Runnable::run,clock,completion);

        runner.recoverUnknown();

        var polled=ArgumentCaptor.forClass(Input.class); verify(adapter).poll(polled.capture(),eq(providerTask));
        assertEquals(Kind.IMAGE,polled.getValue().kind()); assertSame(model,polled.getValue().model());
        assertEquals("图片提示词",polled.getValue().prompt()); assertEquals(3000,polled.getValue().durationMs());
        assertNull(polled.getValue().inputImage()); assertNull(polled.getValue().inputVideo());
        assertTrue(polled.getValue().referenceImages().isEmpty()); verify(adapter,never()).submit(any());
        var candidates=tasks.candidatesByTask(task); assertEquals(1,candidates.size()); var candidate=candidates.getFirst();
        assertEquals(owner,candidate.userId()); assertEquals(project.id(),candidate.projectId());
        assertEquals(task,candidate.taskId()); assertEquals(step,candidate.stepId()); assertEquals(901L,candidate.objectId());
        assertEquals(1,candidate.shotNo()); assertEquals("IMAGE",candidate.kind()); assertEquals("AVAILABLE",candidate.status());
        assertEquals(Duration.ofHours(24),Duration.between(candidate.generatedAt(),candidate.expiresAt()));
        assertEquals("SUCCEEDED",tasks.steps(task).getFirst().status()); assertEquals("SUCCEEDED",tasks.find(task).orElseThrow().status());
        var settlement=inOrder(billing); settlement.verify(billing).recordMediaUnit(authorization,"task:"+task+":step:1",step,"DELIVERED");
        settlement.verify(billing).finalizeAuthorization(authorization);
        verifyNoInteractions(missingPlans); assertTrue(projects.find(owner,project.id()).isEmpty());
        assertTrue(plans.find(plan).isEmpty());
    }
}
