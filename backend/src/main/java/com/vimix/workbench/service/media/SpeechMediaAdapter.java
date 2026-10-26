package com.vimix.workbench.service.media;

import com.vimix.audio.service.OpenAiSpeechClient;
import com.vimix.common.config.SecretResolver;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.model.VideoExecution.Speech;
import java.io.IOException;
import java.nio.file.Files;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 自动成片的独立配音与图片/视频一样冻结、报价、逐单位交付，不另行重复授权。 */
@Component
public class SpeechMediaAdapter implements MediaAdapter {
    private final OpenAiSpeechClient client;
    private final SecretResolver secrets;
    private final JsonMapper json;
    public SpeechMediaAdapter(OpenAiSpeechClient client,SecretResolver secrets,JsonMapper json) {
        this.client=client; this.secrets=secrets; this.json=json;
    }
    public boolean supports(ModelRow model) { return "SPEECH".equals(model.kind()) && "openai-speech".equals(model.protocol()) && !model.isDev(); }
    public Submission submit(Input input) {
        if (input.kind()!=Kind.SPEECH || input.executionJson()==null) throw new RejectedException("INPUT_INVALID","配音缺少冻结的原文、音色和时间段");
        Speech speech=json.readValue(input.executionJson(),Speech.class);
        if (!input.prompt().equals(speech.text()) || !"SYNTHESIZED".equals(speech.source()))
            throw new RejectedException("INPUT_INVALID","配音输入与已确认原文不一致");
        var result=client.generate(secrets.forModel(input.model()),input.model().modelId(),speech.text(),speech.voice(),speech.speed(),
                "generation-speech-"+java.util.UUID.randomUUID());
        if (result.status()==OpenAiSpeechClient.Status.REJECTED) throw new RejectedException("PROVIDER_REJECTED",result.note());
        if (result.status()!=OpenAiSpeechClient.Status.COMPLETED) throw new UnknownResultException(result.note(),null);
        try {
            var output=Files.createTempFile(input.workDir(),"speech-",".mp3");
            Files.write(output,result.audio()); return new Submission(null,output);
        } catch (IOException failed) { throw new UnknownResultException("配音已返回，文件保存尚未确认",null); }
    }
    public Poll poll(Input input,String providerTaskId) { return new Poll("UNKNOWN",null,"同步配音结果尚未确认，不重复提交"); }
}
