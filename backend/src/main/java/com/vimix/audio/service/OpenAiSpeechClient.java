package com.vimix.audio.service;

import com.vimix.common.config.SecretResolver.ModelCredentials;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 标准audio/speech同步端点，有限响应和整体截止；网络不确定时绝不重新POST。 */
@Component
public class OpenAiSpeechClient {
    public enum Status { COMPLETED, REJECTED, UNKNOWN }
    public record Result(Status status,byte[] audio,String note) { }
    private record Payload(String model,String input,String voice,double speed,String response_format) { }
    private static final Set<Integer> REJECTED=Set.of(400,401,402,403,404,405,413,415,422,429);
    private final HttpClient http;
    private final JsonMapper json;
    private final Duration timeout;
    @Autowired public OpenAiSpeechClient(JsonMapper json) {
        this(json,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build(),Duration.ofSeconds(180));
    }
    OpenAiSpeechClient(JsonMapper json,HttpClient http,Duration timeout) { this.json=json; this.http=http; this.timeout=timeout; }
    public Result generate(ModelCredentials credentials,String model,String text,String voice,double speed,String requestId) {
        CompletableFuture<HttpResponse<byte[]>> pending=null;
        try {
            var request=HttpRequest.newBuilder(endpoint(credentials.baseUrl()))
                    .timeout(timeout).header("Authorization","Bearer "+credentials.apiKey()).header("Content-Type","application/json")
                    .header("Accept","audio/mpeg").header("Idempotency-Key",requestId)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(new Payload(model,text,voice,speed,"mp3")),StandardCharsets.UTF_8)).build();
            pending=http.sendAsync(request,ignored -> new LimitedAudioSubscriber(32*1024*1024));
            var response=pending.get(timeout.toMillis(),TimeUnit.MILLISECONDS);
            if (REJECTED.contains(response.statusCode())) return new Result(Status.REJECTED,null,
                    "语音服务拒绝请求（HTTP "+response.statusCode()+"），未扣积分，请检查模型、音色或额度");
            if (response.statusCode()<200 || response.statusCode()>=300) return unknown();
            String mime=response.headers().firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT);
            if (mime.contains("json") || mime.startsWith("text/") || response.body().length<16) {
                return new Result(Status.REJECTED,null,"语音服务未返回可用音频，未扣积分");
            }
            return new Result(Status.COMPLETED,response.body(),null);
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return unknown(); }
        catch (RuntimeException|ExecutionException|TimeoutException ex) {
            return pending==null ? new Result(Status.REJECTED,null,"语音接口配置无效，未发起生成、未扣积分") : unknown();
        } finally { if (pending!=null && !pending.isDone()) pending.cancel(true); }
    }
    private static Result unknown() { return new Result(Status.UNKNOWN,null,"语音请求结果暂无法确认，超过 5 分钟未交付会自动结束并释放积分；不会重新提交"); }
    static URI endpoint(String baseUrl) {
        String base=baseUrl.replaceAll("/+$","");
        if (URI.create(base).getPath().isEmpty()) base+="/v1";
        return URI.create(base+"/audio/speech");
    }
    private static final class LimitedAudioSubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private final ByteArrayOutputStream output=new ByteArrayOutputStream();
        private final int limit;
        private Flow.Subscription subscription;
        LimitedAudioSubscriber(int limit) { this.limit=limit; }
        public CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(Flow.Subscription value) { subscription=value; subscription.request(1); }
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer:buffers) {
                if (buffer.remaining()>limit-output.size()) {
                    subscription.cancel(); result.completeExceptionally(new IOException("音频超过限制")); return;
                }
                byte[] bytes=new byte[buffer.remaining()]; buffer.get(bytes); output.writeBytes(bytes);
            }
            subscription.request(1);
        }
        public void onError(Throwable error) { result.completeExceptionally(error); }
        public void onComplete() { result.complete(output.toByteArray()); }
    }
}
