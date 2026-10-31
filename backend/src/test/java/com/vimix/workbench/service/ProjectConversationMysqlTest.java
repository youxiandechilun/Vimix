package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.model.WorkbenchRows.ElementBindingRow;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper.ElementRow;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectConversationMysqlTest extends ProjectConversationMysqlFixture {
    @Test void archiveIsIdempotentAndOnlyHidesTheChatWithoutTouchingTasksOrDrafts() {
        long owner = user(); var source = project(owner);
        projects.updateDraft(owner, source.id(), "未发送的草稿");
        long active = task(owner, source.id(), "GENERATE", "RUNNING");
        var first = service.archive(owner, source.id(), true);
        var again = service.archive(owner, source.id(), true);
        assertTrue(first.archived()); assertEquals(first, again);
        assertTrue(projectService.list(owner).isEmpty());
        var current = projectService.get(owner, source.id());
        assertEquals(source.updatedAt(), current.updatedAt()); assertEquals("未发送的草稿", current.draftText());
        assertEquals("RUNNING", tasks.find(active).orElseThrow().status());
        var restored = service.archive(owner, source.id(), false);
        assertFalse(restored.archived()); assertNull(restored.archivedAt());
        assertEquals(restored, service.archive(owner, source.id(), false));
        assertEquals(List.of(source.id()), projectService.list(owner).stream().map(p -> p.id()).toList());
        assertTrue(projectService.get(owner, source.id()).updatedAt().compareTo(source.updatedAt()) >= 0);
        var restoredAt = projectService.get(owner, source.id()).updatedAt();
        service.archive(owner, source.id(), false);
        assertEquals(restoredAt, projectService.get(owner, source.id()).updatedAt());
    }

    @Test void restoringAnOldArchivedChatBringsItIntoTheTwoHundredSidebarRows() {
        long owner = user(); var source = project(owner);
        jdbc.update("UPDATE project SET updated_at='2026-01-01 00:00:00.000' WHERE id=?", source.id());
        service.archive(owner, source.id(), true);
        var rows = java.util.stream.IntStream.range(0, 201).mapToObj(i -> new Object[] { owner }).toList();
        jdbc.batchUpdate("INSERT INTO project(user_id,mode,title,status,created_at,updated_at)"
                + " VALUES (?,'SAME_STYLE','较新聊天','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", rows);
        assertEquals(200, projectService.list(owner).size());
        service.archive(owner, source.id(), false);
        assertTrue(projectService.list(owner).stream().anyMatch(p -> p.id() == source.id()));
        var restoredAt = projectService.get(owner, source.id()).updatedAt();
        assertTrue(restoredAt.isAfter(java.time.Instant.parse("2026-01-01T00:00:00Z")));
        service.archive(owner, source.id(), false);
        assertEquals(restoredAt, projectService.get(owner, source.id()).updatedAt());
    }

    @Test void archivedListPaginatesWithSameOwnershipFilterAndStableOrder() {
        long owner = user(), other = user();
        var first = project(owner); var second = project(owner); var foreign = project(other);
        service.archive(owner, first.id(), true); service.archive(owner, second.id(), true); service.archive(other, foreign.id(), true);
        jdbc.update("UPDATE project_archive SET archived_at='2026-10-01 00:00:00.000' WHERE user_id=?", owner);
        var page = service.archived(owner, 1, 1); var next = service.archived(owner, 2, 1);
        assertEquals(2, page.total()); assertEquals(1, page.page()); assertEquals(1, page.pageSize());
        assertEquals(second.id(), page.list().getFirst().id()); assertEquals(first.id(), next.list().getFirst().id());
        assertEquals(owner, projects.find(owner, page.list().getFirst().id()).orElseThrow().userId());
        assertEquals(100, service.archived(owner, 1, 10000).pageSize());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> service.archived(owner, Integer.MAX_VALUE, 100)).code());
    }

    @Test void foreignChatCannotBeArchivedRestoredOrForkedAndRequestsRollBack() {
        long owner = user(), other = user(); var source = project(owner);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> service.archive(other, source.id(), true)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> service.archive(other, source.id(), false)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> service.fork(other, source.id(), key())).code());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=?", Integer.class, other));
        assertEquals(0, service.archived(owner, 1, 20).total());
    }

    @Test void forkCopiesIndependentPlansMessagesSelectionsAndElementsWithoutExecutionOrFees() {
        long owner = user(); var source = project(owner);
        jdbc.update("UPDATE project SET creator_id=45,mode='REFERENCE',replace_mode='BOTH',reference_video_id=46,rule_version_id=47,"
                + "draft_text='原地保留未发送内容',text_model_id=48,reasoning_effort='high' WHERE id=?", source.id());
        projects.addSelection(source.id(), "PROFILE", 99, clock.instant()); projects.addSelection(source.id(), "ASSET", 501, clock.instant());
        jdbc.update("INSERT INTO project_element_binding(project_id,element_id,analysis_id,element_type,action,asset_id,profile_id,text_value,updated_at)"
                + " VALUES (?,'e1',111,'PERSON','REPLACE',501,99,'替换说明',UTC_TIMESTAMP(3))", source.id());
        long oldPlan = plan(source.id(), 1), latestPlan = plan(source.id(), 2);
        plans.confirm(oldPlan, clock.instant()); plans.confirm(latestPlan, clock.instant());
        message(source.id(), "TEXT", "已发送并保存的回复", null);
        message(source.id(), "PLAN", "第一版", json.writeValueAsString(new ChatService.PlanCard(oldPlan)));
        message(source.id(), "PLAN", "第二版", json.writeValueAsString(new ChatService.PlanCard(latestPlan)));
        long taskId = task(owner, source.id(), "GENERATE", "RUNNING");
        message(source.id(), "TASK", "生成中", "{\"taskId\":" + taskId + "}");
        jdbc.update("INSERT INTO repeat_config(project_id,enabled,plan_version_id,max_micro,updated_at) VALUES (?,1,?,1000,UTC_TIMESTAMP(3))",
                source.id(), latestPlan);
        jdbc.update("INSERT INTO candidate(user_id,project_id,task_id,kind,title,status,generated_at,expires_at)"
                + " VALUES (?,?,?,'IMAGE','原候选','AVAILABLE',UTC_TIMESTAMP(3),DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 HOUR))", owner, source.id(), taskId);
        service.archive(owner, source.id(), true);
        var target = service.fork(owner, source.id(), key());
        assertNotEquals(source.id(), target.id()); assertEquals(owner, target.userId()); assertNull(target.draftText());
        assertEquals("REFERENCE", target.mode()); assertEquals("BOTH", target.replaceMode()); assertEquals(45L, target.creatorId());
        assertEquals(46L, target.referenceVideoId()); assertEquals(47L, target.ruleVersionId());
        assertEquals(48L, target.textModelId()); assertEquals("high", target.reasoningEffort()); assertEquals("PLAN_READY", target.status());
        assertEquals("原地保留未发送内容", projectService.get(owner, source.id()).draftText());
        assertEquals(2, count("project_selection", target.id())); assertEquals(1, count("project_element_binding", target.id()));
        var copiedPlans = plans.versions(target.id()); assertEquals(2, copiedPlans.size());
        assertEquals("DRAFT", copiedPlans.getFirst().status()); assertNull(copiedPlans.getFirst().confirmedAt());
        assertEquals("SUPERSEDED", copiedPlans.getLast().status());
        assertTrue(copiedPlans.stream().noneMatch(p -> p.id() == oldPlan || p.id() == latestPlan));
        for (var copied : copiedPlans) {
            var shots = plans.shots(copied.id()); assertEquals(1, shots.size());
            assertEquals("00:00-00:03", shots.getFirst().sourceRange());
            assertEquals(501, plans.shotAssets(List.of(shots.getFirst().id())).getFirst().assetId());
        }
        var messages = conversations.messagesToFork(target.id(), 0); assertEquals(4, messages.size());
        assertEquals("已发送并保存的回复", messages.getFirst().content());
        for (var message : messages) {
            assertNull(message.clientMessageId());
            if ("PLAN".equals(message.kind())) {
                long id = json.readValue(message.payloadJson(), ChatService.PlanCard.class).planVersionId();
                assertEquals(target.id(), plans.find(id).orElseThrow().projectId());
            }
        }
        assertEquals("NOTICE", messages.getLast().kind()); assertNull(messages.getLast().payloadJson());
        assertEquals("DONE", messages.getLast().status());
        assertEquals(0, count("business_task", target.id())); assertEquals(0, count("candidate", target.id()));
        assertEquals(0, count("repeat_config", target.id())); assertEquals(0, count("billing_authorization", target.id()));
        assertEquals(0, count("project_archive", target.id())); assertEquals("RUNNING", tasks.find(taskId).orElseThrow().status());
    }

    @Test void forkRequestReplaysTheSameTargetAndRejectsChangedSourceOrInvalidUuid() {
        long owner = user(); var source = project(owner); var other = project(owner); String key = key();
        var first = service.fork(owner, source.id(), key);
        assertEquals(first.id(), service.fork(owner, source.id(), key.toUpperCase()).id());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> service.fork(owner, other.id(), key)).code());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class, () -> service.fork(owner, source.id(), "1-1-1-1-1")).code());
        assertEquals(3, projectService.list(owner).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=?", Integer.class, owner));
    }

    @Test void forkPreservesEachUserMessagesOwnAttachmentSnapshotWithoutCopyingPendingInputs() {
        long owner=user(); var source=project(owner); var now=clock.instant();
        String first="{\"attachments\":[{\"id\":501,\"name\":\"截图.png\",\"assetType\":\"IMAGE\"}]}";
        String second="{\"attachments\":[{\"id\":502,\"name\":\"剧本.md\",\"assetType\":\"TEXT\"}]}";
        projects.insertMessage(new GeneratedId(),source.id(),"USER","TEXT","看截图",first,"first-file","DONE",now);
        projects.insertMessage(new GeneratedId(),source.id(),"USER","TEXT","",second,"second-file","DONE",now);
        projects.updateDraft(owner,source.id(),"还没有发送的附件说明");
        var target=service.fork(owner,source.id(),key());
        var copied=conversations.messagesToFork(target.id(),0);
        assertEquals(2,copied.size());
        assertEquals(json.readTree(first),json.readTree(copied.getFirst().payloadJson()));
        assertEquals(json.readTree(second),json.readTree(copied.getLast().payloadJson()));
        assertEquals(List.of("看截图",""),copied.stream().map(row->row.content()).toList());
        assertTrue(copied.stream().allMatch(row->"USER".equals(row.role()) && row.clientMessageId()==null));
        assertNull(target.draftText());
        assertEquals(conversations.messagesToFork(source.id(),0).stream().map(row->row.payloadJson()).toList(),
                copied.stream().map(row->row.payloadJson()).toList());
        assertEquals(0,count("business_task",target.id()));
        assertEquals(0,count("billing_authorization",target.id()));
    }

    @Test void forkKeepsPublicProcessAsHistoryWithoutCopyingOrStartingItsTask() {
        long owner=user();var source=project(owner);
        String process="{\"chatProcess\":{\"activities\":[{\"id\":\"phase-1\",\"label\":\"正在生成回复…\",\"status\":\"DONE\",\"elapsedMs\":500}],\"draft\":null}}";
        projects.insertMessage(new GeneratedId(),source.id(),"AGENT","TEXT","公开回复",process,null,"DONE",clock.instant());
        var target=service.fork(owner,source.id(),key());
        var copied=conversations.messagesToFork(target.id(),0);
        assertEquals(1,copied.size());
        assertEquals(json.readTree(process),json.readTree(copied.getFirst().payloadJson()));
        assertEquals("公开回复",copied.getFirst().content());
        assertEquals(0,count("business_task",target.id()));
        assertEquals(0,count("billing_authorization",target.id()));
    }

    @Test void forkCopiesCreationCanvasSettingsWithNullAnalysisVersion() {
        long owner = user(); var source = project(owner);
        assertEquals(1, elementBindings.upsert(new ElementBindingRow(source.id(), "CB1", null, "PLOT", "REPLACE", null,
                null, "安静的旅行故事", null), clock.instant()));
        assertNull(elementBindings.list(source.id()).getFirst().analysisId());
        var target = service.fork(owner, source.id(), key());
        assertEquals(1, count("project_element_binding", target.id()));
        var copied = elementBindings.list(target.id()).getFirst();
        assertNull(copied.analysisId()); assertEquals("安静的旅行故事", copied.textValue());
    }

    @Test void forkKeepsMultipleCharactersScenesAndUnscopedElementsWithIndependentPlanAndShotIdentity() {
        long owner = user(); var source = project(owner);
        long oldPlan = plan(source.id(), 1), latestPlan = plan(source.id(), 2);
        var secondShot = new GeneratedId();
        plans.insertShot(secondShot, new ShotRow(0, latestPlan, 2, 3000, "两人到达室外场景", null, null, null,
                "IMAGE_TO_VIDEO", "室外场景人物参考", null, false));
        var elements = mapper(ProjectCanvasElementMapper.class);
        var now = clock.instant();
        elements.upsert(new ElementRow(source.id(), "character-a", "CHARACTER", "人物甲", "男主身份",
                "[501]", latestPlan, "[1,2]", "MODEL", now, now), now);
        elements.upsert(new ElementRow(source.id(), "character-b", "CHARACTER", "人物乙", "主视与侧视属于同一人",
                "[502,503]", latestPlan, "[2]", "MODEL", now, now), now);
        elements.upsert(new ElementRow(source.id(), "scene-a", "SCENE", "室内场景", "旧版本场景关系保留",
                "[501]", oldPlan, "[1]", "USER", now, now), now);
        elements.upsert(new ElementRow(source.id(), "scene-b", "SCENE", "室外场景", "无独立场景图",
                "[]", latestPlan, "[2]", "USER", now, now), now);
        elements.upsert(new ElementRow(source.id(), "plot-global", "PLOT", "整体要求", "不假定出现在全部镜头",
                "[]", null, "[]", "USER", now, now), now);
        elementBindings.upsert(new ElementBindingRow(source.id(), "character-a", null, "CHARACTER",
                "REPLACE", 501L, null, "沿用人物素材", null), now);
        String requestKey = key(); var target = service.fork(owner, source.id(), requestKey);
        assertEquals(target.id(), service.fork(owner, source.id(), requestKey).id());
        assertEquals(5, count("project_canvas_element", target.id()));
        var copied = elements.list(target.id()).stream().collect(java.util.stream.Collectors.toMap(ElementRow::elementId, e -> e));
        var targetPlans = plans.allVersions(target.id()).stream().collect(java.util.stream.Collectors.toMap(p -> p.versionNo(), p -> p.id()));
        assertEquals(targetPlans.get(2), copied.get("character-a").planVersionId());
        assertEquals(targetPlans.get(2), copied.get("character-b").planVersionId());
        assertEquals(targetPlans.get(1), copied.get("scene-a").planVersionId());
        assertEquals(targetPlans.get(2), copied.get("scene-b").planVersionId());
        assertNull(copied.get("plot-global").planVersionId());
        assertArrayEquals(new Integer[] {1,2}, json.readValue(copied.get("character-a").shotNosJson(), Integer[].class));
        assertArrayEquals(new Integer[] {2}, json.readValue(copied.get("character-b").shotNosJson(), Integer[].class));
        assertArrayEquals(new Long[] {502L,503L}, json.readValue(copied.get("character-b").assetIdsJson(), Long[].class));
        assertEquals("USER", copied.get("scene-a").author()); assertEquals("MODEL", copied.get("character-a").author());
        var targetSecondShot = plans.shots(targetPlans.get(2)).stream().filter(s -> s.shotNo() == 2).findFirst().orElseThrow();
        assertNotEquals(secondShot.value(), targetSecondShot.id());
        var binding = elementBindings.list(target.id()).getFirst();
        assertEquals("character-a", binding.elementId()); assertEquals(501L, binding.assetId());
        assertEquals(0, count("business_task", target.id())); assertEquals(0, count("billing_authorization", target.id()));
        jdbc.update("UPDATE project_canvas_element SET name='分叉女主修改',asset_ids_json='[504]' WHERE project_id=? AND element_id='character-b'", target.id());
        var original = elements.list(source.id()).stream().filter(e -> e.elementId().equals("character-b")).findFirst().orElseThrow();
        assertEquals("人物乙", original.name()); assertEquals(latestPlan, original.planVersionId());
        assertArrayEquals(new Long[] {502L,503L}, json.readValue(original.assetIdsJson(), Long[].class));
        projectService.delete(owner, source.id());
        assertEquals(0, count("project_canvas_element", source.id())); assertEquals(5, count("project_canvas_element", target.id()));
        assertEquals(2, plans.shots(targetPlans.get(2)).size());
    }

    @Test void forkRejectsForeignCanvasPlanLinksAndRollsBackInsteadOfDroppingElements() {
        long owner = user(), other = user(); var source = project(owner); var foreign = project(other);
        long foreignPlan = plan(foreign.id(), 1);
        var elements = mapper(ProjectCanvasElementMapper.class); var now = clock.instant();
        elements.upsert(new ElementRow(source.id(), "character-invalid", "CHARACTER", "错误版本关系", "仍保留原资料",
                "[]", foreignPlan, "[1]", "MODEL", now, now), now);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.fork(owner, source.id(), key())).code());
        assertEquals(1, projectService.list(owner).size()); assertEquals(1, count("project_canvas_element", source.id()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=?", Integer.class, owner));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM project_canvas_element c JOIN project p ON p.id=c.project_id WHERE p.user_id=?", Integer.class, owner));
    }

    @ParameterizedTest @ValueSource(strings = { "QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN" })
    void activeChatCannotBeForkedAndNoPartialCopyRemains(String status) {
        long owner = user(); var source = project(owner); task(owner, source.id(), "CHAT", status);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> service.fork(owner, source.id(), key())).code());
        assertEquals(1, projectService.list(owner).size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=?", Integer.class, owner));
    }

    @Test void unfinishedTextWithoutTaskAlsoCannotBeCopiedAsACompletedReply() {
        long owner = user(); var source = project(owner); long id = message(source.id(), "TEXT", "半轮", null);
        projects.updateMessage(id, "半轮", "RUNNING", null);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> service.fork(owner, source.id(), key())).code());
    }

    @ParameterizedTest @ValueSource(strings = { "not json", "{\"planVersionId\":99999999}", "{\"planVersionId\":18446744073709551617}" })
    void brokenPlanCardsRollBackNewProjectPlansAndRequest(String payload) {
        long owner = user(); var source = project(owner); plan(source.id(), 1); message(source.id(), "PLAN", "坏消息", payload);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> service.fork(owner, source.id(), key())).code());
        assertEquals(1, projectService.list(owner).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM plan_version WHERE project_id IN (SELECT id FROM project WHERE user_id=?)", Integer.class, owner));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=?", Integer.class, owner));
    }

    @Test void messageHistoryOverOnePageSurvivesSourceDeletionAndDoesNotSharePlanRows() {
        long owner = user(); var source = project(owner); long sourcePlan = plan(source.id(), 1);
        for (int i = 0; i < 205; i++) message(source.id(), "TEXT", "历史" + i, null);
        message(source.id(), "PLAN", "方案", json.writeValueAsString(new ChatService.PlanCard(sourcePlan)));
        var target = service.fork(owner, source.id(), key());
        projectService.delete(owner, source.id());
        assertEquals(206, count("project_message", target.id()));
        assertEquals(1, count("plan_version", target.id()));
        assertEquals(1, plans.shots(plans.latest(target.id()).orElseThrow().id()).size());
        assertTrue(plans.find(sourcePlan).isEmpty());
    }
}
