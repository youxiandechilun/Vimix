package com.vimix.audio.service;

import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.mapper.AudioMapper;
import com.vimix.audio.model.AudioModels.*;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.service.ProjectService;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 时间线保存不调用模型；合成按已确认的素材区间执行，不推断未标记的音频含义。 */
@Service
public class AudioTimelineService {
    private final AudioMapper mapper;
    private final ProjectService projects;
    private final ProjectMapper projectMapper;
    private final AudioSourceService sources;
    private final StorageService storage;
    private final TranscriptService transcripts;
    private final Clock clock;
    public AudioTimelineService(AudioMapper mapper,ProjectService projects,ProjectMapper projectMapper,
            AudioSourceService sources,StorageService storage,TranscriptService transcripts,Clock clock) {
        this.mapper=mapper; this.projects=projects; this.projectMapper=projectMapper; this.sources=sources;
        this.storage=storage; this.transcripts=transcripts; this.clock=clock;
    }
    @Transactional(readOnly=true)
    public Timeline get(long userId,long projectId) {
        projects.get(userId,projectId);
        var settings=mapper.settings(projectId).orElse(new SettingsRow(projectId,0,1));
        return new Timeline(settings.revision(),settings.originalVolume(),mapper.tracks(projectId).stream().map(t -> view(userId,t)).toList());
    }
    @Transactional
    public Timeline save(long userId,long projectId,SaveTimeline request) {
        projectMapper.lock(projectId).filter(p -> p.userId()==userId).orElseThrow(BusinessException::notFound);
        if (request==null || request.revision()<0 || !finite(request.originalVolume(),0,2)
                || request.tracks()==null || request.tracks().size()>64) throw bad("音轨配置无效，最多支持 64 段音频");
        mapper.ensure(projectId,clock.instant());
        if (mapper.advance(projectId,request.revision(),request.originalVolume(),clock.instant())!=1) {
            throw new BusinessException(ErrorCode.CONFLICT,"音轨已在其他位置修改，请刷新后重试");
        }
        List<TrackRow> rows=new ArrayList<>(); Set<String> ids=new HashSet<>();
        var previous=mapper.tracks(projectId).stream().collect(java.util.stream.Collectors.toMap(TrackRow::trackId,t -> t));
        for (TrackInput track:request.tracks()) {
            validate(track);
            if (!ids.add(track.id())) throw bad("音轨标识重复，请刷新后重试");
            com.vimix.asset.model.StorageRows.ObjectRow object;
            try { object=sources.resolve(userId,projectId,new Source(track.assetId(),track.candidateId(),track.kind())); }
            catch (BusinessException unavailable) {
                var old=previous.get(track.id());
                if (old==null || !retainedUnavailable(old,track)) throw unavailable;
                rows.add(new TrackRow(projectId,old.trackId(),old.kind(),old.assetId(),old.candidateId(),old.objectId(),old.label(),
                        old.sourceStartMs(),old.sourceEndMs(),old.projectStartMs(),old.projectEndMs(),old.volume(),old.loopAudio(),
                        old.fadeInMs(),old.fadeOutMs(),track.muted(),old.subtitles(),rows.size()));
                continue;
            }
            if (track.sourceEndMs()>object.durationMs()+100) throw bad("音频裁切区间超过素材时长");
            rows.add(new TrackRow(projectId,track.id(),track.kind(),track.assetId(),track.candidateId(),object.id(),
                    track.label().strip(),track.sourceStartMs(),Math.min(track.sourceEndMs(),object.durationMs()),
                    track.projectStartMs(),track.projectEndMs(),track.volume(),track.loop(),track.fadeInMs(),track.fadeOutMs(),
                    track.muted(),track.subtitles(),rows.size()));
        }
        mapper.clear(projectId); rows.forEach(mapper::insert);
        return get(userId,projectId);
    }
    /** 用户点合成时冻结并保护全部实际输入；调用方持有任务创建事务，IO在事务外。 */
    public Mix snapshot(long userId,long projectId,long taskId) {
        var settings=mapper.settings(projectId).orElse(new SettingsRow(projectId,0,1));
        List<MixTrack> tracks=new ArrayList<>(); List<Cue> cues=new ArrayList<>(); boolean replacesPlanSubtitles=false;
        for (var row:mapper.tracks(projectId)) {
            if (row.muted()) continue;
            var object=sources.resolve(userId,projectId,new Source(row.assetId(),row.candidateId(),row.kind()));
            if (row.sourceEndMs()>object.durationMs()+100) throw bad("音轨素材已变化，请重新设置裁切范围");
            mapper.pin(taskId,object.id());
            tracks.add(new MixTrack(storage.path(object),row.kind(),row.sourceStartMs(),row.sourceEndMs(),
                    row.projectStartMs(),row.projectEndMs(),row.volume(),row.loopAudio(),row.fadeInMs(),row.fadeOutMs()));
            if ("VOICE".equals(row.kind())) replacesPlanSubtitles=true;
            if (row.subtitles() && "VOICE".equals(row.kind())) {
                var transcript=transcripts.cached(userId,object.id());
                List<Cue> trackCues=transcript!=null && transcript.available() ? AudioTiming.cues(row,transcript) : List.of();
                if (trackCues.isEmpty()) trackCues=AudioTiming.speechCue(row,object.durationMs(),sources.speechText(userId,projectId,row.candidateId()));
                if (trackCues.isEmpty()) throw bad("口播音轨尚无可用转写时间段，请先转写录音或关闭该音轨字幕；不会套用旧方案字幕");
                cues.addAll(trackCues);
            }
        }
        return new Mix(settings.originalVolume(),List.copyOf(tracks),List.copyOf(cues),replacesPlanSubtitles);
    }
    public boolean configured(long projectId) { return mapper.settings(projectId).isPresent(); }
    public void release(long taskId) {
        var pinned=mapper.pinned(taskId); mapper.unpin(taskId); pinned.forEach(storage::deleteIfUnreferenced);
    }
    public void pin(long taskId,long objectId) { mapper.pin(taskId,objectId); }
    /** 调用方已持有源项目锁和事务；候选保留在原会话，不跨项目复制。 */
    public void copyAssetTracks(long sourceId,long targetId,java.time.Instant now) {
        mapper.copySettings(sourceId,targetId,now); mapper.copyAssetTracks(sourceId,targetId);
    }
    private Track view(long userId,TrackRow t) {
        String url=null; long duration=0; boolean unavailable=false;
        try {
            var object=sources.resolve(userId,t.projectId(),new Source(t.assetId(),t.candidateId(),t.kind()));
            url=storage.signedUrl(object.id()); duration=object.durationMs();
        } catch (BusinessException ex) { unavailable=true; }
        return new Track(t.trackId(),t.kind(),t.assetId(),t.candidateId(),t.label(),t.sourceStartMs(),t.sourceEndMs(),
                t.projectStartMs(),t.projectEndMs(),t.volume(),t.loopAudio(),t.fadeInMs(),t.fadeOutMs(),t.muted(),t.subtitles(),url,duration,unavailable);
    }
    static void validate(TrackInput t) {
        if (t==null || t.id()==null || !t.id().matches("[a-zA-Z0-9_-]{1,64}")
                || !Set.of("VOICE","MUSIC","SFX").contains(t.kind()==null ? "" : t.kind())
                || t.label()==null || t.label().isBlank() || t.label().length()>120
                || t.sourceStartMs()<0 || t.sourceEndMs()<=t.sourceStartMs() || t.sourceEndMs()>3_600_000
                || t.projectStartMs()<0 || t.projectEndMs()<=t.projectStartMs() || t.projectEndMs()>3_600_000
                || !finite(t.volume(),0,2) || t.fadeInMs()<0 || t.fadeOutMs()<0
                || t.fadeInMs()+t.fadeOutMs()>t.projectEndMs()-t.projectStartMs()
                || t.subtitles() && (!"VOICE".equals(t.kind()) || t.loop())) throw bad("音轨时间、音量或字幕设置无效");
    }
    private static boolean finite(double value,double min,double max) { return Double.isFinite(value) && value>=min && value<=max; }
    /** 失效引用可原样保留或静音，不能阻碍编辑其他音轨；再次用于合成仍必须通过来源校验。 */
    private static boolean retainedUnavailable(TrackRow old,TrackInput input) {
        return new TrackInput(old.trackId(),old.kind(),old.assetId(),old.candidateId(),old.label(),old.sourceStartMs(),old.sourceEndMs(),
                old.projectStartMs(),old.projectEndMs(),old.volume(),old.loopAudio(),old.fadeInMs(),old.fadeOutMs(),input.muted(),old.subtitles()).equals(input);
    }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
