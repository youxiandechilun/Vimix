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

    @Test void archivedChatDeletionRequiresOwnershipAndRejectsUnfinishedWorkBeforeRemovingTheChat() throws Exception {
        long owner=user(), other=user(); var project=project(owner);
        long task=task(owner,project.id(),"GENERATE","UNKNOWN"); service.archive(owner,project.id(),true);
        try(var server=server(owner,other)) {
            String path="/"+project.id();
            assertEquals(401,request(server,"DELETE",path,null,null).statusCode());
            assertEquals(404,request(server,"DELETE",path,null,"other").statusCode());
            var conflict=request(server,"DELETE",path,null,"owner");
            assertEquals(409,conflict.statusCode()); assertEquals("CONFLICT",json.readTree(conflict.body()).path("code").asString());
            assertEquals("聊天中仍有进行中或结果待核实的任务，请等待任务结束或完成核实后再删除",
                    json.readTree(conflict.body()).path("message").asString());
            assertEquals(1,data(request(server,"GET","/archived",null,"owner")).path("total").asInt());
            assertEquals(project.id(),data(request(server,"GET",path,null,"owner")).path("project").path("id").asLong());
            tasks.updateStatus(task,"FAILED",null,null,clock.instant());
            assertTrue(data(request(server,"DELETE",path,null,"owner")).isNull());
            assertEquals(0,data(request(server,"GET","/archived",null,"owner")).path("total").asInt());
            assertEquals(404,request(server,"GET",path,null,"owner").statusCode());
            assertEquals(404,request(server,"DELETE",path,null,"owner").statusCode());
            assertEquals("FAILED",tasks.find(task).orElseThrow().status());
        }
    }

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

    @Test void createSetupAndSingleRequestRuleReplacementStayConsistentOverRealHttp() throws Exception {
        long owner = user(), other = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "ADOPTED");
        try (var server = server(owner, other)) {
            String setup = json.writeValueAsString(new ProjectService.Setup(first.creatorId(), ProjectService.Mode.SAME_STYLE,
                    ProjectService.ReplaceMode.NONE, "HTTP规则选用", null, first.versionId()));
            var created = data(request(server, "POST", "", setup, "owner")); long project = created.path("project").path("id").asLong();
            assertEquals(first.versionId(), created.path("project").path("ruleVersionId").asLong());
            assertEquals(first.versionId(), created.path("selections").get(0).path("itemId").asLong());
            var replaced = data(request(server, "POST", "/" + project + "/selections",
                    selectionBody(second.versionId(), true), "owner"));
            assertEquals(1, replaced.size()); assertEquals(second.versionId(), replaced.get(0).path("itemId").asLong());
            var detail = data(request(server, "GET", "/" + project, null, "owner"));
            assertEquals(second.versionId(), detail.path("project").path("ruleVersionId").asLong());
            data(request(server, "POST", "/" + project + "/selections", selectionBody(first.versionId(), false), "owner"));
            assertEquals(second.versionId(), projectService.get(owner, project).ruleVersionId());
            assertEquals(0, data(request(server, "POST", "/" + project + "/selections", selectionBody(second.versionId(), false), "owner")).size());
            assertTrue(data(request(server, "GET", "/" + project, null, "owner")).path("project").path("ruleVersionId").isNull());
            data(request(server, "PUT", "/" + project + "/setup", setup, "owner"));
            assertEquals(first.versionId(), projectService.get(owner, project).ruleVersionId());
        }
    }

    @Test void ruleSelectionHttpRejectsMissingAuthenticationForeignRulesAndDraftsWithoutLosingCurrentChoice() throws Exception {
        long owner = user(), other = user(); var chosen = rule(owner, "ADOPTED"); var foreign = rule(other, "ADOPTED");
        var draft = rule(owner, chosen.creatorId(), "DRAFT");
        var project = projectService.create(owner, new ProjectService.Setup(chosen.creatorId(), ProjectService.Mode.SAME_STYLE,
                ProjectService.ReplaceMode.NONE, "规则权限测试", null, chosen.versionId()));
        try (var server = server(owner, other)) {
            String path = "/" + project.id() + "/selections";
            assertEquals(401, request(server, "POST", path, selectionBody(chosen.versionId(), false), null).statusCode());
            assertEquals(404, request(server, "POST", path, selectionBody(chosen.versionId(), false), "other").statusCode());
            assertEquals(404, request(server, "POST", path, selectionBody(foreign.versionId(), true), "owner").statusCode());
            assertEquals(400, request(server, "POST", path, selectionBody(draft.versionId(), true), "owner").statusCode());
            assertEquals(chosen.versionId(), projectService.get(owner, project.id()).ruleVersionId());
            assertEquals(1, projectService.selections(owner, project.id()).size());
        }
    }

    @Test void analysisSelectionHttpUsesOwnedExactVersionsAndAllowsRemovingDeletedEntries() throws Exception {
        long owner = user(), other = user(); var creator = rule(owner, "ADOPTED"); var foreignCreator = rule(other, "ADOPTED");
        var differentCreator = rule(owner, "ADOPTED"); long valid = analysis(owner, creator.creatorId());
        long foreign = analysis(other, foreignCreator.creatorId()), wrongCreator = analysis(owner, differentCreator.creatorId());
        var project = projectService.create(owner, new ProjectService.Setup(creator.creatorId(), ProjectService.Mode.SAME_STYLE,
                ProjectService.ReplaceMode.NONE, "HTTP文案选择", null, null));
        try (var server = server(owner, other)) {
            String path = "/" + project.id() + "/selections";
            String body = "{\"itemType\":\"ANALYSIS\",\"itemId\":" + valid + ",\"selected\":true}";
            assertEquals(401, request(server, "POST", path, body, null).statusCode());
            assertEquals(404, request(server, "POST", path, body, "other").statusCode());
            assertEquals(404, request(server, "POST", path, body.replace(":" + valid + ",", ":" + foreign + ","), "owner").statusCode());
            assertEquals(400, request(server, "POST", path, body.replace(":" + valid + ",", ":" + wrongCreator + ","), "owner").statusCode());
            var selected = data(request(server, "POST", path, body, "owner"));
            assertEquals(valid, selected.get(0).path("itemId").asLong());
            jdbc.update("DELETE FROM video_analysis WHERE id=?", valid);
            assertEquals(0, data(request(server, "POST", path, body.replace("true", "false"), "owner")).size());
        }
    }

    @Test void removingPrimaryReferenceHttpClearsTheProjectAndSetupReplacementPreservesOtherReferences() throws Exception {
        long owner = user(), other = user(); long first = reference(owner, null), second = reference(owner, null), additional = reference(owner, null);
        try (var server = server(owner, other)) {
            String setup = json.writeValueAsString(new ProjectService.Setup(null, ProjectService.Mode.REFERENCE,
                    ProjectService.ReplaceMode.NONE, "HTTP主参考选择", first, null));
            var created = data(request(server, "POST", "", setup, "owner")); long project = created.path("project").path("id").asLong();
            assertEquals(first, created.path("project").path("referenceVideoId").asLong());
            assertEquals(first, created.path("selections").get(0).path("itemId").asLong());
            String selectPath = "/" + project + "/selections";
            data(request(server, "POST", selectPath, referenceBody(additional, true), "owner"));
            var removed = data(request(server, "POST", selectPath, referenceBody(first, false), "owner"));
            assertEquals(1, removed.size()); assertEquals(additional, removed.get(0).path("itemId").asLong());
            assertTrue(data(request(server, "GET", "/" + project, null, "owner")).path("project").path("referenceVideoId").isNull());
            setup = json.writeValueAsString(new ProjectService.Setup(null, ProjectService.Mode.REFERENCE,
                    ProjectService.ReplaceMode.NONE, "HTTP主参考选择", second, null));
            var replaced = data(request(server, "PUT", "/" + project + "/setup", setup, "owner"));
            assertEquals(second, replaced.path("project").path("referenceVideoId").asLong()); assertEquals(2, replaced.path("selections").size());
            data(request(server, "POST", selectPath, referenceBody(first, false), "owner"));
            assertEquals(second, projectService.get(owner, project).referenceVideoId());
        }
    }

    private static String forkBody(String key) { return "{\"idempotencyKey\":\"" + key + "\"}"; }
    private static String selectionBody(long id, boolean selected) {
        return "{\"itemType\":\"RULE\",\"itemId\":" + id + ",\"selected\":" + selected + "}";
    }
    private static String referenceBody(long id, boolean selected) {
        return "{\"itemType\":\"REFERENCE\",\"itemId\":" + id + ",\"selected\":" + selected + "}";
    }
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
