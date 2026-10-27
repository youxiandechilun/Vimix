package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 用私有数据库验证管理列表的边界和名称更新的事务隔离。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectManagementMysqlTest extends ProjectConversationMysqlFixture {
    @Test void searchesAndPagesBeyondSidebarLimitAndSeparatesUsersAndArchives() {
        long owner = user(), other = user();
        var original = studioProject(owner);
        jdbc.update("UPDATE project SET title='百分号%原项目', updated_at='2025-01-01 00:00:00' WHERE id=?", original.id());
        var archived = studioProject(owner); projectService.rename(owner, archived.id(), "已归档百分号%项目");
        service.archive(owner, archived.id(), true);
        var foreign = studioProject(other); projectService.rename(other, foreign.id(), "百分号%他人项目");
        var rows = java.util.stream.IntStream.range(0, 205).mapToObj(i -> new Object[] { owner, "管理项目" + i }).toList();
        jdbc.batchUpdate("INSERT INTO project(user_id,mode,title,status,created_at,updated_at,workspace)"
                + " VALUES (?,'SAME_STYLE',?,'DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),'STUDIO')", rows);

        assertTrue(projectService.list(owner).isEmpty());
        assertEquals(200, projectService.list(owner,ProjectService.Workspace.STUDIO).size());
        var last = projectService.manage(owner, false, null, 3, 100);
        assertEquals(206, last.total()); assertEquals(6, last.list().size());
        assertTrue(last.list().stream().anyMatch(p -> p.id() == original.id()));
        assertEquals(1, projectService.manage(owner, false, "%", 1, 20).total());
        var archivedSearch = projectService.manage(owner, true, "百分号%", 1, 20);
        assertEquals(1, archivedSearch.total()); assertEquals(archived.id(), archivedSearch.list().getFirst().id());
        assertEquals(0, projectService.manage(other, true, null, 1, 20).total());
        assertEquals(100, projectService.manage(owner, false, null, 1, 1000).pageSize());
        assertTrue(projectService.manage(owner, false, null, Integer.MAX_VALUE, 100).list().isEmpty());
    }

    private com.vimix.workbench.model.WorkbenchRows.ProjectRow studioProject(long owner) {
        return projectService.create(owner,new ProjectService.Setup(null,ProjectService.Mode.SAME_STYLE,
                ProjectService.ReplaceMode.NONE,"创作空间测试",null,null,ProjectService.Workspace.STUDIO));
    }

    @Test void renameChecksOwnershipAndInputAndPreservesProjectRelations() {
        long owner = user(), other = user(); var source = project(owner);
        projects.updateDraft(owner, source.id(), "保留草稿");
        projects.addSelection(source.id(), "ASSET", 123, clock.instant());
        long msg = message(source.id(), "TEXT", "会话原文", null);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> projectService.rename(other, source.id(), "越权更名")).code());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> projectService.rename(owner, source.id(), "  ")).code());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> projectService.rename(owner, source.id(), "文".repeat(101))).code());
        var renamed = projectService.rename(owner, source.id(), "  新项目名称  ");
        assertEquals("新项目名称", renamed.title()); assertEquals("保留草稿", renamed.draftText());
        assertEquals(source.mode(), renamed.mode()); assertEquals(source.creatorId(), renamed.creatorId());
        assertEquals(source.referenceVideoId(), renamed.referenceVideoId()); assertEquals(source.ruleVersionId(), renamed.ruleVersionId());
        assertEquals(123, projects.selections(source.id()).getFirst().itemId());
        assertEquals("会话原文", projects.message(msg).orElseThrow().content());
        assertEquals(renamed, projectService.rename(owner, source.id(), "新项目名称"));
    }

    @Test void renameWaitsForConcurrentProjectEditAndKeepsCommittedDraft() throws Exception {
        long owner = user(); var source = project(owner);
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var edit = executor.submit(() -> transaction().executeWithoutResult(status -> {
                projects.lock(source.id()).orElseThrow();
                locked.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                projects.updateDraft(owner, source.id(), "并发保存的草稿");
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var rename = executor.submit(() -> projectService.rename(owner, source.id(), "更名"));
            try { assertThrows(TimeoutException.class, () -> rename.get(200, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            edit.get(10, TimeUnit.SECONDS);
            var renamed = rename.get(10, TimeUnit.SECONDS);
            assertEquals("更名", renamed.title()); assertEquals("并发保存的草稿", renamed.draftText());
        } finally { release.countDown(); }
    }
}
