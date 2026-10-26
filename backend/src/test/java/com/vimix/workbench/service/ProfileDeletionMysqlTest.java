package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 随机私有 MySQL 库验证删除关联、历史保留及提交竞态，不触碰用户资料。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProfileDeletionMysqlTest extends ProjectConversationMysqlFixture {
    private final AssetService assetService = mock(AssetService.class);
    private AssetMapper assets() { return mapper(AssetMapper.class); }
    private ProfileService profiles() { return proxy(new ProfileService(assets(), assetService, clock, projects), ProfileService.class); }

    @Test void deletingProfileClearsSelectionsButPreservesSourceAssetsBindingsAndDeliveredResults() {
        long owner = user(), id = profile(owner); var project = project(owner); var rows = assets();
        var asset = new GeneratedId();
        rows.insert(asset, new AssetRow(0, owner, "IMAGE", "原始资料图", null, null, null, "UPLOAD", null,
                clock.instant(), clock.instant()), clock.instant());
        rows.insertProfileItem(id, asset.value(), "正面", 0);
        projectService.select(owner, project.id(), "PROFILE", id, true);
        projectService.select(owner, project.id(), "ASSET", asset.value(), true);
        binding(project.id(), id);
        long task = task(owner, project.id(), "GENERATE", "SUCCEEDED");
        jdbc.update("INSERT INTO candidate(user_id,project_id,task_id,kind,title,text_content,status,generated_at,expires_at)"
                + " VALUES(?,?,?,'TEXT','已生成结果','保留内容','AVAILABLE',NOW(3),DATE_ADD(NOW(3),INTERVAL 1 DAY))", owner, project.id(), task);
        profiles().delete(owner, id);
        assertTrue(rows.profile(owner, id).isEmpty());
        assertTrue(rows.profileItems(id).isEmpty());
        assertTrue(rows.find(owner, asset.value()).isPresent());
        assertEquals(1, projectService.selections(owner, project.id()).size());
        assertEquals("ASSET", projectService.selections(owner, project.id()).getFirst().itemType());
        assertEquals(id, elementBindings.list(project.id()).getFirst().profileId());
        assertEquals(1, count("candidate", project.id()));
        assertEquals(1, count("business_task", project.id()));
        verifyNoInteractions(assetService);
    }

    @Test void selectedOrElementBoundProfileCannotBeDeletedDuringItsProjectTask() {
        for (boolean selected : new boolean[] { true, false }) {
            long owner = user(), id = profile(owner); var project = project(owner);
            if (selected) projectService.select(owner, project.id(), "PROFILE", id, true);
            else binding(project.id(), id);
            task(owner, project.id(), "CHAT", "RUNNING");
            var error = assertThrows(BusinessException.class, () -> profiles().delete(owner, id));
            assertEquals(ErrorCode.CONFLICT, error.code());
            assertTrue(error.getMessage().contains("等待任务结束"));
            assertTrue(assets().profile(owner, id).isPresent());
            assertEquals(selected ? 1 : 0, projectService.selections(owner, project.id()).size());
        }
    }

    @Test void unrelatedTasksAndDetachedFrozenMediaDoNotPreventDeletingAProfile() {
        long owner = user(), id = profile(owner); var unrelated = project(owner);
        task(owner, unrelated.id(), "CHAT", "RUNNING");
        var original = project(owner);
        long task = task(owner, original.id(), "GENERATE", "UNKNOWN");
        var step = new GeneratedId(); tasks.insertStep(step, task, 1, "IMAGE", null, "fixture");
        tasks.updateStep(step.value(), "UNKNOWN", "original-provider-id", "PROVIDER_PENDING", null, clock.instant());
        generationInputs.insert(new InputRow(step.value(), "IMAGES", 91, "已冻结的人物外观提示词", 0, 1,
                123L, "IMAGE", null, "[124]", clock.instant()));
        profiles().delete(owner, id);
        assertTrue(assets().profile(owner, id).isEmpty());
        assertEquals("已冻结的人物外观提示词", jdbc.queryForObject("SELECT prompt FROM task_media_input WHERE step_id=?", String.class, step.value()));
        assertEquals("original-provider-id", jdbc.queryForObject("SELECT provider_task_id FROM task_step WHERE id=?", String.class, step.value()));
    }

    @Test void foreignMissingAndDeletedProfilesCannotBeSelectedOrDeleted() {
        long owner = user(), other = user(), id = profile(owner), foreign = profile(other); var project = project(owner);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> profiles().delete(other, id)).code());
        assertTrue(assets().profile(owner, id).isPresent());
        for (long invalid : new long[] { foreign, Long.MAX_VALUE }) {
            assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                    () -> projectService.select(owner, project.id(), "PROFILE", invalid, true)).code());
        }
        profiles().delete(owner, id);
        assertThrows(BusinessException.class, () -> projectService.select(owner, project.id(), "PROFILE", id, true));
        assertTrue(projectService.selections(owner, project.id()).isEmpty());
    }

    @Test void lateSelectionWaitsForDeletionAndCannotRecreateADanglingReference() throws Exception {
        long owner = user(), id = profile(owner); var project = project(owner);
        var deleted = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var deletion = pool.submit(() -> transaction().executeWithoutResult(status -> {
                profiles().delete(owner, id); deleted.countDown(); await(release);
            }));
            assertTrue(deleted.await(5, TimeUnit.SECONDS));
            var selection = pool.submit(() -> assertThrows(BusinessException.class,
                    () -> projectService.select(owner, project.id(), "PROFILE", id, true)));
            try { assertThrows(TimeoutException.class, () -> selection.get(200, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            deletion.get(10, TimeUnit.SECONDS);
            assertEquals(ErrorCode.NOT_FOUND, selection.get(10, TimeUnit.SECONDS).code());
        }
        assertTrue(projectService.selections(owner, project.id()).isEmpty());
    }

    @Test void deletionRechecksTaskSubmittedWhileWaitingForProjectLock() throws Exception {
        long owner = user(), id = profile(owner); var project = project(owner);
        projectService.select(owner, project.id(), "PROFILE", id, true);
        var submitted = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var submit = pool.submit(() -> transaction().executeWithoutResult(status -> {
                projects.lock(project.id()).orElseThrow(); task(owner, project.id(), "CHAT", "RUNNING");
                submitted.countDown(); await(release);
            }));
            assertTrue(submitted.await(5, TimeUnit.SECONDS));
            var deletion = pool.submit(() -> assertThrows(BusinessException.class, () -> profiles().delete(owner, id)));
            try { assertThrows(TimeoutException.class, () -> deletion.get(200, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            submit.get(10, TimeUnit.SECONDS);
            assertEquals(ErrorCode.CONFLICT, deletion.get(10, TimeUnit.SECONDS).code());
        }
        assertTrue(assets().profile(owner, id).isPresent());
    }

    private long profile(long owner) {
        var key = new GeneratedId(); assets().insertProfile(key, owner, "PERSON", "可删除资料", null, "真实外貌", clock.instant());
        return key.value();
    }
    private void binding(long project, long profile) {
        jdbc.update("INSERT INTO project_element_binding(project_id,element_id,analysis_id,element_type,action,profile_id,updated_at)"
                + " VALUES(?,'P1',1,'CHARACTER','REPLACE',?,NOW(3))", project, profile);
    }
    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS)); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
