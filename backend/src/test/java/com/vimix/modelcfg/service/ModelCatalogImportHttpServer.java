package com.vimix.modelcfg.service;

import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.controller.ModelCatalogImportController;
import com.vimix.admin.controller.AdminController;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.service.AdminModelService;
import com.vimix.modelcfg.controller.AdminModelConnectionController;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.GlobalExceptionHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import org.apache.catalina.startup.Tomcat;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** 真实 HTTP 与服务事务；只替换身份凭据解析，不替换 Controller、导入服务或 MySQL。 */
final class ModelCatalogImportHttpServer implements AutoCloseable {
    private final Tomcat tomcat;
    private final GenericWebApplicationContext context;
    private final URI endpoint;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private ModelCatalogImportHttpServer(Tomcat tomcat, GenericWebApplicationContext context) {
        this.tomcat = tomcat; this.context = context;
        endpoint = URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/api/admin/models/import");
    }

    static ModelCatalogImportHttpServer start(Path root, ModelCatalogImportService service,
            TransactionTemplate transactions) throws Exception {
        return start(root, service, null, null, transactions);
    }

    static ModelCatalogImportHttpServer start(Path root, ModelCatalogImportService service,
            ModelConnectionService connections, AdminModelService models, TransactionTemplate transactions) throws Exception {
        Files.createDirectories(root);
        var authentication = mock(AdminAuthService.class);
        when(authentication.authenticate("models-admin")).thenReturn(new AdminPrincipal(1, "测试管理员", Set.of("models")));
        when(authentication.authenticate("read-only-admin")).thenReturn(new AdminPrincipal(2, "只读管理员", Set.of()));
        var proxy = new ProxyFactory(service);
        proxy.addAdvice(new TransactionInterceptor(transactions.getTransactionManager(), new AnnotationTransactionAttributeSource()));
        var transactional = (ModelCatalogImportService) proxy.getProxy();
        var tomcat = new Tomcat(); tomcat.setBaseDir(root.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", root.toString());
        servletContext.setParentClassLoader(ModelCatalogImportHttpServer.class.getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(ModelCatalogImportController.class,
                () -> new ModelCatalogImportController(mock(ModelCatalogDiscoveryService.class), transactional));
        if (connections != null) context.registerBean(AdminModelConnectionController.class,
                () -> new AdminModelConnectionController(transactional(connections, transactions)));
        if (models != null) context.registerBean(AdminController.class,
                () -> new AdminController(authentication, null, null, transactional(models, transactions), null, null));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(mock(SessionService.class),
                authentication, mock(VimixProperties.class)), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); }
        catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new ModelCatalogImportHttpServer(tomcat, context);
    }

    HttpResponse<String> post(String json, String token) throws Exception {
        return send("POST", "/api/admin/models/import", json, token);
    }

    HttpResponse<String> send(String method, String path, String json, String token) throws Exception {
        var request = HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private static <T> T transactional(T service, TransactionTemplate transactions) {
        var proxy = new ProxyFactory(service);
        proxy.addAdvice(new TransactionInterceptor(transactions.getTransactionManager(), new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration { }

    @Override public void close() throws Exception {
        try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); client.close(); }
    }
}
