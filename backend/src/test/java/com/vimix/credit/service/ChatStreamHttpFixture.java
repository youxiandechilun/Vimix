package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.agent.controller.InternalAgentController;
import com.vimix.agent.controller.InternalChatStreamController;
import com.vimix.agent.controller.ChatStreamBodyLimitFilter;
import com.vimix.agent.service.AgentToolService;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.auth.Tokens;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.workbench.controller.ProjectMessageStreamController;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.service.ChatService;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真实 SSE HTTP 夹具；所有业务数据继承随机私有 MySQL，令牌只用于本机隔离测试。 */
abstract class ChatStreamHttpFixture extends SdkBillingMysqlFixture {
    @TempDir Path serverRoot;
    protected final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    protected final JsonMapper json = JsonMapper.builder().build();

    protected AgentUnitRow chatting() {
        var unit = unit(500_000); long id = unit.taskId();
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES (" + id + "," + unit.userId()
                + ",'SAME_STYLE','流式测试','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO project_message(id,project_id,role,kind,content,status,created_at) VALUES (" + id + "," + id
                + ",'AGENT','TEXT','','RUNNING',UTC_TIMESTAMP(3))");
        sql("UPDATE business_task SET project_id=" + id + ",message_id=" + id + ",sdk_unit_id='" + unit.unitId() + "' WHERE id=" + id);
        sql("UPDATE agent_unit SET project_id=" + id + ",agent_message_id=" + id + ",token_hash='"
                + Tokens.sha256(unitToken(unit)) + "' WHERE unit_id='" + unit.unitId() + "'");
        return tasks.unit(unit.unitId()).orElseThrow();
    }

    protected String unitToken(AgentUnitRow unit) { return "test-unit-" + unit.unitId(); }
    protected String streamPath(AgentUnitRow unit) { return "/api/v1/projects/" + unit.projectId() + "/messages/stream"; }

    protected HttpResponse<String> post(Server server, AgentUnitRow unit, String suffix, Object body) throws Exception {
        return post(server, unit, suffix, body, "internal-fixture", unitToken(unit));
    }

    protected HttpResponse<String> post(Server server, AgentUnitRow unit, String suffix, Object body,
            String internalToken, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.base().resolve("/internal/agent/units/" + unit.unitId() + suffix))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .header("X-Internal-Token", internalToken).header("X-Unit-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<InputStream> open(Server server, String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.base().resolve(path)).timeout(Duration.ofSeconds(5));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    protected Connection connect(Server server, AgentUnitRow unit, String token) throws Exception {
        var response = open(server, streamPath(unit), token);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("text/event-stream"));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        return new Connection(response.body());
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration { }

    protected Server http(long owner, long other) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("other")).thenReturn(new CurrentUser(other));
        var properties = mock(VimixProperties.class); when(properties.internalToken()).thenReturn("internal-fixture");
        var chat = new ChatService(null, null, projects, tasks, null, billing, null, null, null,
                new TransactionTemplate(manager), null, json, Clock.systemUTC(), null, Runnable::run, taskCreation(), chatStreams, null, null, null);
        AgentUnitService units = units(chat);
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var filter = new FilterDef(); filter.setFilterName("chat-stream-body-limit");
        filter.setFilter(new ChatStreamBodyLimitFilter(json)); filter.setAsyncSupported("true");
        servletContext.addFilterDef(filter);
        var mapping = new FilterMap(); mapping.setFilterName(filter.getFilterName()); mapping.addURLPattern("/internal/agent/units/*");
        servletContext.addFilterMap(mapping);
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(ProjectMessageStreamController.class, () -> new ProjectMessageStreamController(chatStreams));
        context.registerBean(InternalChatStreamController.class, () -> new InternalChatStreamController(units, chatStreams));
        context.registerBean(InternalAgentController.class,
                () -> new InternalAgentController(units, mock(AgentToolService.class), service));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions,
                mock(AdminAuthService.class), properties), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servlet.setAsyncSupported(true); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); }
        catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new Server(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }

    protected record Server(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception {
            try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); }
        }
    }

    protected final class Connection implements AutoCloseable {
        private final InputStream body;
        private final ArrayBlockingQueue<Frame> frames = new ArrayBlockingQueue<>(64);
        private final Thread reader;

        Connection(InputStream body) {
            this.body = body;
            reader = Thread.ofVirtual().start(() -> {
                try (var input = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                    String name = "", line; var data = new StringBuilder();
                    while ((line = input.readLine()) != null) {
                        if (line.startsWith("event:")) name = line.substring(6).trim();
                        else if (line.startsWith("data:")) data.append(line.substring(5).stripLeading());
                        else if (line.isEmpty() && !data.isEmpty()) {
                            if (!frames.offer(new Frame(name, json.readTree(data.toString())))) return;
                            name = ""; data.setLength(0);
                        }
                    }
                } catch (java.io.IOException ignored) { /* 测试关闭连接。 */ }
            });
        }

        JsonNode next(String event) throws Exception {
            for (int i = 0; i < 64; i++) {
                Frame frame = frames.poll(5, TimeUnit.SECONDS);
                assertNotNull(frame, "未收到 SSE 事件 " + event);
                if (event.equals(frame.name())) return frame.data();
            }
            throw new AssertionError("SSE 事件过多，未收到 " + event);
        }

        void noEvent() throws Exception { assertNull(frames.poll(150, TimeUnit.MILLISECONDS)); }

        @Override public void close() throws Exception { body.close(); reader.interrupt(); }
    }

    private record Frame(String name, JsonNode data) { }
}
