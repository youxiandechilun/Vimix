package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.GeneratedId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Actual SQL state claim, isolated from user tasks, provider calls and business accounting. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationQualityTaskStateMysqlTest extends ProjectConversationMysqlFixture {
    private static final Instant CREATED=Instant.parse("2026-10-29T10:00:00Z");
    private static final Instant CLAIMED=CREATED.plusSeconds(9);
    private static final Instant FINISHED=CREATED.plusSeconds(1);
    record Sample(long task,long step,long auth) { }

    Sample sample(String status) {
        long owner=user(),project=project(owner).id(),review=task(owner,project,"VIDEO_REVIEW",status);
        String key=key();
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,model_config_id,price_version_id,max_micro,media_units,media_unit_price_micro,status,settled_text_micro,settled_media_micro,created_at,updated_at) VALUES(?,?,'VIDEO_REVIEW',?,9,4,2000000,0,0,'RESERVED',0,0,?,?)",
                owner,key,project,Timestamp.from(CREATED),Timestamp.from(CREATED));
        long auth=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",Long.class,owner,key);
        jdbc.update("UPDATE business_task SET authorization_id=?,model_config_id=9,price_version_id=4,progress_done=0,progress_total=1,sdk_unit_id='actual-review-unit',created_at=?,updated_at=? WHERE id=?",
                auth,Timestamp.from(CREATED),Timestamp.from(CREATED),review);
        var step=new GeneratedId();tasks.insertStep(step,review,1,"VIDEO",null,"model:9");
        return new Sample(review,step.value(),auth);
    }

    Map<String,Object> row(Sample s) {return jdbc.queryForMap("SELECT * FROM business_task WHERE id=?",s.task);}
    Map<String,Object> unrelated(Sample s) {
        return Map.of("step",jdbc.queryForMap("SELECT * FROM task_step WHERE id=?",s.step),
                "authorization",jdbc.queryForMap("SELECT * FROM billing_authorization WHERE id=?",s.auth),
                "ledger",jdbc.queryForList("SELECT * FROM credit_ledger ORDER BY id"),
                "usage",jdbc.queryForList("SELECT * FROM usage_call ORDER BY id"),
                "sdk",jdbc.queryForList("SELECT * FROM sdk_billing_call ORDER BY charge_id"));
    }
    Map<String,Object> stable(Map<String,Object> row) {
        var result=new LinkedHashMap<>(row);result.remove("status");result.remove("updated_at");return result;
    }

    @Test void queuedReviewClaimBecomesRunningWithOnlyStateAndTimestampChanged() {
        var s=sample("QUEUED");var before=row(s);var money=unrelated(s);
        assertEquals(1,tasks.claimQueued(s.task,CLAIMED));
        var after=row(s);assertEquals("RUNNING",after.get("status"));
        assertEquals(CLAIMED,tasks.find(s.task).orElseThrow().updatedAt());
        assertEquals(stable(before),stable(after));assertEquals(money,unrelated(s));
    }

    @Test void repeatedRunningClaimDoesNotAdvanceItsTimestampOrTouchAuthorizationAndStep() {
        var s=sample("RUNNING");var before=row(s);var money=unrelated(s);
        assertEquals(0,tasks.claimQueued(s.task,CLAIMED));
        assertEquals(0,tasks.claimQueued(s.task,CLAIMED.plusSeconds(60)));
        assertEquals(before,row(s));assertEquals(money,unrelated(s));
    }

    @ParameterizedTest
    @ValueSource(strings={"SUCCEEDED","PARTIAL","FAILED","CANCELLED","UNKNOWN","CANCEL_REQUESTED"})
    void completedOrUncertainReviewCannotBeOverwrittenByLateQueuedClaim(String state) {
        var s=sample(state);var before=row(s);var money=unrelated(s);
        assertEquals(0,tasks.claimQueued(s.task,CLAIMED));
        assertEquals(before,row(s));assertEquals(money,unrelated(s));
    }

    @Test void reviewFinishingBeforeStartReturnsKeepsItsActualTerminalTimestamp() {
        var s=sample("QUEUED");
        tasks.updateStatus(s.task,"PARTIAL","VIDEO_QUALITY_REWORK","真实验收未通过",FINISHED);
        var finished=row(s);var money=unrelated(s);
        assertEquals(0,tasks.claimQueued(s.task,CLAIMED));
        assertEquals(finished,row(s));assertEquals(FINISHED,tasks.find(s.task).orElseThrow().updatedAt());
        assertEquals("PARTIAL",tasks.find(s.task).orElseThrow().status());assertEquals(money,unrelated(s));
    }
}
