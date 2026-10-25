package com.vimix.audio.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.service.TranscriptService.Transcript;
import com.vimix.audio.model.AudioModels.*;
import com.vimix.common.web.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class AudioSignalAnalyzerTest {
    @Test void estimatesRealPcmBeatAndChoosesStrongEnergyWindow() {
        byte[] pcm=new byte[8000*8*2];
        for (int sample=0;sample<8000*8;sample++) {
            double amplitude=(sample%4000)<800 ? .8 : .01;
            short value=(short)(Math.sin(sample*Math.PI*2*440/8000)*amplitude*32767);
            pcm[sample*2]=(byte)value; pcm[sample*2+1]=(byte)(value>>8);
        }
        var signal=AudioSignalAnalyzer.analyze(pcm);
        assertEquals(16,signal.energy().size()); assertTrue(signal.beatsMs().size()>8);
        assertEquals(120,signal.bpm(),2);
        assertEquals(1000,AudioSignalAnalyzer.strongestStart(List.of(new Energy(0,.1),new Energy(500,.1),
                new Energy(1000,.9),new Energy(1500,.8),new Energy(2000,.1)),2500,1000));
    }
    @Test void silenceDoesNotInventBeatsOrBpm() {
        var result=AudioSignalAnalyzer.analyze(new byte[32000]);
        assertTrue(result.beatsMs().isEmpty()); assertNull(result.bpm());
    }
    @Test void uploadedSpeechSubtitlesUseActualAsrTimesAfterSourceTrim() {
        var row=new TrackRow(1,"voice","VOICE",10L,null,11,"口播",1000,4000,5000,8000,1,false,0,0,false,true,0);
        var transcript=new Transcript(true,"zh",List.of(new TranscriptSegment(.2,.8,"应裁掉","ASR"),
                new TranscriptSegment(1.2,2.5,"保留这句话","ASR"),new TranscriptSegment(null,null,"无时间不能猜","ASR")),null);
        assertEquals(List.of(new Cue(5200,6500,"保留这句话")),AudioTiming.cues(row,transcript));
    }
    @Test void validatesFiniteVolumesFadesAndSpeechLoops() {
        AudioTimelineService.validate(track(1,false,false,0,0));
        assertThrows(BusinessException.class,() -> AudioTimelineService.validate(track(Double.NaN,false,false,0,0)));
        assertThrows(BusinessException.class,() -> AudioTimelineService.validate(track(1,true,true,0,0)));
        assertThrows(BusinessException.class,() -> AudioTimelineService.validate(track(1,false,false,900,900)));
        assertThrows(BusinessException.class,() -> SpeechService.validate(new SpeechService.Request(1L,"文案","alloy",.1)));
        assertThrows(BusinessException.class,() -> SpeechService.validate(new SpeechService.Request(1L,"文".repeat(4097),"alloy",1)));
    }
    private TrackInput track(double volume,boolean loop,boolean subtitles,long fadeIn,long fadeOut) {
        return new TrackInput("voice","VOICE",1L,null,"录音",0,1000,0,1000,volume,loop,fadeIn,fadeOut,false,subtitles);
    }
}
