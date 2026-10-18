package com.vimix.work.service;

import com.vimix.asset.service.StorageService;
import com.vimix.notification.service.NotificationService;
import com.vimix.work.mapper.WorkMapper;
import com.vimix.work.model.WorkRows.WorkRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 作品期限推进：ACTIVE→RECOVERABLE→PURGE_PENDING→PURGED。清理前在锁内重读状态与版本，
 * 只释放本作品引用，底层文件仍被其他有效对象引用时不删除。并发恢复／移库以版本条件互斥。
 */
@Component
public class WorkLifecycleJob {

    private static final Logger log = LoggerFactory.getLogger(WorkLifecycleJob.class);
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));

    private final WorkMapper mapper;
    private final StorageService storage;
    private final NotificationService notifications;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public WorkLifecycleJob(WorkMapper mapper, StorageService storage, NotificationService notifications,
            TransactionTemplate transactions, Clock clock) {
        this.mapper = mapper;
        this.storage = storage;
        this.notifications = notifications;
        this.transactions = transactions;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 60_000L, initialDelay = 20_000L)
    public void advance() {
        Instant now = clock.instant();
        remind(now);
        mapper.markRecoverable(now);
        mapper.markPurgePending(now);
        for (WorkRow work : mapper.purgePending(50)) {
            try {
                purge(work.id());
            } catch (RuntimeException ex) {
                log.error("作品清理失败，稍后重试 work={}", work.id(), ex);
            }
        }
    }

    private void purge(long workId) {
        Long objectId = transactions.execute(status -> {
            WorkRow current = mapper.lock(workId).orElse(null);
            if (current == null || !"PURGE_PENDING".equals(current.status())) {
                return null;
            }
            if (mapper.updateStatus(workId, current.version(), "PURGED", null) != 1) {
                return null;
            }
            mapper.insertEvent(workId, "PURGE", current.expiresAt(), null, current.purgeAt(), null, "system", clock.instant());
            notifications.notify(current.userId(), "WORK_PURGED", "WORK", workId, String.valueOf(current.purgeAt()),
                    "作品已清理", "「" + current.title() + "」已超过恢复期并完成清理，无法恢复。");
            return current.objectId();
        });
        if (objectId != null) {
            storage.deleteIfUnreferenced(objectId);
        }
    }

    private void remind(Instant now) {
        for (WorkRow w : mapper.expiringBetween(now, now.plus(Duration.ofHours(24)))) {
            notifications.notify(w.userId(), "WORK_EXPIRING_24H", "WORK", w.id(), String.valueOf(w.expiresAt()),
                    "作品即将到期", "「" + w.title() + "」将于 " + DISPLAY.format(w.expiresAt()) + "（北京时间）自然到期，之后进入恢复区。");
        }
        for (WorkRow w : mapper.purgingBetween(now, now.plus(Duration.ofDays(7)))) {
            boolean oneDay = w.purgeAt().isBefore(now.plus(Duration.ofDays(1)));
            notifications.notify(w.userId(), oneDay ? "WORK_PURGE_1D" : "WORK_PURGE_7D", "WORK", w.id(),
                    String.valueOf(w.purgeAt()), "恢复区作品即将清理",
                    "「" + w.title() + "」将于 " + DISPLAY.format(w.purgeAt()) + "（北京时间）最终清理，可在此前下载、恢复或移入素材库。");
        }
    }
}
