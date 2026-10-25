package com.vimix.audio.service;

import com.vimix.audio.mapper.AudioMapper;
import com.vimix.workbench.mapper.TaskMapper;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 旧进程的本机合成不会恢复执行；明确结束后解除输入保护，清理失败可重复扫描。 */
@Component
public class AudioInputCleanup {
    private static final Logger log=LoggerFactory.getLogger(AudioInputCleanup.class);
    private final AudioMapper mapper;
    private final TaskMapper tasks;
    private final AudioTimelineService audio;
    private final Clock clock;
    private final Instant bootedAt;
    public AudioInputCleanup(AudioMapper mapper,TaskMapper tasks,AudioTimelineService audio,Clock clock) {
        this.mapper=mapper; this.tasks=tasks; this.audio=audio; this.clock=clock; this.bootedAt=clock.instant();
    }
    @EventListener(ApplicationReadyEvent.class)
    public void interrupted() {
        for (long id:mapper.interruptedComposes(bootedAt)) {
            tasks.updateStatus(id,"FAILED","COMPOSE_FAILED","上次合成进程已结束，请重新合成；不会重新生成镜头",clock.instant());
        }
        cleanup();
    }
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void cleanup() {
        for (long id:mapper.closedPinnedTasks()) {
            try { audio.release(id); }
            catch (RuntimeException ex) { log.warn("合成输入引用清理失败 task={}",id); }
        }
    }
}
