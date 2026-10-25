package com.vimix.agent.service;

import com.vimix.agent.model.AgentModels.ToolReply;
import com.vimix.audio.model.AudioModels;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.audio.service.AudioAnalysisService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 音轨工具只修改本项目的受控引用与时间安排，不直接提交收费配音。 */
@Service
public class AgentAudioToolService {
    private final AudioTimelineService timeline;
    private final AudioAnalysisService analyses;
    private final JsonMapper json;

    public AgentAudioToolService(AudioTimelineService timeline, AudioAnalysisService analyses, JsonMapper json) {
        this.timeline = timeline; this.analyses = analyses; this.json = json;
    }

    public ToolReply handle(AgentUnitRow unit, String tool, JsonNode args) {
        if (!"CHAT".equals(unit.purpose())) throw new BusinessException(ErrorCode.BAD_REQUEST, "音轨工具只能用于当前项目聊天");
        if (unit.projectId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "当前单元没有关联创作项目");
        Object result = switch (tool) {
            case "vimix_audio_get" -> timeline.get(unit.userId(), unit.projectId());
            case "vimix_audio_save" -> timeline.save(unit.userId(), unit.projectId(), json.treeToValue(args, AudioModels.SaveTimeline.class));
            case "vimix_audio_analyze" -> analyses.analyze(unit.userId(), unit.projectId(), json.treeToValue(args, AudioModels.Source.class));
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "未注册的音轨工具");
        };
        return ToolReply.ok(json.writeValueAsString(result));
    }
}
