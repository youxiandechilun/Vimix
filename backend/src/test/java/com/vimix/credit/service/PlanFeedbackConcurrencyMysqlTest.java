package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.PlanService.PlanDraft;
import com.vimix.workbench.service.PlanService.ShotDraft;
import com.vimix.workbench.service.ProjectService;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.AdditionalAnswers;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

/** 隔离 MySQL 的实际项目行锁与事务：旧图反馈不能在等待期间覆盖用户的新草稿。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PlanFeedbackConcurrencyMysqlTest extends SdkBillingMysqlFixture {
    private PlanMapper planRows;

    @BeforeAll
    void planMapper() {
        var config = new Configuration(new Environment("plan-feedback-private-test", new SpringManagedTransactionFactory(),
                manager.getDataSource()));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(PlanMapper.class);
        planRows = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config)).getMapper(PlanMapper.class);
    }

    @Test
    void waitingFeedbackRejectsNewCommittedDraftEvenWithOlderRepeatableReadSnapshot() throws Exception {
        var fixture = planFixture();
        var attemptedLock = new CountDownLatch(1);
        var lockingProjects = mock(ProjectMapper.class, AdditionalAnswers.delegatesTo(projects));
        doAnswer(inv -> { attemptedLock.countDown(); return projects.lock(inv.getArgument(0)); })
                .when(lockingProjects).lock(fixture.project());
        var feedbackPlans = service(lockingProjects);
        var normalPlans = service(projects);
        var oldSnapshotRead = new CountDownLatch(1);
        var beginFeedbackSave = new CountDownLatch(1);
        var newDraftUncommitted = new CountDownLatch(1);
        var commitNewDraft = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var feedback = pool.submit(() -> assertThrows(BusinessException.class, () -> new TransactionTemplate(manager).execute(ignored -> {
                assertEquals(fixture.plan(), feedbackPlans.latest(fixture.project()).id());
                oldSnapshotRead.countDown(); await(beginFeedbackSave);
                return feedbackPlans.save(fixture.user(), fixture.project(),
                        draft("旧图片优化"), "AGENT", fixture.plan(), false, fixture.plan());
            })).code());
            assertTrue(oldSnapshotRead.await(5, TimeUnit.SECONDS));
            var userSave = pool.submit(() -> new TransactionTemplate(manager).execute(ignored -> {
                var saved = normalPlans.save(fixture.user(), fixture.project(), draft("用户新修改"), "USER", fixture.plan(), false);
                newDraftUncommitted.countDown(); await(commitNewDraft); return saved.plan().id();
            }));
            assertTrue(newDraftUncommitted.await(5, TimeUnit.SECONDS));
            beginFeedbackSave.countDown();
            assertTrue(attemptedLock.await(5, TimeUnit.SECONDS));
            try { assertThrows(TimeoutException.class, () -> feedback.get(200, TimeUnit.MILLISECONDS)); }
            finally { commitNewDraft.countDown(); }
            long newPlan = userSave.get(5, TimeUnit.SECONDS);
            assertEquals(ErrorCode.VERSION_CONFLICT, feedback.get(5, TimeUnit.SECONDS));
            assertEquals(newPlan, normalPlans.latest(fixture.project()).id());
            assertEquals("用户新修改", normalPlans.detail(fixture.user(), newPlan).plan().scriptText());
            assertEquals(2, planRows.versions(fixture.project()).size());
        } finally {
            beginFeedbackSave.countDown(); commitNewDraft.countDown();
        }
    }

    @Test
    void ordinarySaveWaitsForFeedbackAndAppendsWithoutReusingVersionNumber() throws Exception {
        var fixture = planFixture(); var plans = service(projects);
        var feedbackWritten = new CountDownLatch(1); var commitFeedback = new CountDownLatch(1);
        var lockingProjects = mock(ProjectMapper.class, AdditionalAnswers.delegatesTo(projects));
        var normalAttempted = new CountDownLatch(1);
        doAnswer(inv -> { normalAttempted.countDown(); return projects.lock(inv.getArgument(0)); })
                .when(lockingProjects).lock(fixture.project());
        var normalPlans = service(lockingProjects);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var feedback = pool.submit(() -> new TransactionTemplate(manager).execute(ignored -> {
                var saved = plans.save(fixture.user(), fixture.project(), draft("优化后的草稿"), "AGENT", fixture.plan(), false,
                        fixture.plan());
                feedbackWritten.countDown(); await(commitFeedback); return saved.plan().id();
            }));
            assertTrue(feedbackWritten.await(5, TimeUnit.SECONDS));
            var ordinary = pool.submit(() -> normalPlans.save(fixture.user(), fixture.project(), draft("用户后续修改"),
                    "USER", fixture.plan(), false));
            assertTrue(normalAttempted.await(5, TimeUnit.SECONDS));
            try { assertThrows(TimeoutException.class, () -> ordinary.get(200, TimeUnit.MILLISECONDS)); }
            finally { commitFeedback.countDown(); }
            long feedbackId = feedback.get(5, TimeUnit.SECONDS);
            var newest = ordinary.get(5, TimeUnit.SECONDS);
            assertEquals(3, newest.plan().versionNo());
            assertEquals("用户后续修改", newest.plan().scriptText());
            assertEquals("SUPERSEDED", planRows.find(feedbackId).orElseThrow().status());
            assertEquals(3, planRows.versions(fixture.project()).size());
        } finally { commitFeedback.countDown(); }
    }

    @Test
    void guardedSaveChecksOwnershipAndPreservesCurrentDraftOnStaleExpectation() {
        var fixture = planFixture(); var plans = service(projects);
        var latest = plans.save(fixture.user(), fixture.project(), draft("新草稿"), "USER", fixture.plan(), false);
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class, () -> plans.save(fixture.user(),
                fixture.project(), draft("旧反馈"), "AGENT", fixture.plan(), false, fixture.plan())).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> plans.save(fixture.user() + 1,
                fixture.project(), draft("越权反馈"), "AGENT", latest.plan().id(), false, latest.plan().id())).code());
        assertEquals(latest.plan().id(), plans.latest(fixture.project()).id());
        assertEquals(2, planRows.versions(fixture.project()).size());
    }

    private PlanService service(ProjectMapper lockingProjects) {
        var clock = Clock.systemUTC();
        var projectService = new ProjectService(projects, mock(CreatorService.class), mock(ReferenceService.class), clock, generationInputs);
        var target = new PlanService(planRows, projectService, mock(AssetService.class), clock, lockingProjects);
        var proxy = new ProxyFactory(target); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (PlanService) proxy.getProxy();
    }
    private record Fixture(long user, long project, long plan) { }
    private Fixture planFixture() {
        var unit = unit(0); long user = unit.userId(), project = user * 1000;
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES (" + project + "," + user
                + ",'SAME_STYLE','并发测试','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        var plan = service(projects).save(user, project, draft("原始方案"), "USER", null, false);
        return new Fixture(user, project, plan.plan().id());
    }
    private static PlanDraft draft(String text) {
        return new PlanDraft(text, "主题", text, null, null, null, null, List.of(
                new ShotDraft(1000, "画面", "口播", null, null, "IMAGE_TO_VIDEO", text, null, List.of())));
    }
    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS), "并发测试等待超过上限"); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
    }
}
