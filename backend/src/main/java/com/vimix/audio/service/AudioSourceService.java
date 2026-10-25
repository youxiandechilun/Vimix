package com.vimix.audio.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.model.AudioModels.Source;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.service.CandidateMediaAccess;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class AudioSourceService {
    private final AssetService assets;
    private final TaskMapper tasks;
    private final CandidateMediaAccess candidates;
    private final StorageService storage;
    public AudioSourceService(AssetService assets,TaskMapper tasks,CandidateMediaAccess candidates,StorageService storage) {
        this.assets=assets; this.tasks=tasks; this.candidates=candidates; this.storage=storage;
    }
    public ObjectRow resolve(long userId,long projectId,Source source) {
        if (source==null || !Set.of("VOICE","MUSIC","SFX").contains(source.kind()==null ? "" : source.kind())
                || (source.assetId()==null)==(source.candidateId()==null)) throw bad("请选择一个音频素材或音频候选");
        ObjectRow object;
        if (source.assetId()!=null) {
            var asset=assets.get(userId,source.assetId());
            if (!"AUDIO".equals(asset.assetType()) || asset.objectId()==null) throw bad("所选素材不是音频");
            object=storage.object(asset.objectId());
        } else {
            var candidate=tasks.candidate(userId,source.candidateId()).filter(c -> c.projectId()==projectId && "AUDIO".equals(c.kind()))
                    .orElseThrow(BusinessException::notFound);
            object=candidates.resolve(userId,candidate.id());
        }
        if (object.ownerUserId()!=userId || object.kind()!=MediaKind.AUDIO || !storage.exists(object)
                || object.durationMs()==null || object.durationMs()<=0 || object.durationMs()>3_600_000) {
            throw bad("音频不存在、时长无效或超过一小时，请重新选择");
        }
        return object;
    }
    /** 只有本项目真实配音任务的原输入，才能作为无逐句时码的整段字幕。 */
    public String speechText(long userId,long projectId,Long candidateId) {
        if (candidateId==null) return null;
        var candidate=tasks.candidate(userId,candidateId)
                .filter(c -> c.projectId()==projectId && "AUDIO".equals(c.kind())).orElseThrow(BusinessException::notFound);
        var task=tasks.find(candidate.taskId()).filter(t -> t.userId()==userId && t.projectId()!=null && t.projectId()==projectId)
                .orElseThrow(BusinessException::notFound);
        return "SPEECH".equals(task.taskType()) ? candidate.textContent() : null;
    }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
