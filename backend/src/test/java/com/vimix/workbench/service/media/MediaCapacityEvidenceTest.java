package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.service.media.MediaAdapter.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** 实际五种adapter→MediaHttp→本地HTTP；不访问外部生成服务，不把老马自身网关码当供应商合同。 */
class MediaCapacityEvidenceTest {
    @TempDir Path dir;
    private HttpServer server;private String base;private Path reference;
    private final AtomicInteger posts=new AtomicInteger(),gets=new AtomicInteger();
    private volatile String reply="{\"code\":\"concurrency_limit\"}",retryAfter="17";
    private volatile boolean disconnect;
    private volatile byte[] submittedBody;private volatile String submittedType,idempotency,authorization;
    @BeforeEach void start() throws Exception {
        Files.createDirectories(dir.resolve("secrets"));Files.writeString(dir.resolve("secrets/backend.env"),"CAPACITY_FIXTURE_KEY=fixture-key\n");
        reference=dir.resolve("reference.png");ImageIO.write(new BufferedImage(4,4,BufferedImage.TYPE_INT_RGB),"png",reference.toFile());
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",this::serve);server.start();
        base="http://127.0.0.1:"+server.getAddress().getPort();
    }
    @AfterEach void stop(){server.stop(0);}

    @ParameterizedTest @ValueSource(strings={"openai-image","ark-image","openai-video","ark-video","yuanai-video"})
    void undocumentedCapacityCodesPreserveRaw429AndRetryAfterWithoutAnotherPost(String protocol) {
        var adapter=adapter(protocol);var input=input(protocol,false);
        for(String code:List.of("concurrency_limit","video_user_capacity","video_global_capacity","rate_limit_exceeded","slow_down","Throttling","unknown_limit")) {
            reply=" {\"code\":\""+code+"\",\"message\":\"temporary\"} \n";int before=posts.get();
            var unknown=assertThrows(UnknownResultException.class,()->adapter.submit(input));
            assertNull(unknown.providerTaskId());assertNotNull(unknown.submissionEvidence());
            assertEquals(429,unknown.submissionEvidence().statusCode());assertEquals("17",unknown.submissionEvidence().retryAfter());
            assertEquals(reply,unknown.submissionEvidence().rawBody());assertEquals(before+1,posts.get());assertEquals(0,gets.get());
            assertNull(idempotency,"原供应商未声明幂等，不自动发明请求header");assertEquals("Bearer fixture-key",authorization);
        }
    }

    @ParameterizedTest @ValueSource(strings={"openai-image","ark-image","openai-video","ark-video","yuanai-video"})
    void everyKnownTaskShapeOverridesCapacityOrRejectionAndRetainsOriginalId(String protocol) {
        var adapter=adapter(protocol);
        for(String body:List.of("{\"task_id\":\"original_task\",\"code\":\"concurrency_limit\"}",
                "{\"data\":{\"data\":{\"id\":\"original_task\"}},\"code\":\"video_user_capacity\"}",
                "{\"output\":{\"task_id\":\"original_task\"},\"code\":\"video_global_capacity\"}",
                "{\"job_id\":\"original_task\",\"error\":{\"code\":\"insufficient_balance\"}}",
                "{\"error\":{\"taskId\":\"original_task\",\"code\":\"rate_limit_exceeded\"}}",
                "{\"id\":\"original_task\",\"status\":\"failed\"}")) {
            reply=body;int before=posts.get();var unknown=assertThrows(UnknownResultException.class,()->adapter.submit(input(protocol,false)));
            assertEquals("original_task",unknown.providerTaskId());assertEquals(body,unknown.submissionEvidence().rawBody());
            assertEquals(before+1,posts.get());assertEquals(0,gets.get());
        }
    }

    @ParameterizedTest @ValueSource(strings={"openai-image","ark-image","openai-video","ark-video","yuanai-video"})
    void clearlyUnacceptedBusinessRejectionDoesNotRetryAndRetainsItsHttpEvidence(String protocol) {
        reply="{\"error\":{\"code\":\"insufficient_balance\"}}";
        var rejected=assertThrows(RejectedException.class,()->adapter(protocol).submit(input(protocol,false)));
        assertFalse(rejected.retryable());assertEquals("PROVIDER_REJECTED",rejected.errorCode());assertEquals(429,rejected.submissionEvidence().statusCode());
        assertEquals(reply,rejected.submissionEvidence().rawBody());assertEquals("17",rejected.submissionEvidence().retryAfter());assertEquals(1,posts.get());
    }

    @ParameterizedTest @ValueSource(strings={"openai-image","ark-image","openai-video","ark-video","yuanai-video"})
    void lostResponseRemainsUnknownAndNeverStartsAnotherRequest(String protocol) {
        disconnect=true;var unknown=assertThrows(UnknownResultException.class,()->adapter(protocol).submit(input(protocol,false)));
        assertNull(unknown.providerTaskId());assertNull(unknown.submissionEvidence());assertEquals(1,posts.get());assertEquals(0,gets.get());
    }

    @ParameterizedTest @ValueSource(strings={"openai-image","yuanai-video"})
    void multipartEditAndFirstFrameUploadAreSentOnlyOnceWhen429HasNoAdmissionContract(String protocol) {
        var unknown=assertThrows(UnknownResultException.class,()->adapter(protocol).submit(input(protocol,true)));
        assertEquals(429,unknown.submissionEvidence().statusCode());assertEquals(1,posts.get());
        assertTrue(submittedType.startsWith("multipart/form-data; boundary="));assertTrue(submittedBody.length>0);assertNull(idempotency);
    }

    private void serve(HttpExchange exchange) throws IOException {
        if("POST".equals(exchange.getRequestMethod())) {
            posts.incrementAndGet();submittedBody=exchange.getRequestBody().readAllBytes();submittedType=exchange.getRequestHeaders().getFirst("Content-Type");
            idempotency=exchange.getRequestHeaders().getFirst("Idempotency-Key");authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(disconnect){exchange.close();return;}
        } else gets.incrementAndGet();
        byte[] body=reply.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Retry-After",retryAfter);
        exchange.sendResponseHeaders(429,body.length);exchange.getResponseBody().write(body);exchange.close();
    }
    private MediaAdapter adapter(String protocol) {
        var properties=new VimixProperties("local",dir.toString(),24,24,"t","k","p","http://h","http://s","http://b",null,0);
        var secrets=new SecretResolver(properties);var json=JsonMapper.builder().build();
        return protocol.startsWith("ark-")?new ArkMediaAdapter(json,secrets,properties):protocol.equals("yuanai-video")?new YuanAiVideoAdapter(json,secrets,properties):new OpenAiMediaAdapter(json,secrets,properties);
    }
    private Input input(String protocol,boolean withReference) {
        boolean image=protocol.endsWith("image");
        var model=new ModelRow(1,"capacity-fixture","测试模型",image?"IMAGE":"VIDEO",protocol,"fixture",base+"/v1","CAPACITY_FIXTURE_KEY","fixture-model",false,
                null,null,null,"text,image",6,false,null,true,false,false,null,null);
        return new Input(model,image?Kind.IMAGE:Kind.VIDEO,"frozen prompt",1000,withReference?reference:null,null,"16:9",dir);
    }
}
