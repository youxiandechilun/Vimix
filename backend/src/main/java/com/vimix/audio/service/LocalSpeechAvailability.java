package com.vimix.audio.service;

import com.vimix.common.config.SecretResolver;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 本机配音仅做有界只读预检；不会合成音频、启动服务或探测云端接口。 */
@Component
public class LocalSpeechAvailability {
    private final SecretResolver secrets;
    private final JsonMapper json;
    private final HttpClient http;
    private final Duration timeout;
    @Autowired public LocalSpeechAvailability(SecretResolver secrets,JsonMapper json) {
        this(secrets,json,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build(),Duration.ofSeconds(2));
    }
    LocalSpeechAvailability(SecretResolver secrets,JsonMapper json,HttpClient http,Duration timeout) {
        this.secrets=secrets; this.json=json; this.http=http; this.timeout=timeout;
    }
    public String problem(ModelRow model) {
        if (model.isDev() || !"SPEECH".equals(model.kind()) || !"openai-speech".equals(model.protocol())) return null;
        java.util.concurrent.CompletableFuture<?> pending=null;
        try {
            var credentials=secrets.forModel(model);
            if (!ModelCatalogService.isLocalSpeechUrl(credentials.baseUrl())) return null;
            String base=credentials.baseUrl().replaceAll("/+$","");
            if (URI.create(base).getPath().isEmpty()) base+="/v1";
            var request=HttpRequest.newBuilder(URI.create(base+"/models")).timeout(timeout)
                    .header("Authorization","Bearer "+credentials.apiKey()).GET().build();
            var responseFuture=http.sendAsync(request,ignored->new OpenAiSpeechClient.LimitedAudioSubscriber(64*1024));
            pending=responseFuture;
            var response=responseFuture.get(timeout.toMillis(),TimeUnit.MILLISECONDS);
            if (response.statusCode()!=200) return "本机口播服务尚未就绪（HTTP "+response.statusCode()+"），请检查本机服务后重新确认";
            var data=json.readTree(response.body()).path("data");
            if (data.isArray()) for (var entry:data) if (model.modelId().equals(entry.path("id").asString())) return null;
            return "本机口播服务未提供所选模型，请检查模型部署后重新确认";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); return "本机口播就绪检查被中断，请重新确认";
        } catch (Exception unavailable) {
            return "本机口播服务未运行或不可访问，请启动本机口播服务后重新确认；尚未发起生成";
        } finally { if (pending!=null && !pending.isDone()) pending.cancel(true); }
    }
}
