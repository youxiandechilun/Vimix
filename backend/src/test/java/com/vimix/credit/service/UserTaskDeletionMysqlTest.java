package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.workbench.controller.UserTaskController;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationInputService;
import com.vimix.workbench.service.GenerationPlanner;
import com.vimix.workbench.service.GenerationReviewService;
import com.vimix.workbench.service.GenerationRunner;
import com.vimix.workbench.service.GenerationService;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.TaskCreationService;
import com.vimix.workbench.service.UserTaskService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 随机私有 MySQL 库和真实 HTTP，验证删除资源仅限用户任务列表条目。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UserTaskDeletionMysqlTest extends SdkBillingMysqlFixture {
    @TempDir Path serverRoot;
    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    private UserTaskService query() { return new UserTaskService(userTasks); }

    @Test
    void finishedEntryDeletionIsTenantScopedAndHiddenFromEveryPublicQuery() throws Exception {
        var owner = unit(500_000); var other = unit(500_000); long id = owner.taskId();
        status(id, "FAILED");
        sql("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (" + id + ",1,'ANALYSIS','FAILED')");
        try (var http = http(owner.userId(), other.userId())) {
            assertEquals(401, request(http, "DELETE", "/api/v1/tasks/" + id, null).statusCode());
            var foreign = request(http, "DELETE", "/api/v1/tasks/" + id, "other");
            var missing = request(http, "DELETE", "/api/v1/tasks/999999999", "owner");
            assertEquals(404, foreign.statusCode()); assertEquals(404, missing.statusCode());
            assertEquals(json.readTree(missing.body()).get("message"), json.readTree(foreign.body()).get("message"));
            assertEquals(1, data(request(http, "GET", "/api/v1/tasks?status=FAILED", "owner")).get("total").asInt());
            var removed = request(http, "DELETE", "/api/v1/tasks/" + id, "owner");
            assertTrue(data(removed).isNull());
            assertEquals("OK", json.readTree(removed.body()).get("code").asString());
            assertEquals(0, data(request(http, "GET", "/api/v1/tasks", "owner")).get("total").asInt());
            var filtered = data(request(http, "GET", "/api/v1/tasks?status=FAILED&type=CHAT", "owner"));
            assertEquals(0, filtered.get("total").asInt()); assertEquals(0, filtered.get("list").size());
            assertEquals(404, request(http, "GET", "/api/v1/tasks/" + id + "/activity", "owner").statusCode());
            assertEquals(404, request(http, "DELETE", "/api/v1/tasks/" + id, "owner").statusCode());
        }
        assertTrue(userTasks.findOwned(owner.userId(), id).isEmpty());
        assertTrue(userTasks.stepsOwned(owner.userId(), id).isEmpty());
        assertEquals(1, tasks.steps(id).size());
        assertEquals(id, tasks.find(id).orElseThrow().id());
        assertTrue(userTasks.findOwned(other.userId(), other.taskId()).isPresent());
    }

    @Test
    void finishedAndUnknownStatusesAllowDeletionWhileActiveStatusesReturn409() throws Exception {
        var owner = unit(500_000); var other = unit(500_000); long id = owner.taskId();
        try (var http = http(owner.userId(), other.userId())) {
            for (String state : List.of("QUEUED", "RUNNING", "CANCEL_REQUESTED")) {
                status(id, state);
                var response = request(http, "DELETE", "/api/v1/tasks/" + id, "owner");
                assertEquals(409, response.statusCode(), state);
                assertEquals("CONFLICT", json.readTree(response.body()).get("code").asString());
                assertEquals("任务尚未结束，暂时不能删除，请等待任务结束后再试",
                        json.readTree(response.body()).get("message").asString());
                assertTrue(userTasks.findOwned(owner.userId(), id).isPresent());
                assertEquals(state, tasks.find(id).orElseThrow().status());
            }
            for (String state : List.of("SUCCEEDED", "FAILED", "PARTIAL", "CANCELLED", "UNKNOWN")) {
                status(id, state);
                assertTrue(data(request(http, "DELETE", "/api/v1/tasks/" + id, "owner")).isNull(), state);
                assertEquals(state, tasks.find(id).orElseThrow().status());
                // 同一测试复用执行对象；生产只在新任务创建时登记条目，不提供恢复入口。
                userTasks.insertEntry(owner.userId(), id);
            }
        }
    }

    @Test
    void deletionPreservesReportsExecutionIdempotencyUnknownChargesAndAllLedgerAmounts() {
        var owner = unit(500_000); long id = owner.taskId(), user = owner.userId(), reference = user * 1000;
        var settled = charge(owner, "settled"); var unknown = charge(owner, "unknown");
        assertTrue(service.authorize(owner, settled).allowed());
        record(owner, settled, "settled", 1, new Tokens(10L, 2L, 3L, 4L));
        assertTrue(service.authorize(owner, unknown).allowed()); record(owner, unknown, "unknown", 1, null);
        assertEquals("RECONCILING", billing.finalizeAuthorization(user).status());
        assertTrue(scalar("SELECT COUNT(*) FROM credit_ledger WHERE user_id=" + user) > 0);
        sql("INSERT INTO creator(id,user_id,platform,source_uid,nickname,home_url,sync_status,is_dev,created_at) VALUES ("
                + reference + "," + user + ",'DOUYIN','delete-test','测试博主','https://example.test/','IDLE',1,UTC_TIMESTAMP(3))");
        sql("INSERT INTO reference_video(id,user_id,creator_id,platform,source_video_id,title,share_url,media_status,analysis_status,is_dev,created_at) VALUES ("
                + reference + "," + user + "," + reference + ",'DOUYIN','delete-test','测试视频','https://example.test/','FETCHED','DONE',1,UTC_TIMESTAMP(3))");
        sql("INSERT INTO video_analysis(user_id,reference_video_id,task_id,version_no,status,edited_by_user,is_dev,created_at) VALUES ("
                + user + "," + reference + "," + id + ",1,'DONE',0,1,UTC_TIMESTAMP(3))");
        status(id, "UNKNOWN");
        var step = new GeneratedId();
        var now = Instant.now();
        tasks.insertStep(step, id, 1, "VIDEO", null, "model:99");
        tasks.updateStep(step.value(), "UNKNOWN", "original-provider-task", "RESULT_UNKNOWN", "结果待核实", now);
        tasks.insertTaskAuthorization(id, "VIDEO", user);
        var before = tasks.find(id).orElseThrow();
        var authorization = billing.authorization(user);
        var settledCall = calls.find(settled.id()).orElseThrow();
        var unknownCall = calls.find(unknown.id()).orElseThrow();
        List<Long> amounts = retainedAmounts(user);
        query().delete(user, id);
        assertEquals(before, tasks.find(id).orElseThrow());
        assertEquals(id, tasks.findByKey(user, before.idempotencyKey()).orElseThrow().id());
        assertEquals(owner.unitId(), tasks.unit(owner.unitId()).orElseThrow().unitId());
        assertEquals(1, scalar("SELECT COUNT(*) FROM video_analysis WHERE task_id=" + id));
        assertEquals(2, scalar("SELECT COUNT(*) FROM sdk_billing_call WHERE authorization_id=" + user));
        assertEquals(1, scalar("SELECT COUNT(*) FROM sdk_billing_call WHERE authorization_id=" + user + " AND status='UNKNOWN'"));
        assertEquals(2, scalar("SELECT COUNT(*) FROM usage_call WHERE authorization_id=" + user));
        assertEquals(authorization, billing.authorization(user));
        assertEquals(settledCall, calls.find(settled.id()).orElseThrow());
        assertEquals(unknownCall, calls.find(unknown.id()).orElseThrow());
        assertEquals(amounts, retainedAmounts(user));
        assertTrue(userTasks.findOwned(user, id).isEmpty());
        // 原任务号查询不依赖列表条目；删除不阻断后续结果核实。
        var recoverable = tasks.unknownMediaSteps(now.minus(Duration.ofMinutes(1)), 50).stream()
                .filter(row -> row.id() == step.value()).findFirst().orElseThrow();
        assertEquals("original-provider-task", recoverable.providerTaskId());
        assertEquals(user, tasks.taskAuthorization(id, "VIDEO").orElseThrow());
        assertEquals("UNKNOWN", recoverable.status());
        // 后续核实写回原任务状态时，不重新登记用户已移除的条目。
        tasks.updateStep(step.value(), "SUCCEEDED", null, null, null, now.plusSeconds(1));
        status(id, "SUCCEEDED");
        assertTrue(userTasks.findOwned(user, id).isEmpty());
        assertEquals(0, query().list(user, null, null, 1, 20).total());
        assertEquals(amounts, retainedAmounts(user));
    }

    @Test
    void centralizedCreationCommitsTaskAndEntryTogetherAndRollsBackOnEntryFailure() {
        var owner = unit(500_000); var now = Instant.now(); var key = new GeneratedId();
        // 本用例真正使用自增主键；与共享夹具 unit() 的低位显式任务 ID 分区。
        sql("ALTER TABLE business_task AUTO_INCREMENT = 1000000000");
        taskCreation().create(key, draft(owner.userId(), "entry-created", now), now);
        assertTrue(tasks.find(key.value()).isPresent());
        assertTrue(userTasks.findOwned(owner.userId(), key.value()).isPresent());
        var failedEntries = mock(UserTaskMapper.class);
        when(failedEntries.insertEntry(eq(owner.userId()), anyLong())).thenThrow(new DataIntegrityViolationException("fixture"));
        var failing = new TaskCreationService(tasks, failedEntries, projects, new TransactionTemplate(manager));
        var failedKey = new GeneratedId();
        assertThrows(DataIntegrityViolationException.class,
                () -> failing.create(failedKey, draft(owner.userId(), "entry-failed", now), now));
        assertTrue(tasks.find(failedKey.value()).isEmpty());
        assertTrue(tasks.findByKey(owner.userId(), "entry-failed").isEmpty());
        var outerKey = new GeneratedId();
        new TransactionTemplate(manager).executeWithoutResult(transaction -> {
            taskCreation().create(outerKey, draft(owner.userId(), "outer-rollback", now), now);
            transaction.setRollbackOnly();
        });
        assertTrue(tasks.find(outerKey.value()).isEmpty());
        assertTrue(userTasks.findOwned(owner.userId(), outerKey.value()).isEmpty());
    }

    @Test
    void repeatedGenerationConfirmationReusesRemovedUnknownTaskWithoutRecreatingEntry() {
        var owner = unit(500_000); var now = Instant.now(); var key = new GeneratedId();
        var task = new TaskRow(0, owner.userId(), null, null, "GENERATE", "UNKNOWN",
                "generate:42:videos:unknown-repeat", 42L, null, null, null, null,
                null, null, null, null, null, null, true, now, now);
        taskCreation().create(key, task, now);
        query().delete(owner.userId(), key.value());
        var before = tasks.find(key.value()).orElseThrow();
        var amounts = retainedAmounts(owner.userId());
        long taskCount = scalar("SELECT COUNT(*) FROM business_task");
        var plans = mock(PlanService.class); var planner = mock(GenerationPlanner.class);
        var runner = mock(GenerationRunner.class); var creation = mock(TaskCreationService.class);
        var review = mock(GenerationReviewService.class); var reviewMapper = mock(GenerationReviewMapper.class);
        var inputMapper = mock(GenerationInputMapper.class); var inputs = mock(GenerationInputService.class);
        var generation = new GenerationService(plans, planner, billing, tasks, projects, runner,
                new TransactionTemplate(manager), json, Clock.systemUTC(), creation, review, reviewMapper, inputMapper, inputs);
        var request = new GenerationService.ConfirmRequest("unknown-repeat", null, null, null, "VIDEOS", List.of());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertEquals(before, generation.confirm(owner.userId(), 42, request));
        }
        assertTrue(userTasks.findOwned(owner.userId(), key.value()).isEmpty());
        assertEquals(taskCount, scalar("SELECT COUNT(*) FROM business_task"));
        assertEquals(amounts, retainedAmounts(owner.userId()));
        verifyNoInteractions(plans, planner, runner, creation, review, reviewMapper, inputMapper, inputs);
    }

    @Test
    void unknownMediaActivityExplainsMissingProviderTaskWithoutLeakingUpstreamDetails() throws Exception {
        var owner = unit(500_000); var other = unit(500_000); status(owner.taskId(), "UNKNOWN");
        String[] providerTasks = {null, "", "   ", "private-provider-id"};
        for (int index = 0; index < providerTasks.length; index++) {
            var step = new GeneratedId();
            tasks.insertStep(step, owner.taskId(), index + 1, index % 2 == 0 ? "IMAGE" : "VIDEO", null, "model:99");
            tasks.updateStep(step.value(), "UNKNOWN", providerTasks[index], "RESULT_UNKNOWN",
                    "private-upstream-error", Instant.now());
        }
        var analysis = new GeneratedId();
        tasks.insertStep(analysis, owner.taskId(), 5, "ANALYSIS", null, "model:99");
        tasks.updateStep(analysis.value(), "UNKNOWN", null, "RESULT_UNKNOWN", "private-upstream-error", Instant.now());
        var internal = userTasks.stepsOwned(owner.userId(), owner.taskId());
        assertEquals(List.of(false, false, false, true, false),
                internal.stream().map(row -> row.providerTaskRecorded()).toList());
        try (var http = http(owner.userId(), other.userId())) {
            var response = request(http, "GET", "/api/v1/tasks/" + owner.taskId() + "/activity", "owner");
            var steps = data(response).get("steps");
            for (int index = 0; index < 3; index++) {
                assertEquals("未取得上游任务号，正在核实；超过期限未交付将自动结束并释放积分",
                        steps.get(index).get("errorMessage").asString());
            }
            for (int index : List.of(3, 4)) {
                assertEquals("结果待确认，请勿重复提交", steps.get(index).get("errorMessage").asString());
            }
            assertFalse(response.body().contains("providerTaskRecorded"));
            assertFalse(response.body().contains("private-provider-id"));
            assertFalse(response.body().contains("private-upstream-error"));
        }
    }

    @Test
    void concurrentTransitionToRunningPreventsDeletingTheEntry() throws Exception {
        var owner = unit(500_000); status(owner.taskId(), "UNKNOWN");
        var updated = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var transition = pool.submit(() -> new TransactionTemplate(manager).executeWithoutResult(ignored -> {
                tasks.updateStatus(owner.taskId(), "RUNNING", null, null, Instant.now()); updated.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
            }));
            assertTrue(updated.await(5, TimeUnit.SECONDS));
            var deletion = pool.submit(() -> assertThrows(BusinessException.class,
                    () -> query().delete(owner.userId(), owner.taskId())).code());
            try {
                assertThrows(java.util.concurrent.TimeoutException.class, () -> deletion.get(150, TimeUnit.MILLISECONDS));
            } finally { release.countDown(); }
            transition.get(5, TimeUnit.SECONDS);
            assertEquals(ErrorCode.CONFLICT, deletion.get(5, TimeUnit.SECONDS));
        } finally { release.countDown(); }
        assertTrue(userTasks.findOwned(owner.userId(), owner.taskId()).isPresent());
        assertEquals("RUNNING", tasks.find(owner.taskId()).orElseThrow().status());
    }

    @Test
    void migrationBackfillsExistingTasksWithoutChangingThem() throws Exception {
        var owner = unit(500_000); var before = tasks.find(owner.taskId()).orElseThrow();
        long expected = scalar("SELECT COUNT(*) FROM business_task");
        sql("DROP TABLE user_task_entry");
        script("upgrade/019_user_task_entries.sql");
        assertEquals(expected, scalar("SELECT COUNT(*) FROM user_task_entry"));
        assertEquals(before, tasks.find(owner.taskId()).orElseThrow());
        assertEquals(0, scalar("SELECT COUNT(*) FROM user_task_entry e JOIN business_task t ON t.id=e.task_id WHERE e.user_id<>t.user_id"));
        assertTrue(userTasks.findOwned(owner.userId(), owner.taskId()).isPresent());
    }

    private List<Long> retainedAmounts(long user) {
        return List.of(scalar("SELECT balance_micro FROM credit_account WHERE user_id=" + user),
                scalar("SELECT reserved_micro FROM credit_account WHERE user_id=" + user),
                scalar("SELECT COUNT(*) FROM credit_ledger WHERE user_id=" + user),
                scalar("SELECT COALESCE(SUM(amount_micro),0) FROM credit_ledger WHERE user_id=" + user),
                scalar("SELECT COUNT(*) FROM reservation_allocation WHERE authorization_id=" + user),
                scalar("SELECT max_micro FROM billing_authorization WHERE id=" + user));
    }

    private static TaskRow draft(long user, String key, Instant now) {
        return new TaskRow(0, user, null, null, "CHAT", "QUEUED", key, null, null, null, null, null,
                null, null, null, null, null, null, true, now, now);
    }

    private void status(long id, String state) { tasks.updateStatus(id, state, null, null, Instant.now()); }

    private HttpResponse<String> request(HttpServer http, String method, String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(http.base().resolve(path)).timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body()).get("data");
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration { }

    private HttpServer http(long owner, long other) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("other")).thenReturn(new CurrentUser(other));
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(UserTaskController.class, () -> new UserTaskController(query()));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions,
                mock(AdminAuthService.class), mock(VimixProperties.class)), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); }
        catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new HttpServer(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }

    private record HttpServer(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception {
            try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); }
        }
    }
}
