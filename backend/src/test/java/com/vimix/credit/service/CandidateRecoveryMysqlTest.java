package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.controller.WorkbenchController;
import com.vimix.workbench.service.CandidateMediaAccess;
import com.vimix.workbench.service.CandidateService;
import com.vimix.workbench.service.WorkbenchViewService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真实 MySQL、文件和 HTTP：只操作夹具创建的随机私有库，不发送模型请求。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CandidateRecoveryMysqlTest extends SdkBillingMysqlFixture {
    private static final Instant NOW = Instant.parse("2026-10-25T12:00:00Z");
    @TempDir static Path dataRoot;
    @TempDir static Path serverRoot;
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newHttpClient();
    private StorageService storage;
    private CandidateMediaAccess media;
    private CandidateService candidates;
    private WorkbenchViewService views;

    @BeforeAll
    void services() {
        var properties = mock(VimixProperties.class);
        when(properties.dataPath()).thenReturn(dataRoot);
        when(properties.publicBaseUrl()).thenReturn("http://127.0.0.1:18080");
        when(properties.credentialKey()).thenReturn("candidate-private-fixture-key");
        storage = new StorageService(storageObjects, mock(MediaProbe.class), properties, clock);
        var works = new WorkService(workRows, null, null, storage, new TransactionTemplate(manager), clock);
        media = new CandidateMediaAccess(tasks, storage, works, clock);
        var target = new CandidateService(tasks, projects, null, null, null, null, works, storage,
                properties, clock, media, generationReviews, mock(com.vimix.workbench.mapper.CandidateUsageMapper.class));
        var proxy = new ProxyFactory(target); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        candidates = (CandidateService) proxy.getProxy();
        views = new WorkbenchViewService(projects, tasks, null, media, json, clock, generationReviews);
    }

    @Test
    void discardAndRestoreThroughHttpKeepOriginalExpiryFileAndBilling() throws Exception {
        var c = candidate(); var other = unit(500_000);
        generationReviews.select(c.shot(), c.id(), NOW);
        sql("UPDATE candidate SET selected_for_compose=1 WHERE id=" + c.id());
        long billed = scalar("SELECT COUNT(*) FROM billing_authorization WHERE user_id=" + c.user());
        long balance = scalar("SELECT balance_micro FROM credit_account WHERE user_id=" + c.user());
        try (var http = http(c.user(), other.userId())) {
            var discarded = data(post(http, c.id(), "discard", "owner"));
            assertEquals("DISCARDED", discarded.get("status").asString());
            assertTrue(discarded.get("canRestore").asBoolean()); assertTrue(discarded.get("url").isNull());
            assertFalse(discarded.get("selectedForCompose").asBoolean());
            assertTrue(Files.isRegularFile(storage.path(storage.object(c.object()))));
            assertTrue(generationReviews.selectedCandidate(c.shot()).isEmpty());
            var restored = data(post(http, c.id(), "restore", "owner"));
            assertEquals("AVAILABLE", restored.get("status").asString());
            assertEquals("2026-10-26T12:00:00Z", restored.get("expiresAt").asString());
            assertEquals(c.plan(), restored.get("planVersionId").asLong());
            assertEquals(c.shot(), restored.get("shotId").asLong());
            assertTrue(restored.get("url").asString().contains("/public/files/" + c.object()));
            assertEquals(restored.get("expiresAt"), data(post(http, c.id(), "restore", "owner")).get("expiresAt"));
        }
        assertEquals(billed, scalar("SELECT COUNT(*) FROM billing_authorization WHERE user_id=" + c.user()));
        assertEquals(balance, scalar("SELECT balance_micro FROM credit_account WHERE user_id=" + c.user()));
    }

    @Test
    void restoreAndDiscardRequireAuthenticatedOwner() throws Exception {
        var c = candidate(); var other = unit(500_000); candidates.discard(c.user(), c.id());
        try (var http = http(c.user(), other.userId())) {
            assertEquals(404, post(http, c.id(), "restore", "other").statusCode());
            assertEquals(404, post(http, c.id(), "discard", "other").statusCode());
            assertEquals(401, post(http, c.id(), "restore", null).statusCode());
            assertEquals(404, post(http, 999999999, "restore", "owner").statusCode());
        }
        assertEquals("DISCARDED", candidates.get(c.user(), c.id()).status());
    }

    @Test
    void oldDeletedMetadataAndMissingFilesAreExplicitlyNotRecoverable() throws Exception {
        var metadataLost = candidate(); candidates.discard(metadataLost.user(), metadataLost.id());
        sql("DELETE FROM storage_object WHERE id=" + metadataLost.object());
        var fileLost = candidate(); candidates.discard(fileLost.user(), fileLost.id());
        Files.delete(storage.path(storage.object(fileLost.object())));
        for (var c : java.util.List.of(metadataLost, fileLost)) {
            var view = views.candidate(c.user(), c.id());
            assertFalse(view.canRestore()); assertNull(view.url());
            assertEquals("原始文件已清理或缺失，无法找回", view.restoreUnavailableReason());
            assertEquals(ErrorCode.CANDIDATE_EXPIRED,
                    assertThrows(BusinessException.class, () -> candidates.restore(c.user(), c.id())).code());
            assertEquals("DISCARDED", candidates.get(c.user(), c.id()).status());
        }
    }

    @Test
    void discardedExpiryIsNotExtendedAndUnreferencedFilesAreCollected() throws Exception {
        var c = candidate(); candidates.discard(c.user(), c.id());
        Path file = storage.path(storage.object(c.object()));
        sql("UPDATE candidate SET expires_at='2026-10-25 12:00:00.000' WHERE id=" + c.id());
        assertEquals(0, tasks.restoreCandidate(c.user(), c.id(), NOW));
        assertFalse(views.candidate(c.user(), c.id()).canRestore());
        assertThrows(BusinessException.class, () -> candidates.restore(c.user(), c.id()));
        candidates.expireCandidates();
        assertEquals("EXPIRED", candidates.get(c.user(), c.id()).status());
        assertFalse(Files.exists(file)); assertTrue(storageObjects.find(c.object()).isEmpty());
    }

    @Test
    void controlledObjectsRejectForeignOwnerWrongKindAndEscapingKeys() throws Exception {
        var c = candidate(); var other = unit(500_000); candidates.discard(c.user(), c.id());
        sql("UPDATE storage_object SET owner_user_id=" + other.userId() + " WHERE id=" + c.object());
        assertFalse(views.candidate(c.user(), c.id()).canRestore());
        sql("UPDATE storage_object SET owner_user_id=" + c.user() + ",mime_type='video/mp4' WHERE id=" + c.object());
        assertFalse(views.candidate(c.user(), c.id()).canRestore());
        sql("UPDATE storage_object SET mime_type='image/png', storage_key='temporary/" + c.user()
                + "/../outside.png' WHERE id=" + c.object());
        assertFalse(views.candidate(c.user(), c.id()).canRestore());
        assertThrows(BusinessException.class, () -> candidates.restore(c.user(), c.id()));
    }

    @Test
    void savedCandidateUsesValidPermanentStorageAfterTemporaryExpiry() throws Exception {
        var c = candidate(); ObjectRow original = storage.object(c.object());
        String key = "persistent/" + c.user() + "/aa/saved.png";
        sql("INSERT INTO storage_object(id,owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,created_at) VALUES ("
                + (c.object() + 1) + "," + c.user() + ",'PERSISTENT','" + "b".repeat(64) + "',1,'image/png','" + key + "',UTC_TIMESTAMP(3))");
        ObjectRow saved = storage.object(c.object() + 1);
        Files.createDirectories(storage.path(saved).getParent()); Files.write(storage.path(saved), new byte[] { 1 });
        sql("INSERT INTO final_work(id,user_id,work_type,title,object_id,source_group_key,source_group_name,candidate_id,saved_at,"
                + "permanent,grace_days,status) VALUES (" + c.id() + "," + c.user() + ",'IMAGE','已保存'," + saved.id()
                + ",'test','测试'," + c.id() + ",UTC_TIMESTAMP(3),1,0,'PERMANENT')");
        sql("UPDATE candidate SET status='SAVED', expires_at='2026-10-20 00:00:00' WHERE id=" + c.id());
        storage.deleteIfUnreferenced(original.id());
        assertEquals(saved.id(), media.resolve(c.user(), c.id()).id());
        assertNotNull(views.candidate(c.user(), c.id()).url());
        sql("UPDATE final_work SET status='RECOVERABLE' WHERE id=" + c.id());
        assertThrows(BusinessException.class, () -> media.resolve(c.user(), c.id()));
        assertNull(views.candidate(c.user(), c.id()).url());
    }

    @Test
    void concurrentRestoresAndStaleExpiryCannotReviveOrRemoveWrongState() throws Exception {
        var c = candidate(); candidates.discard(c.user(), c.id());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> candidates.restore(c.user(), c.id()));
            var second = executor.submit(() -> candidates.restore(c.user(), c.id()));
            assertEquals("AVAILABLE", first.get(5, TimeUnit.SECONDS).status());
            assertEquals("AVAILABLE", second.get(5, TimeUnit.SECONDS).status());
        }
        assertEquals(0, tasks.transitionCandidate(c.id(), "DISCARDED", "EXPIRED"));
        assertEquals(Instant.parse("2026-10-26T12:00:00Z"), candidates.get(c.user(), c.id()).expiresAt());
        assertEquals(c.object(), media.resolve(c.user(), c.id()).id());
        candidates.discard(c.user(), c.id());
        assertThrows(BusinessException.class, () -> media.resolve(c.user(), c.id()));
        assertNull(views.candidate(c.user(), c.id()).url());
    }

    @Test
    void activeVideoInputRetainsDiscardedAndExpiredFilesUntilTaskFinishes() throws Exception {
        var c = candidate(); Path file = storage.path(storage.object(c.object()));
        sql("INSERT INTO task_media_input(step_id,stage,model_id,prompt,duration_ms,shot_no,input_object_id,"
                + "reference_object_ids,created_at) VALUES (" + c.step() + ",'VIDEOS',99,'测试',1000,1,"
                + c.object() + ",JSON_ARRAY(" + c.object() + "),UTC_TIMESTAMP(3))");
        candidates.discard(c.user(), c.id());
        sql("UPDATE candidate SET expires_at='2026-10-25 11:59:59' WHERE id=" + c.id());
        candidates.expireCandidates();
        assertTrue(Files.exists(file)); assertTrue(storageObjects.referenceCount(c.object()) > 0);
        sql("UPDATE business_task SET status='SUCCEEDED' WHERE id=" + c.task());
        assertTrue(storage.deleteIfUnreferenced(c.object())); assertFalse(Files.exists(file));
    }

    private record Fixture(long user, long id, long object, long task, long step, long plan, long shot) { }

    private Fixture candidate() throws Exception {
        var unit = unit(500_000); long user = unit.userId(), base = user * 1000;
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES (" + base + "," + user
                + ",'SAME_STYLE','候选恢复测试','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO plan_version(id,project_id,version_no,status,title,script_text,author,created_at) VALUES ("
                + base + "," + base + ",1,'CONFIRMED','方案','文案','USER',UTC_TIMESTAMP(3))");
        sql("INSERT INTO plan_shot(id,plan_version_id,shot_no,duration_ms,visual,generation_method,prompt) VALUES ("
                + base + "," + base + ",1,1000,'画面','TEXT_TO_IMAGE','提示词')");
        sql("UPDATE business_task SET project_id=" + base + ",plan_version_id=" + base + " WHERE id=" + unit.taskId());
        sql("INSERT INTO task_step(id,task_id,step_no,step_type,shot_id,status) VALUES (" + base + ","
                + unit.taskId() + ",1,'IMAGE'," + base + ",'SUCCEEDED')");
        String hash = "a".repeat(64), key = "temporary/" + user + "/aa/" + hash + ".png";
        sql("INSERT INTO storage_object(id,owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,created_at) VALUES ("
                + base + "," + user + ",'TEMPORARY','" + hash + "',1,'image/png','" + key + "',UTC_TIMESTAMP(3))");
        Path file = storage.path(storage.object(base)); Files.createDirectories(file.getParent());
        Files.write(file, new byte[] { 1 });
        sql("INSERT INTO candidate(id,user_id,project_id,task_id,step_id,shot_no,kind,title,object_id,status,generated_at,expires_at)"
                + " VALUES (" + base + "," + user + "," + base + "," + unit.taskId() + "," + base
                + ",99,'IMAGE','测试图片'," + base + ",'AVAILABLE','2026-10-25 12:00:00','2026-10-26 12:00:00')");
        return new Fixture(user, base, base, unit.taskId(), base, base, base);
    }

    private HttpResponse<String> post(Server server, long candidate, String action, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.base().resolve("/api/v1/candidates/" + candidate + "/" + action))
                .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody());
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body()); return json.readTree(response.body()).get("data");
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration { }

    private Server http(long owner, long other) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("other")).thenReturn(new CurrentUser(other));
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(WorkbenchController.class,
                () -> new WorkbenchController(null, null, views, candidates, null, null, null, null, null));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions,
                mock(AdminAuthService.class), mock(VimixProperties.class)), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); } catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new Server(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }

    private record Server(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception {
            try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); }
        }
    }
}
