package com.vimix.admin.controller;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 展示已经接入的本机执行器；读取描述不会加载模型或执行可用性检测。 */
@RestController
@RequestMapping("/api/admin/models/local")
public class AdminLocalModelController {
    public record LocalModelView(String id, String displayName, String kind, String source, String engine,
            String execution, String status, String billing, String note) {
    }

    // 对应 TranscriptService 调用 integrations/asr/transcribe.py 的现有执行链。
    private static final List<LocalModelView> MODELS = List.of(new LocalModelView(
            "local-whisper", "本机 Whisper", "TRANSCRIPTION", "LOCAL", "faster-whisper", "ON_DEMAND",
            "NOT_PROBED", "NO_CREDIT", "默认 large-v3，GPU CUDA／float16。按需启动，不自动降级；此页仅读取配置，不执行转写检测。"));

    @GetMapping
    public ApiResponse<List<LocalModelView>> list(AdminPrincipal admin) {
        admin.require("models");
        return ApiResponse.ok(MODELS);
    }
}
