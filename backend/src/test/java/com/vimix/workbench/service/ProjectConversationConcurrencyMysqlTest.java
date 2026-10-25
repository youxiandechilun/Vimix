package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentUnitService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.AdditionalAnswers;

/** 并发请求使用独立真实MySQL连接；供应商与授权边界仅替换成不收费的本地mock。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectConversationConcurrencyMysqlTest extends ProjectConversationMysqlFixture {
    @Test void concurrentSameRequestOnlyCreatesOneIndependentFork() throws Exception {
        long owner = user(); var source = project(owner); plan(source.id(), 1); String key = key();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { await(start); return service.fork(owner, source.id(), key).id(); });
            var two = pool.submit(() -> { await(start); return service.fork(owner, source.id(), key).id(); });
            start.countDown(); assertEquals(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS));
        }
        assertEquals(2, projectService.list(owner).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=?", Integer.class, owner));
    }

    @Test void actualChatCreationHoldsTheSameProjectLockAndForkRejectsTheNewUnfinishedTurn() throws Exception {
        long owner = user(); var source = project(owner);
        var chatLocked = new CountDownLatch(1); var releaseChat = new CountDownLatch(1); var forkAttempted = new CountDownLatch(1);
        var chatProjects = mock(ProjectMapper.class, AdditionalAnswers.delegatesTo(projects));
        doAnswer(invocation -> {
            var row = projects.lock(source.id()); chatLocked.countDown(); await(releaseChat); return row;
        }).when(chatProjects).lock(source.id());
        var forkProjects = mock(ProjectMapper.class, AdditionalAnswers.delegatesTo(projects));
        doAnswer(invocation -> { forkAttempted.countDown(); return projects.lock(source.id()); }).when(forkProjects).lock(source.id());
        var forkService = conversationService(conversations, forkProjects);
        var units = mock(AgentUnitService.class); var chat = chat(source, chatProjects, units);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var sending = pool.submit(() -> chat.send(owner, source.id(), new ChatService.SendRequest("测试本轮", key(), 1L, null, 20L)));
            try {
                assertTrue(chatLocked.await(5, TimeUnit.SECONDS));
                var forking = pool.submit(() -> assertThrows(BusinessException.class,
                        () -> forkService.fork(owner, source.id(), key())).code());
                assertTrue(forkAttempted.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> forking.get(150, TimeUnit.MILLISECONDS));
                releaseChat.countDown(); sending.get(15, TimeUnit.SECONDS);
                assertEquals(ErrorCode.CONFLICT, forking.get(15, TimeUnit.SECONDS));
            } finally { releaseChat.countDown(); }
        }
        assertEquals(1, projectService.list(owner).size()); assertEquals(2, count("project_message", source.id()));
        assertEquals(1, count("business_task", source.id()));
        verify(units).start(any());
    }

    private ChatService chat(ProjectRow project, ProjectMapper projectRows, AgentUnitService units) {
        var model = new ModelRow(1, "text", "本地测试文字", "TEXT", "openai-completions", "fixture", "http://fixture.invalid", null,
                "fixture", true, null, 128000, 8000, "text", null, false, null, true, false, true, Instant.EPOCH, null);
        var catalog = mock(ModelCatalogService.class);
        when(catalog.resolve(project.userId(), Kind.TEXT, 1L)).thenReturn(new Resolved(model,
                new PriceRow(2, 1, 1, null, null, null, null, null, null, Instant.EPOCH, true, Instant.EPOCH), "USER"));
        var billing = mock(BillingService.class);
        when(billing.authorize(any())).thenReturn(new AuthorizationRow(50, project.userId(), "fixture-auth", "CHAT", project.id(),
                null, null, 1, 2, 20_000_000, 0, 0, "ACTIVE", 0, 0, null, true, Instant.EPOCH));
        var audio = mock(ChatAudioService.class);
        when(audio.prepare(project.userId(), project.id())).thenReturn(new ChatAudioService.Preparation(List.of(), null));
        var feedback = mock(CandidateFeedbackContextService.class);
        when(feedback.prepare(eq(project.userId()), eq(project.id()), isNull(), anyBoolean()))
                .thenReturn(CandidateFeedbackContextService.Context.none());
        var assets = mock(AssetService.class); when(assets.byIds(anyLong(), anyList())).thenReturn(List.of());
        return new ChatService(projectService, mock(ProjectBriefService.class), projectRows, tasks, catalog, billing, units,
                assets, mock(StorageService.class), transaction(), mock(RepeatConfigService.class), json, clock, audio, Runnable::run,
                new TaskCreationService(tasks, userTasks, projectRows, transaction()), mock(ChatStreamService.class), feedback, mock(CreativeReferenceService.class), mock(PlanService.class));
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS)); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
    }
}
