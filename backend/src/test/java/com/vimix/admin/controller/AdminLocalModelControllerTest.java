package com.vimix.admin.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 仅使用模拟身份服务和随机本机端口，不连接数据库或启动转写执行器。 */
class AdminLocalModelControllerTest {
    @TempDir Path serverRoot;
    private final AdminLocalModelController controller = new AdminLocalModelController();
    private final AdminPrincipal modelAdmin = new AdminPrincipal(1, "模型管理员", Set.of("models"));
    private final AdminPrincipal userAdmin = new AdminPrincipal(2, "用户管理员", Set.of("users"));

    @Test
    void requiresModelPermissionAndReturnsOnlyTheKnownExecutorDescription() {
        assertEquals(ErrorCode.FORBIDDEN,
                assertThrows(BusinessException.class, () -> controller.list(userAdmin)).code());
        var models = controller.list(modelAdmin).data();
        assertEquals(1, models.size());
        assertEquals(new AdminLocalModelController.LocalModelView("local-whisper", "本机 Whisper", "TRANSCRIPTION",
                "LOCAL", "faster-whisper", "ON_DEMAND", "NOT_PROBED", "NO_CREDIT",
                "默认 large-v3，GPU CUDA／float16。按需启动，不自动降级；此页仅读取配置，不执行转写检测。"), models.getFirst());
        assertThrows(UnsupportedOperationException.class, models::clear);
    }

    @Test
    void realHttpChecksAuthenticationPermissionAndTheExactReadOnlyJsonContract() throws Exception {
        var authentication = mock(AdminAuthService.class);
        var sessions = mock(SessionService.class);
        when(authentication.authenticate("models-test-token")).thenReturn(modelAdmin);
        when(authentication.authenticate("users-test-token")).thenReturn(userAdmin);
        when(authentication.authenticate("invalid-test-token"))
                .thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        try (var http = startHttp(authentication, sessions); var client = HttpClient.newHttpClient()) {
            assertError(get(client, http.url(), null), 401, "UNAUTHENTICATED");
            assertError(get(client, http.url(), "invalid-test-token"), 401, "UNAUTHENTICATED");
            assertError(get(client, http.url(), "users-test-token"), 403, "FORBIDDEN");
            var response = get(client, http.url(), "models-test-token");
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
            JsonNode body = JsonMapper.builder().build().readTree(response.body());
            assertEquals("OK", body.path("code").asString());
            assertTrue(body.path("data").isArray());
            assertEquals(1, body.path("data").size());
            JsonNode local = body.path("data").get(0);
            assertEquals(9, local.size());
            assertEquals("local-whisper", local.path("id").asString());
            assertEquals("本机 Whisper", local.path("displayName").asString());
            assertEquals("TRANSCRIPTION", local.path("kind").asString());
            assertEquals("LOCAL", local.path("source").asString());
            assertEquals("faster-whisper", local.path("engine").asString());
            assertEquals("ON_DEMAND", local.path("execution").asString());
            assertEquals("NOT_PROBED", local.path("status").asString());
            assertEquals("NO_CREDIT", local.path("billing").asString());
            assertEquals("默认 large-v3，GPU CUDA／float16。按需启动，不自动降级；此页仅读取配置，不执行转写检测。", local.path("note").asString());
        }
        verify(authentication).authenticate("invalid-test-token");
        verify(authentication).authenticate("users-test-token");
        verify(authentication).authenticate("models-test-token");
        verifyNoMoreInteractions(authentication);
        verifyNoInteractions(sessions);
    }

    private static void assertError(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode());
        JsonNode body = JsonMapper.builder().build().readTree(response.body());
        assertEquals(code, body.path("code").asString());
        assertTrue(body.path("data").isNull());
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration {
    }

    private HttpServer startHttp(AdminAuthService authentication, SessionService sessions) throws Exception {
        var tomcat = new Tomcat();
        tomcat.setBaseDir(serverRoot.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(AdminLocalModelController.class, () -> controller);
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(
                sessions, authentication, mock(VimixProperties.class)), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1);
        servletContext.addServletMappingDecoded("/", "dispatcher");
        try {
            tomcat.start();
        } catch (Exception ex) {
            tomcat.destroy();
            context.close();
            throw ex;
        }
        return new HttpServer(tomcat, context,
                URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/api/admin/models/local"));
    }

    private record HttpServer(Tomcat tomcat, GenericWebApplicationContext context, URI url) implements AutoCloseable {
        @Override public void close() throws Exception {
            try {
                tomcat.stop();
            } finally {
                tomcat.destroy();
                context.close();
            }
        }
    }

    private static HttpResponse<String> get(HttpClient client, URI url, String token) throws Exception {
        var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
