package com.vimix.modelcfg.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelPreferenceService;
import com.vimix.modelcfg.service.ModelPreferenceService.KindPreference;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 用户模型偏好：设置页管理图片／视频／语音转写，工作台底部管理文本模型与思考强度。 */
@RestController
@RequestMapping("/api/v1/models")
public class ModelController {

    /** modelId 为空：转写表示明确使用本机 Whisper，其它类型清除用户选择。 */
    public record PreferenceRequest(@JsonProperty(required = true) Long modelId, @Size(max = 16) String reasoningEffort) {
    }

    private final ModelPreferenceService preferenceService;

    public ModelController(ModelPreferenceService preferenceService) {
        this.preferenceService = preferenceService;
    }

    @GetMapping("/preferences")
    public ApiResponse<List<KindPreference>> preferences(CurrentUser user) {
        return ApiResponse.ok(List.of(preferenceService.preference(user.userId(), Kind.TEXT),
                preferenceService.preference(user.userId(), Kind.IMAGE),
                preferenceService.preference(user.userId(), Kind.VIDEO),
                preferenceService.preference(user.userId(), Kind.TRANSCRIPTION),
                preferenceService.preference(user.userId(), Kind.SPEECH)));
    }

    @PutMapping("/preferences/{kind}")
    public ApiResponse<KindPreference> update(CurrentUser user, @PathVariable Kind kind,
            @RequestBody PreferenceRequest request) {
        return ApiResponse.ok(preferenceService.update(user.userId(), kind, request.modelId(), request.reasoningEffort()));
    }
}
