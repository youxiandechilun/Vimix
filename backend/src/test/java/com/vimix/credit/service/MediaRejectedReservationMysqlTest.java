package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;

/** 私有 MySQL 复现历史拒绝请求的核实：只释放视频预占，保留已交付图片费用和其他授权。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MediaRejectedReservationMysqlTest extends SdkBillingMysqlFixture {
    private static final long IMAGE_CHARGED = 36_000_000L;
    private static final long VIDEO_RESERVED = 270_000_000L;
    private static final long ALREADY_FAILED_VIDEO = 30_000_000L;
    private static final long OTHER_RESERVED = 59_902_989L;

    @Test
    void confirmedRejectedVideosReleaseTheirReservationOnceWithoutChangingOtherCharges() {
        var owner = unit(0);
        billing.finalizeAuthorization(owner.taskId());
        sql("UPDATE credit_account SET balance_micro=1000000000 WHERE user_id=" + owner.userId());
        sql("UPDATE credit_batch SET total_micro=1000000000 WHERE user_id=" + owner.userId());
        model(199, "IMAGE"); model(299, "VIDEO");
        var image = authorize(owner.userId(), "images", 199, 40_000_000L, 10, 4_000_000L);
        var video = authorize(owner.userId(), "videos", 299, VIDEO_RESERVED, 9, 30_000_000L);
        var other = authorize(owner.userId(), "unrelated", 99, OTHER_RESERVED, 0, 0);
        var key = new GeneratedId(); var now = Instant.now();
        tasks.insert(key, new TaskRow(0, owner.userId(), null, null, "GENERATE", "UNKNOWN", "historical-rejections",
                null, null, null, null, null, 19, 19, null, null, null, null, false, now, now), now);
        long taskId = key.value();
        tasks.insertTaskAuthorization(taskId, "IMAGE", image.id());
        tasks.insertTaskAuthorization(taskId, "VIDEO", video.id());
        for (int number = 1; number <= 19; number++) {
            boolean picture = number <= 10;
            String status = number <= 9 ? "SUCCEEDED" : number == 10 || number == 19 ? "FAILED" : "UNKNOWN";
            var step = new GeneratedId();
            tasks.insertStep(step, taskId, number, picture ? "IMAGE" : "VIDEO", null, "private-test");
            String code = "SUCCEEDED".equals(status) ? null
                    : number == 19 ? "KEYFRAME_FAILED" : picture ? "PROVIDER_FAILED" : "RESULT_UNKNOWN";
            tasks.updateStep(step.value(), status, null, code,
                    picture || number == 19 ? null : "HTTP 503: No eligible Grok media accounts", now);
            billing.recordMediaUnit(picture ? image.id() : video.id(), unitKey(taskId, number), step.value(),
                    "SUCCEEDED".equals(status) ? "DELIVERED" : status);
        }
        var settledImage = billing.finalizeAuthorization(image.id());
        assertEquals("SETTLED", settledImage.status());
        assertEquals(IMAGE_CHARGED, settledImage.settledMediaMicro());
        assertEquals("RECONCILING", billing.finalizeAuthorization(video.id()).status());
        assertEquals(8, billing.mediaUnits(video.id()).stream().filter(u -> "UNKNOWN".equals(u.status())).count());
        var before = credits.account(owner.userId()).orElseThrow();
        assertEquals(1_000_000_000L - IMAGE_CHARGED, before.balanceMicro());
        // 已明确失败的一条先释放30；其余8条仍未知，保留240等待核实。
        assertEquals(VIDEO_RESERVED - ALREADY_FAILED_VIDEO + OTHER_RESERVED, before.reservedMicro());

        // 使用与本次人工核实相同的真实 Mapper、计费服务及事务，不改账户或账本余额。
        new TransactionTemplate(manager).executeWithoutResult(ignored -> {
            billing.lockAuthorization(video.id());
            tasks.lockTask(taskId).orElseThrow();
            for (var step : tasks.steps(taskId)) {
                if (!"VIDEO".equals(step.stepType()) || !"UNKNOWN".equals(step.status())) continue;
                assertNull(step.providerTaskId());
                billing.recordMediaUnit(video.id(), unitKey(taskId, step.stepNo()), step.id(), "FAILED");
                assertEquals(1, tasks.updateStep(step.id(), "FAILED", null, "PROVIDER_REJECTED",
                        "上游明确拒绝请求，未创建生成任务", Instant.now()));
            }
            assertEquals("RELEASED", billing.finalizeAuthorization(video.id()).status());
            assertEquals(1, tasks.updateStatus(taskId, "PARTIAL", null, null, Instant.now()));
        });

        var after = credits.account(owner.userId()).orElseThrow();
        assertEquals(before.balanceMicro(), after.balanceMicro());
        assertEquals(before.availableMicro() + VIDEO_RESERVED - ALREADY_FAILED_VIDEO, after.availableMicro());
        assertEquals(OTHER_RESERVED, after.reservedMicro());
        assertEquals(settledImage, billing.authorization(image.id()));
        assertEquals(other, billing.authorization(other.id()));
        assertEquals("PARTIAL", tasks.find(taskId).orElseThrow().status());
        assertEquals(19, tasks.steps(taskId).size());
        assertEquals(9, tasks.steps(taskId).stream().filter(s -> "VIDEO".equals(s.stepType()) && "FAILED".equals(s.status())).count());
        assertEquals(9, tasks.steps(taskId).stream().filter(s -> "IMAGE".equals(s.stepType()) && "SUCCEEDED".equals(s.status())).count());
        assertEquals(9, billing.mediaUnits(video.id()).size());
        assertTrue(billing.mediaUnits(video.id()).stream().allMatch(u -> "FAILED".equals(u.status())));
        assertEquals(0, billing.authorization(video.id()).settledMicro());
        assertEquals(VIDEO_RESERVED, scalar("SELECT SUM(released_micro) FROM reservation_allocation WHERE authorization_id=" + video.id()));
        assertEquals(OTHER_RESERVED, scalar("SELECT SUM(reserved_micro-settled_micro-released_micro)"
                + " FROM reservation_allocation WHERE authorization_id=" + other.id()));
        var batch = credits.batches(owner.userId()).getFirst();
        assertEquals(IMAGE_CHARGED, batch.usedMicro()); assertEquals(OTHER_RESERVED, batch.reservedMicro());
        assertEquals(2, scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id=" + video.id() + " AND entry_type='RELEASE'"));
        assertEquals(VIDEO_RESERVED, scalar("SELECT SUM(amount_micro) FROM credit_ledger WHERE authorization_id=" + video.id() + " AND entry_type='RELEASE'"));
        assertEquals(0, scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id=" + video.id() + " AND entry_type='SETTLE'"));
        long ledgerCount = credits.ledgerCount(owner.userId(), null);
        assertEquals("RELEASED", billing.finalizeAuthorization(video.id()).status());
        assertEquals("RELEASED", billing.finalizeAuthorization(video.id()).status());
        assertEquals(after, credits.account(owner.userId()).orElseThrow());
        assertEquals(ledgerCount, credits.ledgerCount(owner.userId(), null));
    }

    private AuthorizationRow authorize(long userId, String key, long model, long max, int units, long price) {
        return billing.authorize(new BillingService.AuthorizationRequest(userId, key, "GENERATE", null, null, null,
                model, model, max, units, price, false));
    }

    private void model(long id, String kind) {
        sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,created_at,updated_at) VALUES ("
                + id + ",'private-media-" + id + "','私库媒体模型','" + kind
                + "','local-test','test','test-model',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
    }

    private static String unitKey(long taskId, int stepNo) {
        return "task:" + taskId + ":step:" + stepNo;
    }
}
