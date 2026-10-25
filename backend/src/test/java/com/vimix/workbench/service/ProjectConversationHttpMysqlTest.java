package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.workbench.controller.ProjectConversationController;
import com.vimix.workbench.controller.WorkbenchController;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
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

/** 真实本地 Tomcat → 身份拦截器 → 原Controller → 事务服务 → 隔离MySQL。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectConversationHttpMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir Path serverRoot;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @Test void authenticationAndOwnershipAreEnforcedForEveryWriteAndArchivedListing() throws Exception {
        long owner = user(), other = user(); var source = project(owner);
        try (var server = server(owner, other)) {
            assertEquals(401, request(server, "GET", "/archived", null, null).statusCode());
            assertEquals(401, request(server, "PUT", "/" + source.id() + "/archive", "{\"archived\":true}", null).statusCode());
            assertEquals(401, request(server, "POST", "/" + source.id() + "/fork", forkBody(key()), null).statusCode());
            assertEquals(404, request(server, "PUT", "/" + source.id() + "/archive", "{\"archived\":true}", "other").statusCode());
            assertEquals(404, request(server, "POST", "/" + source.id() + "/fork", forkBody(key()), "other").statusCode());
            service.archive(owner, source.id(), true);
            var otherList = data(request(server, "GET", "/archived", null, "other"));
            assertEquals(0, otherList.path("total").asLong()); assertEquals(0, otherList.path("list").size());
            assertEquals(1, projectService.get(owner, source.id()).userId() == owner ? 1 : 0);
        }
    }

    @Test void archiveAndRestoreResponsesAreIdempotentAndArchivedDetailStaysAccessible() throws Exception {
        long owner = user(), other = user(); var source = project(owner);
        try (var server = server(owner, other)) {
            var first = data(request(server, "PUT", "/" + source.id() + "/archive", "{\"archived\":true}", "owner"));
            var second = data(request(server, "PUT", "/" + source.id() + "/archive", "{\"archived\":true}", "owner"));
            assertEquals(first, second); assertTrue(first.path("archived").asBoolean()); assertEquals(source.id(), first.path("id").asLong());
            assertTrue(first.path("archivedAt").asString().endsWith("Z"));
            assertEquals(0, data(request(server, "GET", "", null, "owner")).size());
            var list = data(request(server, "GET", "/archived?page=1&pageSize=1", null, "owner"));
            assertEquals(1, list.path("total").asLong()); assertEquals(1, list.path("pageSize").asInt());
            assertEquals(source.id(), list.path("list").get(0).path("id").asLong());
            var detail = data(request(server, "GET", "/" + source.id(), null, "owner"));
            assertEquals(source.id(), detail.path("project").path("id").asLong());
            var restored = data(request(server, "PUT", "/" + source.id() + "/archive", "{\"archived\":false}", "owner"));
            assertFalse(restored.path("archived").asBoolean()); assertTrue(restored.path("archivedAt").isNull());
            assertEquals(restored, data(request(server, "PUT", "/" + source.id() + "/archive", "{\"archived\":false}", "owner")));
            assertEquals(1, data(request(server, "GET", "", null, "owner")).size());
        }
    }

    @Test void forkReturnsProjectRowAndNewPlanCardsContinueToResolveAfterSourceDeletion() throws Exception {
        long owner = user(), other = user(); var source = project(owner); long sourcePlan = plan(source.id(), 1);
        message(source.id(), "PLAN", "方案", json.writeValueAsString(new ChatService.PlanCard(sourcePlan)));
        projects.updateDraft(owner, source.id(), "保留原输入"); service.archive(owner, source.id(), true);
        try (var server = server(owner, other)) {
            String key = key(); var fork = data(request(server, "POST", "/" + source.id() + "/fork", forkBody(key), "owner"));
            long id = fork.path("id").asLong(); assertNotEquals(source.id(), id);
            assertEquals(owner, fork.path("userId").asLong()); assertTrue(fork.path("draftText").isNull());
            assertEquals(id, data(request(server, "POST", "/" + source.id() + "/fork", forkBody(key), "owner")).path("id").asLong());
            projectService.delete(owner, source.id());
            var messages = data(request(server, "GET", "/" + id + "/messages", null, "owner"));
            var plan = messages.get(0).path("plan"); assertNotEquals(sourcePlan, plan.path("id").asLong());
            assertEquals("DRAFT", plan.path("status").asString()); assertEquals(1, plan.path("shotCount").asInt());
            assertEquals(0, count("business_task", id));
        }
    }

    @Test void invalidBodiesAndUnfinishedRepliesReturnBusinessErrorsWithoutCreatingCopies() throws Exception {
        long owner = user(), other = user(); var source = project(owner); task(owner, source.id(), "CHAT", "RUNNING");
        try (var server = server(owner, other)) {
            assertEquals(400, request(server, "PUT", "/" + source.id() + "/archive", "{}", "owner").statusCode());
            assertEquals(400, request(server, "POST", "/" + source.id() + "/fork", forkBody("bad-key"), "owner").statusCode());
            assertEquals(400, request(server, "GET", "/archived?page=2147483647&pageSize=100", null, "owner").statusCode());
            var active = request(server, "POST", "/" + source.id() + "/fork", forkBody(key()), "owner");
            assertEquals(409, active.statusCode()); assertEquals("CONFLICT", json.readTree(active.body()).path("code").asString());
            assertEquals(1, projectService.list(owner).size());
        }
    }

    private static String forkBody(String key) { return "{\"idempotencyKey\":\"" + key + "\"}"; }
    private JsonNode data(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body()); return json.readTree(response.body()).path("data");
    }
    private HttpResponse<String> request(Server server, String method, String suffix, String body, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.base().resolve("/api/v1/projects" + suffix)).timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @EnableWebMvc @org.springframework.context.annotation.Configuration static class HttpConfiguration { }
    private Server server(long owner, long other) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("other")).thenReturn(new CurrentUser(other));
        var properties = mock(VimixProperties.class); when(properties.internalToken()).thenReturn("chat-test-internal");
        var views = new WorkbenchViewService(projects, tasks, planService, mock(CandidateMediaAccess.class), json, clock,
                mock(GenerationReviewMapper.class));
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString()); servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext(); new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(ProjectConversationController.class, () -> new ProjectConversationController(service));
        context.registerBean(WorkbenchController.class, () -> new WorkbenchController(projectService, mock(ChatService.class), views,
                mock(CandidateService.class), mock(ComposeService.class), planService, mock(ContextEstimateService.class),
                mock(RepeatConfigService.class), mock(AgentUnitService.class)));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions, mock(AdminAuthService.class), properties),
                new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); } catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new Server(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }
    private record Server(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception { try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); } }
    }
}
