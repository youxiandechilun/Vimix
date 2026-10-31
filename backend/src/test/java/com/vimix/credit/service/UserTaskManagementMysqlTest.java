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
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.workbench.controller.UserTaskController;
import com.vimix.workbench.model.UserTaskModels.TaskListQuery;
import com.vimix.workbench.model.UserTaskModels.UserTaskView;
import com.vimix.workbench.service.UserTaskService;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真正的 MyBatis/MySQL/HTTP 验证；继承随机私有库夹具，不接触日常数据或真实供应商。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UserTaskManagementMysqlTest extends SdkBillingMysqlFixture {
    @TempDir Path serverRoot;
    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    private UserTaskService query() { return new UserTaskService(userTasks); }
    private UserTaskView view(long user, long task) { return query().activity(user, task).task(); }

    @Test
    void filtersCountAndPagesShareLiteralKeywordCreatorAndUtcBoundaries() throws Exception {
        var owner = unit(500_000); var other = unit(500_000);
        long user = owner.userId(), creator = user * 1000;
        creator(user, creator, "筛选博主"); creator(other.userId(), other.userId() * 1000, "其他博主");
        reference(user, creator, creator, "视频 100%_ 命中");
        reference(user, creator + 1, creator, "视频 100AB 命中");
        task(user, creator + 10, creator, "2026-10-23 23:59:59.999");
        task(user, creator + 11, creator, "2026-10-24 00:00:00.000");
        task(user, creator + 12, creator, "2026-10-24 23:59:59.999");
        task(user, creator + 13, creator, "2026-10-25 00:00:00.000");
        task(user, creator + 14, creator + 1, "2026-10-24 12:00:00.000");
        String filter = "?type=ANALYSIS&status=FAILED&creatorId=" + creator + "&keyword=" + encode(" 100%_ ")
                + "&createdFrom=2026-10-24T00:00:00Z&createdTo=2026-10-25T00:00:00Z&pageSize=1";
        try (var http = http(user, other.userId())) {
            var first = data(get(http, "/api/v1/tasks" + filter + "&page=1", "owner"));
            var second = data(get(http, "/api/v1/tasks" + filter + "&page=2", "owner"));
            assertEquals(2, first.get("total").asInt());
            assertEquals(2, second.get("total").asInt());
            assertEquals(creator + 12, first.get("list").get(0).get("id").asLong());
            assertEquals(creator + 11, second.get("list").get(0).get("id").asLong());
            assertEquals("筛选博主", first.get("list").get(0).get("creatorName").asString());
            assertEquals("2026-10-24T23:59:59.999Z", first.get("list").get(0).get("createdAt").asString());
            assertEquals(0, data(get(http, "/api/v1/tasks" + filter, "other")).get("total").asInt());
            assertEquals(0, data(get(http, "/api/v1/tasks?keyword=" + encode("' OR 1=1 --"), "owner"))
                    .get("total").asInt());
        }
    }

    @Test
    void creatorNamesRespectProjectReferenceUnitPrecedenceAndTenantOwnership() {
        var owner = unit(500_000); var other = unit(500_000);
        long user = owner.userId(), base = user * 1000;
        creator(user, base, "项目博主"); creator(user, base + 1, "视频博主"); creator(user, base + 2, "单元博主");
        creator(other.userId(), base + 3, "不得泄露的博主");
        reference(user, base, base + 1, "来源视频");
        sql("INSERT INTO project(id,user_id,creator_id,mode,title,status,created_at,updated_at) VALUES ("
                + base + "," + user + "," + base + ",'SAME_STYLE','项目','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("UPDATE business_task SET project_id=" + base + ", reference_video_id=" + base + " WHERE id=" + owner.taskId());
        sql("UPDATE agent_unit SET creator_id=" + (base + 2) + " WHERE task_id=" + owner.taskId());
        assertEquals("项目博主", view(user, owner.taskId()).creatorName());
        sql("UPDATE business_task SET project_id=NULL WHERE id=" + owner.taskId());
        assertEquals("视频博主", view(user, owner.taskId()).creatorName());
        sql("UPDATE business_task SET reference_video_id=NULL WHERE id=" + owner.taskId());
        assertEquals("单元博主", view(user, owner.taskId()).creatorName());
        sql("UPDATE agent_unit SET creator_id=" + (base + 3) + " WHERE task_id=" + owner.taskId());
        assertNull(view(user, owner.taskId()).creatorId());
        assertNull(view(user, owner.taskId()).creatorName());
        assertTrue(userTasks.listFiltered(user, new TaskListQuery(null, null, null, base + 3, null, null), 20, 0).isEmpty());
    }

    @Test
    void tokensSumKnownRequestsOnceIncludingCachesAndNeverExposeAnIncompleteTotal() {
        var owner = unit(500_000);
        var first = charge(owner, "first"); var second = charge(owner, "second");
        assertTrue(service.authorize(owner, first).allowed());
        record(owner, first, "settled", 1, new Tokens(10L, 2L, 3L, 4L));
        assertTrue(service.authorize(owner, second).allowed());
        record(owner, second, "settled", 1, new Tokens(20L, 3L, 5L, 6L));
        for (int step = 1; step <= 3; step++) sql("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES ("
                + owner.taskId() + "," + step + ",'ANALYSIS','SUCCEEDED')");
        assertEquals(48L, view(owner.userId(), owner.taskId()).inputTokens());
        assertEquals(5L, view(owner.userId(), owner.taskId()).outputTokens());
        var pending = charge(owner, "pending");
        assertTrue(service.authorize(owner, pending).allowed());
        assertNull(view(owner.userId(), owner.taskId()).inputTokens());
        record(owner, pending, "unknown", 1, null);
        assertNull(view(owner.userId(), owner.taskId()).outputTokens());
        record(owner, pending, "settled", 2, new Tokens(1L, 1L, 0L, 0L));
        assertEquals(49L, view(owner.userId(), owner.taskId()).inputTokens());
        sql("UPDATE business_task SET status='UNKNOWN' WHERE id=" + owner.taskId());
        assertNull(view(owner.userId(), owner.taskId()).inputTokens());
        sql("UPDATE business_task SET status='FAILED' WHERE id=" + owner.taskId());
        sql("UPDATE usage_call SET integrity='CONFLICT' WHERE business_request_id='" + first.id() + "'");
        assertNull(view(owner.userId(), owner.taskId()).inputTokens());
        assertNull(view(owner.userId(), owner.taskId()).outputTokens());
    }

    @Test
    void missingUsageAndForeignAuthorizationAreNotPresentedAsZeroOrOtherUsersTokens() {
        var owner = unit(500_000); var other = unit(500_000);
        assertNull(view(owner.userId(), owner.taskId()).inputTokens());
        var charge = charge(other, "private");
        assertTrue(service.authorize(other, charge).allowed());
        record(other, charge, "settled", 1, new Tokens(10L, 2L, 3L, 4L));
        sql("UPDATE business_task SET authorization_id=" + other.userId() + " WHERE id=" + owner.taskId());
        assertNull(view(owner.userId(), owner.taskId()).inputTokens());
        assertNull(view(owner.userId(), owner.taskId()).outputTokens());
    }

    @Test
    void eachTaskLinksItsOwnSavedAnalysisAndFallbackSelectsTheOriginalVersion() throws Exception {
        var owner = unit(500_000); var other = unit(500_000);
        long user = owner.userId(), base = user * 1000, firstTask = owner.taskId(), secondTask = base + 10;
        creator(user, base, "报告博主"); reference(user, base, base, "同一视频");
        sql("UPDATE business_task SET task_type='ANALYSIS', status='SUCCEEDED',reference_video_id=" + base + " WHERE id=" + firstTask);
        task(user, secondTask, base, "2026-10-24 00:00:00.000");
        sql("UPDATE business_task SET status='SUCCEEDED' WHERE id=" + secondTask);
        analysis(user, base + 100, base, firstTask, 1, false);
        analysis(user, base + 101, base, secondTask, 2, false);
        analysis(user, base + 102, base, firstTask, 3, true);
        sql("UPDATE agent_unit SET saved_analysis_id=" + (base + 100) + " WHERE task_id=" + firstTask);
        assertEquals(base + 100, view(user, firstTask).analysisId());
        assertEquals(base + 101, view(user, secondTask).analysisId());
        try (var http = http(user, other.userId())) {
            var list = data(get(http, "/api/v1/tasks?type=ANALYSIS", "owner")).get("list");
            for (int i = 0; i < list.size(); i++) {
                var row = list.get(i);
                long expected = row.get("id").asLong() == firstTask ? base + 100 : base + 101;
                assertEquals(expected, row.get("analysisId").asLong());
            }
        }
        sql("UPDATE agent_unit SET saved_analysis_id=" + (base + 101) + " WHERE task_id=" + firstTask);
        assertEquals(base + 100, view(user, firstTask).analysisId());
        analysis(user, base + 103, base, firstTask, 4, false);
        sql("UPDATE agent_unit SET saved_analysis_id=" + (base + 103) + " WHERE task_id=" + firstTask);
        assertEquals(base + 103, view(user, firstTask).analysisId());
        sql("UPDATE agent_unit SET saved_analysis_id=NULL WHERE task_id=" + firstTask);
        sql("UPDATE business_task SET status='FAILED',error_code='UNIT_FAILED' WHERE id=" + firstTask);
        assertEquals(base + 100, view(user, firstTask).analysisId());
    }

    @Test
    void foreignOrInconsistentUnitAnalysisReferencesNeverBecomeResultLinks() {
        var owner = unit(500_000); var other = unit(500_000);
        long user = owner.userId(), base = user * 1000, task = owner.taskId();
        creator(user, base, "归属博主"); reference(user, base, base, "任务视频");
        reference(user, base + 1, base, "其他视频");
        sql("UPDATE business_task SET task_type='ANALYSIS', reference_video_id=" + base + " WHERE id=" + task);
        analysis(other.userId(), base + 100, base, task, 1, false);
        analysis(user, base + 101, base, other.taskId(), 2, false);
        analysis(user, base + 102, base + 1, task, 1, false);
        for (long invalid : List.of(base + 100, base + 101, base + 102)) {
            sql("UPDATE agent_unit SET saved_analysis_id=" + invalid + " WHERE task_id=" + task);
            assertNull(view(user, task).analysisId());
            assertNull(query().list(user, "RUNNING", "ANALYSIS", 1, 20).list().getFirst().analysisId());
        }
    }

    @Test
    void cancellationCapabilityMatchesExistingPreparationAndAgentUnitRules() {
        var owner = unit(500_000); long user = owner.userId(), id = owner.taskId();
        assertTrue(view(user, id).canCancel());
        sql("UPDATE business_task SET task_type='ANALYSIS', status='RUNNING' WHERE id=" + id);
        assertTrue(view(user, id).canCancel());
        sql("UPDATE agent_unit SET status='FAILED' WHERE task_id=" + id);
        assertFalse(view(user, id).canCancel());
        sql("DELETE FROM agent_unit WHERE task_id=" + id);
        for (String type : List.of("ANALYSIS", "DISTILL", "GENERATE", "REDO_SHOT", "COMPOSE")) {
            sql("UPDATE business_task SET task_type='" + type + "', status='RUNNING' WHERE id=" + id);
            assertFalse(view(user, id).canCancel(), type);
        }
        sql("UPDATE business_task SET task_type='CHAT', status='RUNNING' WHERE id=" + id);
        assertTrue(view(user, id).canCancel());
        sql("UPDATE business_task SET sdk_unit_id='missing-unit' WHERE id=" + id);
        assertFalse(view(user, id).canCancel());
        sql("UPDATE business_task SET sdk_unit_id=NULL,status='CANCELLED' WHERE id=" + id);
        assertFalse(view(user, id).canCancel());
    }

    @Test
    void recoveryProgressRemainsControlledAndLateEventsCannotOverwriteFinishedUnits() {
        var owner = unit(500_000); long user = owner.userId(), id = owner.taskId();
        String scheduled = "模型连接暂时中断，正在自动重连（第 2/3 次）";
        assertEquals(1, tasks.unitProgress(owner.unitId(), scheduled));
        assertEquals(scheduled, view(user, id).progressText());
        sql("UPDATE business_task SET status='CANCEL_REQUESTED' WHERE id=" + id);
        assertEquals("正在取消", view(user, id).progressText());
        sql("UPDATE business_task SET status='RUNNING' WHERE id=" + id);
        assertEquals(1, tasks.unitProgress(owner.unitId(), "private model body https://example.invalid/?key=secret"));
        assertEquals("正在准备资料或生成回复", view(user, id).progressText());
        assertEquals(1, tasks.unitProgress(owner.unitId(), scheduled));
        sql("UPDATE agent_unit SET status='COMPLETED' WHERE task_id=" + id);
        sql("UPDATE business_task SET status='SUCCEEDED' WHERE id=" + id);
        assertEquals(0, tasks.unitProgress(owner.unitId(), "模型连接已恢复，继续执行（已自动重连 2 次）"));
        assertEquals(scheduled, tasks.unit(owner.unitId()).orElseThrow().progressText());
        assertEquals("已完成", view(user, id).progressText());
    }

    @Test
    void activityHttpIsTenantProtectedOrderedAndContainsOnlyControlledFailureDescriptions() throws Exception {
        var owner = unit(500_000); var other = unit(500_000); long id = owner.taskId();
        sql("UPDATE business_task SET task_type='ANALYSIS', status='FAILED',error_code='api_key=secret',"
                + "error_message='private https://private.example/video?token=secret' WHERE id=" + id);
        sql("UPDATE agent_unit SET progress_text='private model body and api_key=secret' WHERE task_id=" + id);
        sql("INSERT INTO task_step(task_id,step_no,step_type,status,error_code,error_message,started_at,finished_at) VALUES ("
                + id + ",2,'ANALYSIS','FAILED','NOT_SAVED','Responses terminal text differs from streamed text',"
                + "'2026-10-24 00:00:01.000','2026-10-24 00:00:02.000'),("
                + id + ",1,'MEDIA_FETCH','UNKNOWN','RESULT_UNKNOWN','private https://private.example/?token=secret',"
                + "'2026-10-24 00:00:00.000',NULL)");
        try (var http = http(owner.userId(), other.userId())) {
            var response = get(http, "/api/v1/tasks/" + id + "/activity", "owner");
            var activity = data(response); var steps = activity.get("steps");
            assertEquals(2, steps.size());
            assertEquals("TASK_FAILED", activity.get("errorCode").asString());
            assertEquals(1, steps.get(0).get("stepNo").asInt());
            assertEquals("结果待确认", steps.get(0).get("progressText").asString());
            assertTrue(steps.get(0).get("finishedAt").isNull());
            assertEquals("模型服务返回的流式内容与最终结果不一致，分析未完成", steps.get(1).get("errorMessage").asString());
            for (String secret : List.of("private", "secret", "token=", "api_key", "internalErrorMessage", "providerTaskId", "tokenHash")) {
                assertFalse(response.body().contains(secret), secret);
            }
            assertEquals(404, get(http, "/api/v1/tasks/" + id + "/activity", "other").statusCode());
            assertEquals(404, get(http, "/api/v1/tasks/999999999/activity", "owner").statusCode());
            assertEquals(401, get(http, "/api/v1/tasks/" + id + "/activity", null).statusCode());
            assertEquals(401, get(http, "/api/v1/tasks", null).statusCode());
        }
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> query().activity(other.userId(), id)).code());
    }

    @Test
    void malformedFiltersReturnHttp400AndPageSizeIsClamped() throws Exception {
        var owner = unit(500_000); var other = unit(500_000);
        try (var http = http(owner.userId(), other.userId())) {
            for (String filter : List.of("creatorId=0", "creatorId=-1", "creatorId=invalid", "status=INVALID", "type=INVALID",
                    "keyword=" + "x".repeat(201), "createdFrom=no-date", "createdFrom=0999-01-01T00:00:00Z",
                    "createdFrom=2026-10-25T00:00:00Z&createdTo=2026-10-24T00:00:00Z",
                    "createdFrom=2026-10-24T00:00:00Z&createdTo=2026-10-24T00:00:00Z")) {
                assertEquals(400, get(http, "/api/v1/tasks?" + filter, "owner").statusCode(), filter);
            }
            var page = data(get(http, "/api/v1/tasks?page=-1&pageSize=1000", "owner"));
            assertEquals(1, page.get("page").asInt());
            assertEquals(100, page.get("pageSize").asInt());
        }
    }

    private void creator(long user, long id, String name) {
        sql("INSERT INTO creator(id,user_id,platform,source_uid,nickname,home_url,sync_status,is_dev,created_at) VALUES ("
                + id + "," + user + ",'DOUYIN','creator-" + id + "','" + name + "','https://example.test/','IDLE',1,UTC_TIMESTAMP(3))");
    }

    @Test
    void studioTasksExposeOperationTargetAndFrozenMediaContentToTheirOwner() {
        var owner=unit(500_000); var other=unit(500_000);
        long user=owner.userId(),base=user*1000;
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES ("
                +base+","+user+",'SAME_STYLE','当前创作项目','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("UPDATE business_task SET task_type='STUDIO',project_id="+base+" WHERE id="+owner.taskId());
        sql("INSERT INTO project_studio_ai(task_id,project_id,operation,source_revision,request_hash,source_document,created_at,updated_at)"
                +" VALUES ("+owner.taskId()+","+base+",'ORIGINAL_ASSET_DESCRIPTION',1,REPEAT('a',64),"
                +"JSON_OBJECT('targetAsset',JSON_OBJECT('name','顾川','kind','character')),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES ("+owner.taskId()+",88,'MODEL_START','RUNNING')");
        var text=query().activity(user,owner.taskId());
        assertTrue(text.task().title().contains("优化描述 · 顾川"));
        assertTrue(text.steps().stream().anyMatch(step->step.stepNo()==88&&step.progressText().contains("顾川")));
        assertEquals(1,query().list(user,new TaskListQuery(null,null,"顾川",null,null,null),1,20).total());
        assertThrows(com.vimix.common.web.BusinessException.class,()->query().activity(other.userId(),owner.taskId()));

        long plan=base+1,shot=base+2;
        sql("INSERT INTO plan_version(id,project_id,version_no,status,title,script_text,author,output_kind,created_at)"
                +" VALUES ("+plan+","+base+",1,'CONFIRMED','设定图 · 角色1 / 场景1 · 顾川、实验室','','USER','IMAGE',UTC_TIMESTAMP(3))");
        sql("INSERT INTO project_studio_plan(plan_id) VALUES ("+plan+")");
        sql("INSERT INTO plan_shot(id,plan_version_id,shot_no,duration_ms,visual,subtitle,generation_method,prompt)"
                +" VALUES ("+shot+","+plan+",1,1000,'冷色灯光，实验台与仪器。','场景 · 实验室','TEXT_TO_IMAGE','冻结的实验室提示词')");
        sql("DELETE FROM project_studio_ai WHERE task_id="+owner.taskId());
        sql("UPDATE business_task SET task_type='GENERATE',plan_version_id="+plan+" WHERE id="+owner.taskId());
        sql("UPDATE task_step SET step_type='IMAGE',shot_id="+shot+" WHERE task_id="+owner.taskId()+" AND step_no=88");
        var media=query().activity(user,owner.taskId());
        assertTrue(media.task().title().contains("角色1 / 场景1"));
        assertTrue(media.steps().stream().anyMatch(step->step.stepNo()==88&&step.progressText().contains("场景 · 实验室")
                &&step.progressText().contains("冷色灯光")));
    }

    private void reference(long user, long id, long creator, String title) {
        sql("INSERT INTO reference_video(id,user_id,creator_id,platform,source_video_id,title,share_url,media_status,analysis_status,is_dev,created_at) VALUES ("
                + id + "," + user + "," + creator + ",'DOUYIN','reference-" + id + "','" + title
                + "','https://example.test/','FETCHED','FAILED',1,UTC_TIMESTAMP(3))");
    }

    private void task(long user, long id, long reference, String createdAt) {
        sql("INSERT INTO business_task(id,user_id,reference_video_id,task_type,status,idempotency_key,created_at,updated_at) VALUES ("
                + id + "," + user + "," + reference + ",'ANALYSIS','FAILED','task-" + id + "','" + createdAt + "','" + createdAt + "')");
        userTasks.insertEntry(user, id);
    }

    private void analysis(long user, long id, long reference, long task, int version, boolean edited) {
        sql("INSERT INTO video_analysis(id,user_id,reference_video_id,task_id,version_no,status,edited_by_user,is_dev,created_at) VALUES ("
                + id + "," + user + "," + reference + "," + task + "," + version + ",'DONE'," + (edited ? 1 : 0) + ",1,UTC_TIMESTAMP(3))");
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private HttpResponse<String> get(HttpServer http, String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(http.base().resolve(path)).timeout(Duration.ofSeconds(5));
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
