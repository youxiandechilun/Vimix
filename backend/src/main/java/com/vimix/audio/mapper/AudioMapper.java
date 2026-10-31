package com.vimix.audio.mapper;

import com.vimix.audio.model.AudioModels.SettingsRow;
import com.vimix.audio.model.AudioModels.TrackRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AudioMapper {
    @Select("SELECT project_id,revision,original_volume FROM project_audio_settings WHERE project_id=#{projectId}")
    Optional<SettingsRow> settings(@Param("projectId") long projectId);
    @Insert("INSERT IGNORE INTO project_audio_settings(project_id,revision,original_volume,updated_at) VALUES(#{projectId},0,1,#{now})")
    int ensure(@Param("projectId") long projectId, @Param("now") Instant now);
    @Update("UPDATE project_audio_settings SET revision=revision+1,original_volume=#{volume},updated_at=#{now}"
            + " WHERE project_id=#{projectId} AND revision=#{revision}")
    int advance(@Param("projectId") long projectId,@Param("revision") long revision,@Param("volume") double volume,@Param("now") Instant now);
    @Select("SELECT project_id,track_id,kind,asset_id,candidate_id,object_id,label,source_start_ms,source_end_ms,project_start_ms,"
            + "project_end_ms,volume,loop_audio,fade_in_ms,fade_out_ms,muted,subtitles,sort_no FROM project_audio_track"
            + " WHERE project_id=#{projectId} ORDER BY sort_no,track_id")
    List<TrackRow> tracks(@Param("projectId") long projectId);
    @Delete("DELETE FROM project_audio_track WHERE project_id=#{projectId}")
    int clear(@Param("projectId") long projectId);
    @Insert("INSERT INTO project_audio_track(project_id,track_id,kind,asset_id,candidate_id,object_id,label,source_start_ms,"
            + "source_end_ms,project_start_ms,project_end_ms,volume,loop_audio,fade_in_ms,fade_out_ms,muted,subtitles,sort_no)"
            + " VALUES(#{t.projectId},#{t.trackId},#{t.kind},#{t.assetId},#{t.candidateId},#{t.objectId},#{t.label},#{t.sourceStartMs},"
            + "#{t.sourceEndMs},#{t.projectStartMs},#{t.projectEndMs},#{t.volume},#{t.loopAudio},#{t.fadeInMs},#{t.fadeOutMs},#{t.muted},#{t.subtitles},#{t.sortNo})")
    int insert(@Param("t") TrackRow track);
    @Insert("INSERT IGNORE INTO task_audio_input(task_id,object_id) VALUES(#{taskId},#{objectId})")
    int pin(@Param("taskId") long taskId,@Param("objectId") long objectId);
    @Delete("DELETE FROM task_audio_input WHERE task_id=#{taskId}")
    int unpin(@Param("taskId") long taskId);
    @Select("SELECT object_id FROM task_audio_input WHERE task_id=#{taskId}")
    List<Long> pinned(@Param("taskId") long taskId);
    @Insert("INSERT INTO speech_request(task_id,fingerprint,request_json) VALUES(#{taskId},#{fingerprint},#{request})")
    int speech(@Param("taskId") long taskId,@Param("fingerprint") String fingerprint,@Param("request") String request);
    @Select("SELECT fingerprint FROM speech_request WHERE task_id=#{taskId}")
    Optional<String> speechFingerprint(@Param("taskId") long taskId);
    @Insert("INSERT INTO project_audio_settings(project_id,revision,original_volume,updated_at)"
            + " SELECT #{targetId},1,original_volume,#{now} FROM project_audio_settings WHERE project_id=#{sourceId}")
    int copySettings(@Param("sourceId") long sourceId,@Param("targetId") long targetId,@Param("now") Instant now);
    @Insert("INSERT INTO project_audio_track(project_id,track_id,kind,asset_id,candidate_id,object_id,label,source_start_ms,source_end_ms,"
            + "project_start_ms,project_end_ms,volume,loop_audio,fade_in_ms,fade_out_ms,muted,subtitles,sort_no)"
            + " SELECT #{targetId},track_id,kind,asset_id,NULL,object_id,label,source_start_ms,source_end_ms,project_start_ms,project_end_ms,"
            + "volume,loop_audio,fade_in_ms,fade_out_ms,muted,subtitles,sort_no FROM project_audio_track WHERE project_id=#{sourceId} AND asset_id IS NOT NULL")
    int copyAssetTracks(@Param("sourceId") long sourceId,@Param("targetId") long targetId);
    @Select("SELECT DISTINCT asset_id FROM project_audio_track WHERE project_id=#{projectId} AND asset_id IS NOT NULL"
            + " AND kind IN ('MUSIC','SFX') AND asset_id NOT IN (SELECT asset_id FROM project_audio_track"
            + " WHERE project_id=#{projectId} AND kind='VOICE' AND asset_id IS NOT NULL)"
            + " UNION SELECT asset_id FROM project_element_binding WHERE project_id=#{projectId} AND element_type IN ('MUSIC','SFX')"
            + " AND NOT EXISTS(SELECT 1 FROM project_audio_settings WHERE project_id=#{projectId})"
            + " AND action='REPLACE' AND asset_id IS NOT NULL AND asset_id NOT IN (SELECT asset_id FROM project_element_binding"
            + " WHERE project_id=#{projectId} AND element_type='VOICE' AND action='REPLACE' AND asset_id IS NOT NULL)")
    List<Long> nonSpeechAssetIds(@Param("projectId") long projectId);
    @Select("SELECT id FROM business_task WHERE task_type='COMPOSE' AND status IN ('QUEUED','RUNNING') AND created_at<#{before}")
    List<Long> interruptedComposes(@Param("before") Instant before);
    @Select("SELECT DISTINCT a.task_id FROM task_audio_input a JOIN business_task t ON t.id=a.task_id"
            + " WHERE t.status NOT IN ('QUEUED','RUNNING','UNKNOWN','CANCEL_REQUESTED')"
            + " AND NOT EXISTS(SELECT 1 FROM automatic_video_run ar WHERE ar.task_id=t.id AND ar.state IN ('WAITING','COMPOSING')) ORDER BY a.task_id LIMIT 100")
    List<Long> closedPinnedTasks();
}
