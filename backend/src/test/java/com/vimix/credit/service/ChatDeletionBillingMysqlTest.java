package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentUnitService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.service.CandidateFeedbackContextService;
import com.vimix.workbench.service.ChatAudioService;
import com.vimix.workbench.service.ChatService;
import com.vimix.workbench.service.ProjectBriefService;
import com.vimix.workbench.service.ProjectService;
import com.vimix.workbench.service.RepeatConfigService;
import com.vimix.workbench.service.TaskCreationService;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.AdditionalAnswers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 删除与发送交错使用真实MySQL授权、预占与释放，不调用收费模型。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatDeletionBillingMysqlTest extends SdkBillingMysqlFixture {
    @Test void deletionAfterAuthorizationBeforeTaskCreationReleasesTheUnusedReservation() throws Exception {
        var owner=unit(0); var project=project(owner.userId()); var units=mock(AgentUnitService.class);
        var authorized=new CountDownLatch(1); var release=new CountDownLatch(1);
        var heldBilling=mock(BillingService.class,AdditionalAnswers.delegatesTo(billing));
        doAnswer(call -> {
            var auth=billing.authorize(call.getArgument(0)); authorized.countDown(); await(release); return auth;
        }).when(heldBilling).authorize(any());
        var chat=chat(project,projects,heldBilling,units); String key="deleted-before-create";
        try(var pool=Executors.newSingleThreadExecutor()) {
            var sending=pool.submit(() -> assertThrows(BusinessException.class,() -> chat.send(owner.userId(),project.id(),request(key))).code());
            try {
                assertTrue(authorized.await(5,TimeUnit.SECONDS));
                assertEquals(1_000_000,scalar("SELECT reserved_micro FROM credit_account WHERE user_id="+owner.userId()));
                new TransactionTemplate(manager).executeWithoutResult(ignored -> projectService(projects).delete(owner.userId(),project.id()));
            } finally { release.countDown(); }
            assertEquals(ErrorCode.NOT_FOUND,sending.get(10,TimeUnit.SECONDS));
        }
        var auth=authorizations.findByKey(owner.userId(),"chat:"+project.id()+":"+key).orElseThrow();
        assertEquals("RELEASED",auth.status()); assertEquals(0,auth.settledMicro());
        assertEquals(0,scalar("SELECT reserved_micro FROM credit_account WHERE user_id="+owner.userId()));
        assertEquals(1_000_000,scalar("SELECT balance_micro FROM credit_account WHERE user_id="+owner.userId()));
        assertEquals(0,scalar("SELECT COUNT(*) FROM business_task WHERE project_id="+project.id()));
        assertEquals(0,scalar("SELECT COUNT(*) FROM project_message WHERE project_id="+project.id()));
        assertEquals(1,scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id="+auth.id()+" AND entry_type='RELEASE'"));
        assertEquals(0,scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id="+auth.id()+" AND entry_type='SETTLE'"));
        verifyNoInteractions(units);
    }

    @Test void failedDuplicateCreationDoesNotReleaseTheAuthorizationAlreadyAttachedToAnExistingTask() {
        var owner=unit(0); var project=project(owner.userId()); var units=mock(AgentUnitService.class);
        var repeatRows=mock(ProjectMapper.class,AdditionalAnswers.delegatesTo(projects));
        // 重现两个请求都在首个提交前通过幂等前置查询，第二个随后在唯一约束处冲突。
        doReturn(Optional.empty()).when(repeatRows).messageByClientId(project.id(),"same-client-key");
        var chat=chat(project,repeatRows,billing,units);
        chat.send(owner.userId(),project.id(),request("same-client-key"));
        var before=authorizations.findByKey(owner.userId(),"chat:"+project.id()+":same-client-key").orElseThrow();
        assertThrows(DataIntegrityViolationException.class,() -> chat.send(owner.userId(),project.id(),request("same-client-key")));
        assertEquals(before,billing.authorization(before.id())); assertEquals("RESERVED",before.status());
        assertEquals(1_000_000,scalar("SELECT reserved_micro FROM credit_account WHERE user_id="+owner.userId()));
        assertEquals(1,scalar("SELECT COUNT(*) FROM business_task WHERE project_id="+project.id()));
        assertEquals(0,scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id="+before.id()+" AND entry_type='RELEASE'"));
        verify(units,times(1)).start(any());
    }

    private ProjectRow project(long owner) {
        var id=new GeneratedId(); var now=Clock.systemUTC().instant();
        projects.insert(id,new ProjectRow(0,owner,null,"SAME_STYLE","NONE","私库删除并发","DRAFT",null,null,null,null,null,now,now),now);
        return projects.find(owner,id.value()).orElseThrow();
    }

    private ProjectService projectService(ProjectMapper rows) {
        return new ProjectService(rows,mock(CreatorService.class),mock(ReferenceService.class),Clock.systemUTC(),generationInputs);
    }

    private ChatService chat(ProjectRow project,ProjectMapper rows,BillingService billingService,AgentUnitService units) {
        when(catalog.resolve(project.userId(),Kind.TEXT,99L))
                .thenReturn(new Resolved(SdkBillingPolicyTest.model(),SdkBillingPolicyTest.price(),"USER"));
        var audio=mock(ChatAudioService.class);
        when(audio.prepare(project.userId(),project.id())).thenReturn(new ChatAudioService.Preparation(List.of(),null));
        var feedback=mock(CandidateFeedbackContextService.class);
        when(feedback.prepare(eq(project.userId()),eq(project.id()),isNull(),anyBoolean()))
                .thenReturn(CandidateFeedbackContextService.Context.none());
        var assets=mock(AssetService.class); when(assets.byIds(anyLong(),anyList())).thenReturn(List.of());
        var transactions=new TransactionTemplate(manager);
        return new ChatService(projectService(rows),mock(ProjectBriefService.class),rows,tasks,catalog,billingService,units,
                assets,mock(StorageService.class),transactions,mock(RepeatConfigService.class),JsonMapper.builder().build(),
                Clock.systemUTC(),audio,Runnable::run,new TaskCreationService(tasks,userTasks,rows,transactions),chatStreams,feedback,mock(com.vimix.workbench.service.CreativeReferenceService.class),mock(com.vimix.workbench.service.PlanService.class));
    }

    private static ChatService.SendRequest request(String key) {
        return new ChatService.SendRequest("隔离并发消息",key,99L,null,1L);
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10,TimeUnit.SECONDS)); }
        catch(InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
    }
}
