package com.vimix.audio.model;

import java.nio.file.Path;
import java.util.List;

public final class AudioModels {
    private AudioModels() { }
    public record Source(Long assetId, Long candidateId, String kind) { }
    public record TrackInput(String id, String kind, Long assetId, Long candidateId, String label,
            long sourceStartMs, long sourceEndMs, long projectStartMs, long projectEndMs,
            double volume, boolean loop, long fadeInMs, long fadeOutMs, boolean muted, boolean subtitles) { }
    public record Track(String id, String kind, Long assetId, Long candidateId, String label,
            long sourceStartMs, long sourceEndMs, long projectStartMs, long projectEndMs,
            double volume, boolean loop, long fadeInMs, long fadeOutMs, boolean muted, boolean subtitles,
            String url, long durationMs, boolean unavailable) { }
    public record SaveTimeline(long revision, double originalVolume, List<TrackInput> tracks) { }
    public record Timeline(long revision, double originalVolume, List<Track> tracks) { }
    public record SettingsRow(long projectId, long revision, double originalVolume) { }
    public record TrackRow(long projectId, String trackId, String kind, Long assetId, Long candidateId,
            long objectId, String label, long sourceStartMs, long sourceEndMs, long projectStartMs, long projectEndMs,
            double volume, boolean loopAudio, long fadeInMs, long fadeOutMs, boolean muted, boolean subtitles, int sortNo) { }
    public record Cue(long startMs, long endMs, String text) { }
    public record Energy(long atMs, double rms) { }
    public record Analysis(long durationMs, Double bpm, List<Long> beatsMs, List<Energy> energy,
            TrackInput suggestedTrack, List<Cue> transcriptSegments, String note) { }
    /** 已校验的、执行期间固定的本机输入，不暴露给HTTP。 */
    public record MixTrack(Path file, String kind, long sourceStartMs, long sourceEndMs,
            long projectStartMs, long projectEndMs, double volume, boolean loop, long fadeInMs, long fadeOutMs) { }
    public record Mix(double originalVolume, List<MixTrack> tracks, List<Cue> subtitles, boolean replacePlanSubtitles) {
        public Mix(double originalVolume, List<MixTrack> tracks, List<Cue> subtitles) {
            this(originalVolume, tracks, subtitles, false);
        }
    }
}
