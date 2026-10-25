package com.vimix.audio.service;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver.ModelCredentials;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 真实本机HTTP替身核对协议、错误、单次提交；不访问外部付费服务。 */
class OpenAiSpeechClientTest {
    @Test void postsStandardSpeechPayloadAndAcceptsAudio() throws Exception {
        var json=JsonMapper.builder().build(); AtomicInteger calls=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/audio/speech",exchange -> {
            calls.incrementAndGet(); assertEquals("POST",exchange.getRequestMethod());
            assertEquals("Bearer fixture",exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals("one",exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            var payload=json.readTree(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            assertEquals("tts-fixture",payload.path("model").asString()); assertEquals("测试口播",payload.path("input").asString());
            assertEquals("alloy",payload.path("voice").asString()); assertEquals(1.2,payload.path("speed").asDouble());
            assertEquals("mp3",payload.path("response_format").asString());
            byte[] bytes=new byte[100]; bytes[0]='I'; bytes[1]='D'; bytes[2]='3';
            exchange.getResponseHeaders().set("Content-Type","audio/mpeg"); exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        }); server.start();
        try {
            var client=new OpenAiSpeechClient(json,HttpClient.newHttpClient(),Duration.ofSeconds(5));
            var result=client.generate(credentials(server),"tts-fixture","测试口播","alloy",1.2,"one");
            assertEquals(OpenAiSpeechClient.Status.COMPLETED,result.status()); assertEquals(100,result.audio().length);
            assertEquals(1,calls.get());
            var origin=new ModelCredentials("http://127.0.0.1:"+server.getAddress().getPort(),"fixture");
            assertEquals(OpenAiSpeechClient.Status.COMPLETED,client.generate(origin,"tts-fixture","测试口播","alloy",1.2,"one").status());
            assertEquals(2,calls.get());
        } finally { server.stop(0); }
    }
    @Test void rejectsUnsupportedEndpointAndNeverResubmitsUnknownFailure() throws Exception {
        AtomicInteger calls=new AtomicInteger(); var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/audio/speech",exchange -> {
            int call=calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type","application/json");
            byte[] error="{\"error\":\"no endpoint\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(call==1 ? 404 : 503,error.length); exchange.getResponseBody().write(error); exchange.close();
        }); server.start();
        try {
            var client=new OpenAiSpeechClient(JsonMapper.builder().build(),HttpClient.newHttpClient(),Duration.ofSeconds(3));
            assertEquals(OpenAiSpeechClient.Status.REJECTED,client.generate(credentials(server),"m","文案","alloy",1,"a").status());
            assertEquals(OpenAiSpeechClient.Status.UNKNOWN,client.generate(credentials(server),"m","文案","alloy",1,"b").status());
            assertEquals(2,calls.get(),"一次用户提交仅一次POST");
        } finally { server.stop(0); }
    }
    private ModelCredentials credentials(HttpServer server) { return new ModelCredentials("http://127.0.0.1:"+server.getAddress().getPort()+"/v1","fixture"); }
}
