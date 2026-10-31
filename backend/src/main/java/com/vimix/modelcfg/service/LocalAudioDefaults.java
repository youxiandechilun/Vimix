package com.vimix.modelcfg.service;

import com.vimix.audio.service.LocalSpeechAvailability;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Ready, installed local audio is the default for an unselected route; explicit choices always win. */
@Component
public class LocalAudioDefaults {
    private final ModelMapper models;
    private final VimixProperties properties;
    private final LocalSpeechAvailability speech;
    private final JsonMapper json;
    private final Clock clock;
    public LocalAudioDefaults(ModelMapper models,VimixProperties properties,LocalSpeechAvailability speech,JsonMapper json,Clock clock) {
        this.models=models;this.properties=properties;this.speech=speech;this.json=json;this.clock=clock;
    }
    /** Returns true after a conditional initialization attempt, so the caller re-reads any racing explicit choice. */
    public boolean initialize(long userId,List<PreferenceRow> preferences) {
        boolean attempted=false;
        if(preferences.stream().noneMatch(p->"TRANSCRIPTION".equals(p.kind())) && whisperReady()) {
            models.initializePreference(userId,"TRANSCRIPTION",null,clock.instant());attempted=true;
        }
        if(preferences.stream().noneMatch(p->"SPEECH".equals(p.kind())&&p.modelConfigId()!=null) && speechInstalled()) {
            for(var model:models.list("SPEECH",true)) {
                if(!model.enabled()||model.isDev()||!"openai-speech".equals(model.protocol())||!"qwen3-tts-1.7b-local".equals(model.modelId()))continue;
                var price=models.currentPrice(model.id(),clock.instant()).orElse(null);
                String url=model.connectionId()==null?model.baseUrl():models.connectionBaseUrl(model.connectionId()).orElse(null);
                if(price==null||!price.enabled()||!ModelCatalogService.isFreeLocalSpeech(model,price.unitPriceMicro(),url)||speech.problem(model)!=null)continue;
                models.initializeEmptySpeechPreference(userId,model.id(),clock.instant());
                models.initializePreference(userId,"SPEECH",model.id(),clock.instant());attempted=true;break;
            }
        }
        return attempted;
    }
    boolean whisperReady() {
        Path root=properties.dataPath().toAbsolutePath().normalize().getParent();
        if(root==null||!Files.isRegularFile(root.resolve("integrations/asr/transcribe.py"))
                ||!Files.isRegularFile(root.resolve("integrations/audio_gpu_lock.py")))return false;
        Path venv=root.resolve(".venv");
        boolean runtime=Files.isRegularFile(venv.resolve("Scripts/python.exe"))&&Files.isRegularFile(venv.resolve("Lib/site-packages/faster_whisper/__init__.py"));
        if(!runtime&&Files.isRegularFile(venv.resolve("bin/python"))&&Files.isDirectory(venv.resolve("lib")))try(var paths=Files.walk(venv.resolve("lib"),4)) {
            runtime=paths.anyMatch(path->path.endsWith(Path.of("faster_whisper/__init__.py"))&&Files.isRegularFile(path));
        }catch(java.io.IOException ignored){return false;}
        if(!runtime)return false;
        Path folder=properties.dataPath().resolve("models/whisper/large-v3");
        try {
            var manifest=manifest(folder.resolve("verified-model.json"));
            if(!"Systran/faster-whisper-large-v3".equals(manifest.path("model").asString()))return false;
            for(String file:List.of("model.bin","config.json","tokenizer.json","preprocessor_config.json","vocabulary.json"))
                if(!sizedFile(folder.resolve(file),manifest.path("files").path(file).path("size").asLong(0)))return false;
            return true;
        }catch(Exception unavailable){return false;}
    }
    boolean speechInstalled() {
        Path root=properties.dataPath().toAbsolutePath().normalize().getParent();
        if(root==null||!Files.isRegularFile(root.resolve("integrations/speech/server.py"))
                ||!Files.isRegularFile(root.resolve("data/runtime/speech-venv/Scripts/python.exe")))return false;
        Path folder=properties.dataPath().resolve("models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice");
        try {
            var manifest=manifest(folder.resolve("deployment-manifest.json"));
            if(!"Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice".equals(manifest.path("repository").asString()))return false;
            for(String file:List.of("model.safetensors","config.json","speech_tokenizer/model.safetensors")) {
                long bytes=0;for(var item:manifest.path("files"))if(file.equals(item.path("file").asString()))bytes=item.path("bytes").asLong(0);
                if(!sizedFile(folder.resolve(file),bytes))return false;
            }
            return true;
        }catch(Exception unavailable){return false;}
    }
    private JsonNode manifest(Path file)throws Exception {
        if(!Files.isRegularFile(file)||Files.size(file)>64*1024)throw new IllegalStateException("missing local deployment");
        return json.readTree(Files.readString(file));
    }
    private boolean sizedFile(Path file,long size)throws Exception{return size>0&&Files.isRegularFile(file)&&Files.size(file)==size;}
}
