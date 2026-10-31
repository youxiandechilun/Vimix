package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.audio.service.LocalSpeechAvailability;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class LocalAudioDefaultsTest {
    @TempDir Path root;
    final ModelMapper models=mock(ModelMapper.class);
    final LocalSpeechAvailability speech=mock(LocalSpeechAvailability.class);
    final VimixProperties properties=mock(VimixProperties.class);
    final Clock clock=Clock.fixed(Instant.parse("2026-10-29T00:00:00Z"),ZoneOffset.UTC);
    final JsonMapper json=JsonMapper.builder().build();
    LocalAudioDefaults service(){when(properties.dataPath()).thenReturn(root.resolve("data"));return new LocalAudioDefaults(models,properties,speech,json,clock);}
    LocalAudioDefaults ready(){var s=spy(service());doReturn(true).when(s).whisperReady();doReturn(true).when(s).speechInstalled();return s;}
    ModelRow model(boolean dev,String url){return new ModelRow(12,"local-qwen3-speech","本机配音","SPEECH","openai-speech","local",url,null,"qwen3-tts-1.7b-local",false,null,null,null,"text",null,false,null,true,false,dev,clock.instant(),null);}
    void available(ModelRow model,long price){when(models.list("SPEECH",true)).thenReturn(List.of(model));when(models.currentPrice(12,clock.instant())).thenReturn(Optional.of(new PriceRow(20,12,1,null,null,null,null,price,null,clock.instant(),true,clock.instant())));}
    @Test void readyLocalRoutesInitializeMissingPreferencesWithoutCallingPaidModels(){
        var s=ready();available(model(false,"http://127.0.0.1:18091/v1"),0);
        assertTrue(s.initialize(7,List.of()));verify(models).initializePreference(7,"TRANSCRIPTION",null,clock.instant());
        verify(models).initializeEmptySpeechPreference(7,12,clock.instant());verify(models).initializePreference(7,"SPEECH",12L,clock.instant());verify(speech).problem(any());
    }
    @Test void explicitCloudChoicesIncludingUnavailableSelectionsAreNeverReplaced(){
        var s=ready();assertFalse(s.initialize(7,List.of(new PreferenceRow(7,"TRANSCRIPTION",91L,null),new PreferenceRow(7,"SPEECH",92L,null))));
        verifyNoInteractions(models,speech);
    }
    @Test void explicitLocalTranscriptionAndSelectedSpeechNeedNoInitialization(){
        var s=ready();assertFalse(s.initialize(7,List.of(new PreferenceRow(7,"TRANSCRIPTION",null,null),new PreferenceRow(7,"SPEECH",12L,null))));
        verifyNoInteractions(models,speech);
    }
    @Test void unavailableOrPaidOrRemoteOrDevSpeechIsNeverAutoSelected(){
        var s=ready();doReturn(false).when(s).whisperReady();
        for(var model:List.of(model(true,"http://127.0.0.1:18091/v1"),model(false,"https://cloud.invalid/v1"))) {available(model,0);assertFalse(s.initialize(7,List.of()));}
        available(model(false,"http://127.0.0.1:18091/v1"),10);assertFalse(s.initialize(7,List.of()));
        available(model(false,"http://127.0.0.1:18091/v1"),0);when(speech.problem(any())).thenReturn("service stopped");assertFalse(s.initialize(7,List.of()));
        verify(models,never()).initializePreference(anyLong(),anyString(),any(),any());verify(models,never()).initializeEmptySpeechPreference(anyLong(),anyLong(),any());
    }
    @Test void catalogRereadsAConcurrentExplicitChoiceAfterDefaultInitializationAttempt(){
        var defaults=mock(LocalAudioDefaults.class);when(defaults.initialize(eq(7L),anyList())).thenReturn(true);
        when(models.preferences(7)).thenReturn(List.of(),List.of(new PreferenceRow(7,"SPEECH",99L,null)));
        var catalog=new ModelCatalogService(models,properties,clock);ReflectionTestUtils.setField(catalog,"localAudioDefaults",defaults);
        assertEquals(99L,catalog.preferences(7).get("SPEECH").modelConfigId());
    }
    @Test void absentOrTruncatedWhisperDeploymentDoesNotPretendToBeReady()throws Exception{
        var s=service();assertFalse(s.whisperReady());
        write("integrations/asr/transcribe.py","script");write("integrations/audio_gpu_lock.py","guard");write(".venv/Scripts/python.exe","python");write(".venv/Lib/site-packages/faster_whisper/__init__.py","runtime");
        var files=new LinkedHashMap<String,Object>();for(String file:List.of("model.bin","config.json","tokenizer.json","preprocessor_config.json","vocabulary.json")){write("data/models/whisper/large-v3/"+file,"weight");files.put(file,Map.of("size",6));}
        write("data/models/whisper/large-v3/verified-model.json",json.writeValueAsString(Map.of("model","Systran/faster-whisper-large-v3","files",files)));
        assertTrue(s.whisperReady());write("data/models/whisper/large-v3/model.bin","x");assertFalse(s.whisperReady());
    }
    @Test void speechNeedsTheRuntimeAndCompleteVerifiedDeployment()throws Exception{
        var s=service();assertFalse(s.speechInstalled());write("integrations/speech/server.py","script");write("data/runtime/speech-venv/Scripts/python.exe","python");
        var files=new ArrayList<Object>();for(String file:List.of("model.safetensors","config.json","speech_tokenizer/model.safetensors")){write("data/models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice/"+file,"weight");files.add(Map.of("file",file,"bytes",6));}
        write("data/models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice/deployment-manifest.json",json.writeValueAsString(Map.of("repository","Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice","files",files)));
        assertTrue(s.speechInstalled());Files.delete(root.resolve("data/runtime/speech-venv/Scripts/python.exe"));assertFalse(s.speechInstalled());
    }
    void write(String path,String text)throws Exception{Path file=root.resolve(path);Files.createDirectories(file.getParent());Files.writeString(file,text);}
}
