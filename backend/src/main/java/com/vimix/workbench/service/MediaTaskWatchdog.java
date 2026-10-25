package com.vimix.workbench.service;

import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.workbench.mapper.MediaRecoveryMapper;
import com.vimix.workbench.mapper.TaskMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 调度线程只做本机状态核实；慢供应商IO由runner独立限量派发，不阻塞超期释放。 */
@Component
public class MediaTaskWatchdog {
    private static final Logger log=LoggerFactory.getLogger(MediaTaskWatchdog.class);
    private final TaskMapper tasks;
    private final MediaRecoveryMapper recovery;
    private final MediaTaskCompletionService completion;
    private final GenerationRunner runner;
    private final MediaRecoveryProperties policy;
    private final Clock clock;
    private final Instant bootedAt;

    public MediaTaskWatchdog(TaskMapper tasks, MediaRecoveryMapper recovery, MediaTaskCompletionService completion,
            GenerationRunner runner, MediaRecoveryProperties policy, Clock clock) {
        this.tasks=tasks; this.recovery=recovery; this.completion=completion; this.runner=runner;
        this.policy=policy; this.clock=clock;
        this.bootedAt=clock.instant();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() {
        for (var task:tasks.unfinishedGeneration()) {
            if (!task.createdAt().isBefore(bootedAt)) continue;
            runner.interrupt(task.id());
        }
    }

    @Scheduled(fixedDelay=10_000L,initialDelay=10_000L)
    public void reconcile() {
        runner.retryInterrupted();
        var now=clock.instant();
        for (var step:recovery.expired(now.minus(Duration.ofMinutes(policy.noTaskIdMinutes())),
                now.minus(Duration.ofMinutes(policy.taskDeadlineMinutes())),100)) {
            try { if (completion.expire(step.taskId(),step.id())) runner.cancelExpiredStep(step.id()); }
            catch (RuntimeException ex) { log.error("媒体任务超期处理失败 step={}",step.id(),ex); }
        }
        for (long taskId:recovery.unfinalized(100)) {
            try { completion.complete(taskId); }
            catch (RuntimeException ex) { log.error("媒体任务终态恢复失败 task={}",taskId,ex); }
        }
        runner.recoverUnknown();
    }
}
