package com.vimix.common.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 图片和视频均从首次执行计时，最多五分钟；查询和响应不会延后截止时间。 */
@Validated
@ConfigurationProperties(prefix = "vimix.media-recovery")
public record MediaRecoveryProperties(@Min(1) @Max(5) int noTaskIdMinutes,
        @Min(1) @Max(5) int taskDeadlineMinutes) { }
