package com.vimix.audio.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.SecretResolver.ModelCredentials;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class LocalSpeechAvailabilityTest {
    final SecretResolver secrets=mock(SecretResolver.class);
    final ModelRow model=mock(ModelRow.class);
    final JsonMapper json=JsonMapper.builder().build();
    LocalSpeechAvailability service() {
        when(model.kind()).thenReturn("SPEECH"); when(model.protocol()).thenReturn("openai-speech");
        when(model.modelId()).thenReturn("local-fixture");
        return new LocalSpeechAvailability(secrets,json,HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),Duration.ofSeconds(1));
    }
    @Test void onlyReadsModelListAndRequiresTheSelectedModel() throws Exception {
        var body=new AtomicReference<>("{\"data\":[{\"id\":\"local-fixture\"}]}");
        var calls=new AtomicInteger(); var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/models",request->{
            calls.incrementAndGet(); assertEquals("GET",request.getRequestMethod());
            assertEquals("Bearer fixture",request.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes=body.get().getBytes(StandardCharsets.UTF_8);
            request.sendResponseHeaders(200,bytes.length); request.getResponseBody().write(bytes); request.close();
        }); server.start();
        try {
            when(secrets.forModel(model)).thenReturn(new ModelCredentials("http://127.0.0.1:"+server.getAddress().getPort()+"/v1","fixture"));
            var service=service(); assertNull(service.problem(model));
            body.set("{\"data\":[{\"id\":\"different-model\"}]}"); assertTrue(service.problem(model).contains("未提供所选模型"));
            body.set("{\"data\":\""+"x".repeat(70_000)+"\"}"); assertNotNull(service.problem(model));
            assertEquals(3,calls.get(),"每次检查只读一次，不重试或合成音频");
        } finally { server.stop(0); }
    }
    @Test void stoppedLocalServiceIsReportedBeforeGeneration() throws Exception {
        int port; try (var socket=new ServerSocket(0)) { port=socket.getLocalPort(); }
        when(secrets.forModel(model)).thenReturn(new ModelCredentials("http://127.0.0.1:"+port+"/v1","fixture"));
        assertTrue(service().problem(model).contains("未运行或不可访问"));
    }
    @Test void cloudModelsAreNotProbedAndLocalRedirectsAreNotFollowed() throws Exception {
        var service=service();
        when(secrets.forModel(model)).thenReturn(new ModelCredentials("https://cloud.invalid/v1","fixture"));
        assertNull(service.problem(model));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); var followed=new AtomicInteger();
        server.createContext("/v1/models",request->{request.getResponseHeaders().set("Location","/synthesis"); request.sendResponseHeaders(302,-1); request.close();});
        server.createContext("/synthesis",request->{followed.incrementAndGet(); request.sendResponseHeaders(500,-1); request.close();}); server.start();
        try {
            when(secrets.forModel(model)).thenReturn(new ModelCredentials("http://127.0.0.1:"+server.getAddress().getPort(),"fixture"));
            assertTrue(service.problem(model).contains("HTTP 302")); assertEquals(0,followed.get());
        } finally { server.stop(0); }
    }
}
