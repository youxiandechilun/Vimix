package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.VimixProperties;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class SourceClientTest {
    @TempDir Path root;

    @Test void sameVideoBackupUrlsRoundTripThroughRealHttpInSourceOrder() throws Exception {
        var json=JsonMapper.builder().build();
        var urls=List.of("https://v3.douyinvod.com/original", "https://v5.zjcdn.com/original");
        var downloadPath=root.resolve("temporary/source-downloads/video.bin").toAbsolutePath().normalize();
        var payload=new AtomicReference<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/video/detail",exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body=("{\"data\":{\"awemeId\":\"original\",\"playUrl\":\""+urls.getFirst()
                    +"\",\"playUrls\":"+json.writeValueAsString(urls)+"}}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.createContext("/media/download",exchange -> {
            payload.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] body=("{\"data\":{\"path\":"+json.writeValueAsString(downloadPath.toString())
                    +",\"sizeBytes\":100}}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var props=mock(VimixProperties.class);
            when(props.sourceServiceUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
            when(props.internalToken()).thenReturn("test-only-token"); when(props.dataPath()).thenReturn(root.toAbsolutePath());
            var client=new SourceClient(json,props,mock(SourceConnectionService.class));
            var detail=client.video("original",null);
            assertEquals(urls,detail.playUrls());
            assertEquals(downloadPath,client.downloadUrls(detail.playUrls(),null));
            assertEquals(json.readTree(json.writeValueAsString(urls)),json.readTree(payload.get()).get("urls"));
            assertNull(json.readTree(payload.get()).get("cookie"));
        } finally { server.stop(0); }
    }

    @Test void challengePausesOnlyTheSelectedAccountAndDoesNotReplayTheRequest() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var calls=new AtomicInteger();
        String link="https://verify.snssdk.com/captcha/test";
        server.createContext("/video/comments",exchange -> {
            calls.incrementAndGet();
            byte[] body=("{\"error\":{\"code\":\"VERIFICATION_REQUIRED\",\"message\":\"verify\",\"retryable\":false,\"verificationUrl\":\""+link+"\"}}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var props=mock(VimixProperties.class);
            when(props.sourceServiceUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
            when(props.internalToken()).thenReturn("test-only-token");
            var accounts=mock(SourceConnectionService.class);
            var client=new SourceClient(JsonMapper.builder().build(),props,accounts);
            var session=new SourceSession("sessionid=test","agent",7L,4L);
            var error=assertThrows(SourceClient.SourceFailure.class,() -> client.comments("video",0,20,session));
            assertEquals("VERIFICATION_REQUIRED",error.code());
            verify(accounts).requireUsable(session);
            verify(accounts).recordFailure(session,"VERIFICATION_REQUIRED","verify",link);
            assertEquals(1,calls.get());
        } finally { server.stop(0); }
    }
}
