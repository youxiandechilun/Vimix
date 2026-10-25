package com.vimix.audio.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.audio.model.AudioModels.Cue;
import com.vimix.audio.model.AudioModels.TrackRow;
import com.vimix.common.web.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class AudioTimingTest {
    @Test void intactSpeechUsesActualTrackIntervalWithoutInventingSentenceTimes() {
        var track=track(0,2000,3000,5000);
        assertEquals(List.of(new Cue(3000,5000,"确认的口播文案")),AudioTiming.speechCue(track,2000,"确认的口播文案"));
        assertTrue(AudioTiming.speechCue(track,2000,null).isEmpty());
    }
    @Test void trimmedOrShortenedSpeechRequiresRealTranscriptInsteadOfShowingUnspokenText() {
        assertThrows(BusinessException.class,() -> AudioTiming.speechCue(track(1000,2000,0,1000),2000,"完整口播"));
        assertThrows(BusinessException.class,() -> AudioTiming.speechCue(track(0,1000,0,1000),2000,"完整口播"));
        assertThrows(BusinessException.class,() -> AudioTiming.speechCue(track(0,2000,0,1000),2000,"完整口播"));
    }
    private TrackRow track(long from,long to,long start,long end) {
        return new TrackRow(1,"voice","VOICE",null,2L,3,"配音",from,to,start,end,1,false,0,0,false,true,0);
    }
}
