package com.vimix.audio.service;

import com.vimix.analysis.service.TranscriptService.Transcript;
import com.vimix.audio.model.AudioModels.Cue;
import com.vimix.audio.model.AudioModels.TrackRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.ArrayList;
import java.util.List;

/** 上传口播已有转写的时间映射，裁切后保持原语速，不用文字长度伪造词级时间戳。 */
final class AudioTiming {
    private AudioTiming() { }
    static List<Cue> cues(TrackRow track,Transcript transcript) {
        List<Cue> result=new ArrayList<>();
        for (var segment:transcript.segments()) {
            if (segment.startSec()==null || segment.endSec()==null || segment.text()==null || segment.text().isBlank()
                    || !Double.isFinite(segment.startSec()) || !Double.isFinite(segment.endSec())) continue;
            long start=Math.max(track.sourceStartMs(),Math.round(segment.startSec()*1000));
            long end=Math.min(track.sourceEndMs(),Math.round(segment.endSec()*1000));
            long targetStart=track.projectStartMs()+start-track.sourceStartMs();
            long targetEnd=Math.min(track.projectEndMs(),track.projectStartMs()+end-track.sourceStartMs());
            if (end>start && targetEnd>targetStart) result.add(new Cue(targetStart,targetEnd,segment.text()));
        }
        return result;
    }
    /** 完整配音没有字级时码时只给整段字幕；裁切后的文字范围不可凭长度猜测。 */
    static List<Cue> speechCue(TrackRow track,long durationMs,String text) {
        if (text==null || text.isBlank()) return List.of();
        if (track.sourceStartMs()!=0 || Math.abs(track.sourceEndMs()-durationMs)>100
                || track.projectEndMs()-track.projectStartMs()+100<durationMs) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,"裁切后的口播没有可用转写时间段，请先转写或关闭该音轨字幕");
        }
        return List.of(new Cue(track.projectStartMs(),Math.min(track.projectEndMs(),track.projectStartMs()+durationMs),text));
    }
}
