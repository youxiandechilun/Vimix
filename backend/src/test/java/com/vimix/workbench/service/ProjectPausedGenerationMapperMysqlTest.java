package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.GenerationContinuationMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Real MyBatis/MySQL in a random private database; no provider calls or daily business data. */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectPausedGenerationMapperMysqlTest extends ProjectConversationMysqlFixture {
    private record Fixture(long owner, long project, long plan, long source, List<Long> steps) {}

    private Fixture source(String state, String error, List<String> stepStates) {
        long owner = user();
        long project = project(owner).id();
        return source(owner, project, plan(project, 1), state, error, stepStates);
    }

    private Fixture source(long owner, long project, long plan, String state, String error, List<String> stepStates) {
        long source = task(owner, project, "GENERATE", state);
        jdbc.update("UPDATE business_task SET plan_version_id=?,error_code=? WHERE id=?", plan, error, source);
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < stepStates.size(); i++) {
            String type = switch (i % 3) { case 0 -> "SPEECH"; case 1 -> "IMAGE"; default -> "VIDEO"; };
            rows.add(new Object[] {source, i + 1, type, stepStates.get(i)});
        }
        if (!rows.isEmpty()) jdbc.batchUpdate("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (?,?,?,?)", rows);
        jdbc.update("INSERT INTO task_media_input(step_id,stage,model_id,prompt,duration_ms,shot_no,"
                + "reference_object_ids,created_at,input_mode,aspect_ratio,execution_json)"
                + " SELECT id,CASE step_type WHEN 'IMAGE' THEN 'IMAGES' WHEN 'VIDEO' THEN 'VIDEOS' ELSE 'SPEECH' END,"
                + "1,'frozen fixture',3000,step_no,'[]',UTC_TIMESTAMP(3),'DIRECT','16:9','{}'"
                + " FROM task_step WHERE task_id=?", source);
        var automatic = mapper(AutomaticVideoMapper.class);
        automatic.insert(source, owner, project, plan, "CONTINUOUS", clock.instant());
        automatic.finish(source, "FAILED", "fixture pause", clock.instant());
        return new Fixture(owner, project, plan, source, tasks.steps(source).stream().map(s -> s.id()).toList());
    }

    @Test
    void all246FrozenTerminalStepsAllowOnlyANewPlanAndLeaveOriginalTaskUntouched() {
        List<String> states = new ArrayList<>();
        states.add("SUCCEEDED");
        for (int i = 1; i < 246; i++) states.add("FAILED");
        var f = source("PARTIAL", "AUDIO_TIMING_BLOCKED", states);
        var originalTask = tasks.find(f.source()).orElseThrow();
        var originalSteps = tasks.steps(f.source());
        var originalInputs = jdbc.queryForList("SELECT * FROM task_media_input i JOIN task_step s ON s.id=i.step_id"
                + " WHERE s.task_id=? ORDER BY s.step_no", f.source());
        assertEquals(246, originalInputs.size());
        assertTrue(projects.hasPausedGeneration(f.owner(), f.project()), "original pause query must remain unchanged");
        assertFalse(projects.hasUnfinishedWork(f.owner(), f.project()));
        assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
        plan(f.project(), 2);
        assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
        assertEquals(originalTask, tasks.find(f.source()).orElseThrow());
        assertEquals(originalSteps, tasks.steps(f.source()));
        assertEquals(originalInputs, jdbc.queryForList("SELECT * FROM task_media_input i JOIN task_step s ON s.id=i.step_id"
                + " WHERE s.task_id=? ORDER BY s.step_no", f.source()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PARTIAL", "FAILED"})
    void bothSupportedTerminalTaskStatesAllowFrozenSucceededFailedAndCancelledSteps(String state) {
        var f = source(state, "AUDIO_TIMING_BLOCKED", List.of("SUCCEEDED", "FAILED", "CANCELLED"));
        assertTrue(projects.hasPausedGeneration(f.owner(), f.project()));
        assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @Test
    void oneMissingSnapshotAmongOtherwiseCompleteStepsStillBlocksANewPlan() {
        var f = source("PARTIAL", "AUDIO_TIMING_BLOCKED", List.of("SUCCEEDED", "FAILED", "FAILED"));
        jdbc.update("DELETE FROM task_media_input WHERE step_id=?", f.steps().getLast());
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @Test
    void emptyStepSetDoesNotQualifyAsCompleteFrozenInputs() {
        var f = source("FAILED", "AUDIO_TIMING_BLOCKED", List.of());
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"})
    void anyUnfinishedOrUnknownStepStillBlocksEvenWithASnapshot(String state) {
        var f = source("PARTIAL", "AUDIO_TIMING_BLOCKED", List.of("SUCCEEDED", state, "FAILED"));
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN", "SUCCEEDED", "CANCELLED"})
    void otherSourceTaskStatesDoNotQualifyForTheException(String state) {
        var f = source(state, "AUDIO_TIMING_BLOCKED", List.of("SUCCEEDED", "FAILED"));
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"UPSTREAM_UNAVAILABLE", "MEDIA_RECONCILIATION_EXPIRED"})
    void otherPauseReasonsRemainBlockingIncludingMissingErrorCode(String error) {
        var f = source("PARTIAL", error, List.of("SUCCEEDED", "FAILED"));
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @Test void terminalFrozenQualityPauseAllowsCorrectedTextButNotAnotherMediaRunAndKeepsOriginalInputs(){
        for(String state:List.of("PARTIAL","FAILED")){
            var f=source(state,"VIDEO_QUALITY_BLOCKED",List.of("SUCCEEDED","FAILED","CANCELLED"));
            var task=tasks.find(f.source()).orElseThrow();var steps=tasks.steps(f.source());
            var frozen=jdbc.queryForList("SELECT i.* FROM task_media_input i JOIN task_step s ON s.id=i.step_id WHERE s.task_id=? ORDER BY i.step_id",f.source());
            assertTrue(projects.hasPausedGeneration(f.owner(),f.project()));assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(),f.project()));
            assertEquals(List.of(f.source()),projects.correctableQualityRuns(f.owner(),f.project()).stream().map(t->t.id()).toList());
            assertTrue(projects.correctableQualityRuns(user(),f.project()).isEmpty());
            plan(f.project(),2);assertEquals(task,tasks.find(f.source()).orElseThrow());assertEquals(steps,tasks.steps(f.source()));
            assertEquals(frozen,jdbc.queryForList("SELECT i.* FROM task_media_input i JOIN task_step s ON s.id=i.step_id WHERE s.task_id=? ORDER BY i.step_id",f.source()));
        }
    }
    @Test void qualityPauseWithMissingSnapshotOrAnyActiveUnknownStepNeverQualifies(){
        for(String state:List.of("RUNNING","QUEUED","UNKNOWN","CANCEL_REQUESTED")){
            var f=source("PARTIAL","VIDEO_QUALITY_BLOCKED",List.of("SUCCEEDED",state));
            assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(),f.project()));assertTrue(projects.correctableQualityRuns(f.owner(),f.project()).isEmpty());
        }
        var f=source("PARTIAL","VIDEO_QUALITY_BLOCKED",List.of("SUCCEEDED","FAILED"));jdbc.update("DELETE FROM task_media_input WHERE step_id=?",f.steps().getLast());
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(),f.project()));assertTrue(projects.correctableQualityRuns(f.owner(),f.project()).isEmpty());
    }

    @Test
    void anotherBlockedRunCannotBeMaskedByAnAllowedAudioTimingRun() {
        var f = source("PARTIAL", "AUDIO_TIMING_BLOCKED", List.of("SUCCEEDED", "FAILED"));
        source(f.owner(), f.project(), f.plan(), "FAILED", "UPSTREAM_UNAVAILABLE", List.of("FAILED"));
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @Test
    void unknownTaskOrStepOutsideTheAllowedRunRemainsBlocking() {
        var f = source("PARTIAL", "AUDIO_TIMING_BLOCKED", List.of("SUCCEEDED", "FAILED"));
        long other = task(f.owner(), f.project(), "CHAT", "UNKNOWN");
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
        tasks.updateStatus(other, "FAILED", null, null, clock.instant());
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (?,1,'VIDEO','UNKNOWN')", other);
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
        jdbc.update("UPDATE task_step SET status='FAILED' WHERE task_id=?", other);
        assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }

    @Test
    void continuedOldRunKeepsExistingPauseSemanticsAndQueriesAreScopedToOwnerAndProject() {
        var f = source("FAILED", "UPSTREAM_UNAVAILABLE", List.of("FAILED"));
        assertTrue(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
        long otherOwner = user();
        assertFalse(projects.hasPausedGenerationBlockingPlan(otherOwner, f.project()));
        assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(), project(f.owner()).id()));
        long child = task(f.owner(), f.project(), "GENERATE", "FAILED");
        mapper(GenerationContinuationMapper.class).insert(f.source(), child, clock.instant());
        assertFalse(projects.hasPausedGeneration(f.owner(), f.project()));
        assertFalse(projects.hasPausedGenerationBlockingPlan(f.owner(), f.project()));
    }
}
