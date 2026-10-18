package com.vimix.common.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 统一的 vimix.* 配置；环境差异由外部变量覆盖同一结构。 */
@Validated
@ConfigurationProperties(prefix = "vimix")
public record VimixProperties(
        @NotBlank String environment,
        @NotBlank String dataDir,
        @Positive int sessionTtlHours,
        @Positive int candidateTtlHours,
        @NotBlank String internalToken,
        @NotBlank String credentialKey,
        @NotBlank String devPaymentSecret,
        @NotBlank String agentHostUrl,
        @NotBlank String sourceServiceUrl,
        @NotBlank String publicBaseUrl,
        String ffmpegDir,
        /** 仅开发模拟媒体：每次生成额外等待的秒数，用于在本机演示任务进行中的状态 */
        int devMediaDelaySeconds) {

    /** 返回 ffmpeg 工具可执行名；未配置目录时使用 PATH。 */
    public String ffmpegTool(String name) {
        return ffmpegDir == null || ffmpegDir.isBlank() ? name : Path.of(ffmpegDir, name).toString();
    }

    public boolean isLocal() {
        return "local".equals(environment);
    }

    public Path dataPath() {
        return Path.of(dataDir).toAbsolutePath().normalize();
    }
}
