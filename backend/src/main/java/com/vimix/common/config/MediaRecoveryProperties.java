package com.vimix.common.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 无任务号从首次未知计时；已有任务号从首次执行计时，查询失败不延长截止时间。 */
@Validated
@ConfigurationProperties(prefix = "vimix.media-recovery")
public record MediaRecoveryProperties(@Min(1) @Max(120) int noTaskIdMinutes,
        @Min(1) @Max(240) int taskDeadlineMinutes) { }
