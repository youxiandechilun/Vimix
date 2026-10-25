package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.RuleService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 规则选用与项目设置必须在同一事务内反映用户的单项选择。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectRuleSelectionMysqlTest extends ProjectConversationMysqlFixture {
    @Test void createSetupReplaceAndSetupClearKeepBothRepresentationsConsistent() {
        long owner = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "SUPERSEDED");
        var project = projectService.create(owner, setup(first.creatorId(), first.versionId()));
        assertRule(owner, project.id(), first.versionId());
        projectService.updateSetup(owner, project.id(), setup(first.creatorId(), second.versionId()));
        assertRule(owner, project.id(), second.versionId());
        projectService.updateSetup(owner, project.id(), setup(first.creatorId(), null));
        assertRule(owner, project.id(), null);
    }

    @Test void selectingOneRuleReplacesThePreviousRuleWithoutDeletingOtherMaterials() {
        long owner = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "ADOPTED");
        var project = projectService.create(owner, setup(first.creatorId(), first.versionId()));
        projectService.select(owner, project.id(), "ASSET", 1122, true);
        projectService.select(owner, project.id(), "RULE", second.versionId(), true);
        assertRule(owner, project.id(), second.versionId());
        assertTrue(projectService.selections(owner, project.id()).stream().anyMatch(s -> "ASSET".equals(s.itemType()) && s.itemId() == 1122));
        projectService.select(owner, project.id(), "RULE", first.versionId(), false);
        assertRule(owner, project.id(), second.versionId());
        projectService.select(owner, project.id(), "RULE", second.versionId(), false);
        assertRule(owner, project.id(), null);
        projectService.select(owner, project.id(), "RULE", second.versionId(), false);
        assertRule(owner, project.id(), null);
    }

    @Test void deselectingLegacySetupOnlyRuleClearsItFromAgentContextAndSkill() {
        long owner = user(); var chosen = rule(owner, "ADOPTED"); var project = project(owner);
        jdbc.update("UPDATE project SET rule_version_id=? WHERE id=?", chosen.versionId(), project.id());
        assertEquals(0, count("project_selection", project.id()));
        projectService.select(owner, project.id(), "RULE", chosen.versionId(), false);
        assertRule(owner, project.id(), null);
        var rules = mock(RuleService.class);
        var briefs = new ProjectBriefService(projectService, mock(PlanService.class), mock(CreatorService.class),
                mock(ReferenceService.class), mock(AnalysisService.class), rules, mock(AssetService.class), mock(ProfileService.class));
        assertNull(briefs.ruleSkill(owner, project.id()));
        assertNull(briefs.brief(owner, project.id()).ruleVersionId());
        assertNull(briefs.brief(owner, project.id()).rule());
        verifyNoInteractions(rules);
    }

    @Test void legacySelectionOnlyStateIsNormalizedAndCancelledWithoutFallback() {
        long owner = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "ADOPTED");
        var project = project(owner);
        projects.addSelection(project.id(), "RULE", first.versionId(), clock.instant());
        projects.addSelection(project.id(), "RULE", second.versionId(), clock.instant());
        projectService.select(owner, project.id(), "RULE", second.versionId(), false);
        assertRule(owner, project.id(), first.versionId());
        projectService.select(owner, project.id(), "RULE", first.versionId(), false);
        assertRule(owner, project.id(), null);
    }

    @Test void foreignMissingDraftAndDifferentCreatorRulesAreRejectedBeforeChangingTheChoice() {
        long owner = user(), other = user(); var first = rule(owner, "ADOPTED"); var foreign = rule(other, "ADOPTED");
        var draft = rule(owner, first.creatorId(), "DRAFT"); var differentCreator = rule(owner, "ADOPTED");
        var project = projectService.create(owner, setup(first.creatorId(), first.versionId()));
        for (long invalid : List.of(foreign.versionId(), Long.MAX_VALUE, draft.versionId(), differentCreator.versionId())) {
            assertThrows(BusinessException.class, () -> projectService.select(owner, project.id(), "RULE", invalid, true));
            assertThrows(BusinessException.class, () -> projectService.updateSetup(owner, project.id(), setup(first.creatorId(), invalid)));
            assertRule(owner, project.id(), first.versionId());
        }
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> projectService.select(other, project.id(), "RULE", first.versionId(), false)).code());
        int count = projectService.list(owner).size();
        assertThrows(BusinessException.class, () -> projectService.create(owner, setup(first.creatorId(), foreign.versionId())));
        assertEquals(count, projectService.list(owner).size());
    }

    @Test void selectionInsertFailureRollsBackTheRemovedRuleAndProjectColumn() {
        long owner = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "ADOPTED");
        var project = projectService.create(owner, setup(first.creatorId(), first.versionId()));
        var failing = mock(ProjectMapper.class, delegatesTo(projects));
        doThrow(new IllegalStateException("fixture-selection-failure")).when(failing)
                .addSelection(eq(project.id()), eq("RULE"), eq(second.versionId()), any());
        var target = proxy(new ProjectService(failing, mock(CreatorService.class), mock(ReferenceService.class), clock, generationInputs), ProjectService.class);
        assertThrows(IllegalStateException.class, () -> target.select(owner, project.id(), "RULE", second.versionId(), true));
        assertRule(owner, project.id(), first.versionId());
    }

    @Test void concurrentRuleChangesAreSerializedOnTheProjectAndLeaveExactlyOneChoice() throws Exception {
        long owner = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "ADOPTED");
        var project = projectService.create(owner, setup(first.creatorId(), null));
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var firstWrite = pool.submit(() -> transaction().executeWithoutResult(s -> {
                projects.lock(project.id()).orElseThrow(); locked.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                projectService.select(owner, project.id(), "RULE", first.versionId(), true);
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var secondWrite = pool.submit(() -> { started.countDown(); projectService.select(owner, project.id(), "RULE", second.versionId(), true); });
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> secondWrite.get(200, TimeUnit.MILLISECONDS));
            } finally { release.countDown(); }
            firstWrite.get(10, TimeUnit.SECONDS); secondWrite.get(10, TimeUnit.SECONDS);
        }
        assertRule(owner, project.id(), second.versionId());
    }

    @Test void analysisChoiceRequiresOwnershipAndTheCurrentCreatorWhileKeepingTheExactVersion() {
        long owner = user(), other = user(); var chosen = rule(owner, "ADOPTED"); var different = rule(owner, "ADOPTED");
        var foreign = rule(other, "ADOPTED");
        var project = projectService.create(owner, setup(chosen.creatorId(), null));
        long valid = analysis(owner, chosen.creatorId()), wrongCreator = analysis(owner, different.creatorId());
        long wrongOwner = analysis(other, foreign.creatorId()), unassigned = analysis(owner, null);
        projectService.select(owner, project.id(), "ANALYSIS", valid, true);
        for (long invalid : List.of(wrongCreator, wrongOwner, unassigned, Long.MAX_VALUE)) {
            assertThrows(BusinessException.class, () -> projectService.select(owner, project.id(), "ANALYSIS", invalid, true));
        }
        var selections = projectService.selections(owner, project.id());
        assertEquals(1, selections.size()); assertEquals("ANALYSIS", selections.getFirst().itemType());
        assertEquals(valid, selections.getFirst().itemId());
    }

    @Test void cancellingAnAnalysisCanCleanUpDeletedOrPreviouslyInvalidEntries() {
        long owner = user(); var project = project(owner); long version = analysis(owner, null);
        projectService.select(owner, project.id(), "ANALYSIS", version, true);
        jdbc.update("DELETE FROM video_analysis WHERE id=?", version);
        projectService.select(owner, project.id(), "ANALYSIS", version, false);
        projects.addSelection(project.id(), "ANALYSIS", Long.MAX_VALUE, clock.instant());
        projectService.select(owner, project.id(), "ANALYSIS", Long.MAX_VALUE, false);
        assertTrue(projectService.selections(owner, project.id()).isEmpty());
    }

    @Test void changingOrClearingThePrimaryReferenceKeepsOnlyItsSelectionInSyncAndPreservesAdditionalReferences() {
        long owner = user(); long first = reference(owner, null), next = reference(owner, null), additional = reference(owner, null);
        var project = projectService.create(owner, referenceSetup(first));
        assertEquals(List.of(first), referenceIds(owner, project.id()));
        projectService.select(owner, project.id(), "REFERENCE", additional, true);
        projectService.updateSetup(owner, project.id(), referenceSetup(next));
        assertEquals(next, projectService.get(owner, project.id()).referenceVideoId());
        assertEquals(java.util.Set.of(next, additional), new java.util.HashSet<>(referenceIds(owner, project.id())));
        // 重复设置也修正早期仅保存在主参考列、没有选择行的状态。
        projects.removeSelection(project.id(), "REFERENCE", next);
        projectService.updateSetup(owner, project.id(), referenceSetup(next));
        assertEquals(java.util.Set.of(next, additional), new java.util.HashSet<>(referenceIds(owner, project.id())));
        projectService.updateSetup(owner, project.id(), referenceSetup(null));
        assertNull(projectService.get(owner, project.id()).referenceVideoId());
        assertEquals(List.of(additional), referenceIds(owner, project.id()));
    }

    @Test void cancellingPrimaryReferenceRemovesItFromAgentBriefInsteadOfOnlyHidingItsChip() {
        long owner = user(); long reference = reference(owner, null);
        var project = projectService.create(owner, referenceSetup(reference));
        projectService.select(owner, project.id(), "REFERENCE", reference, false);
        assertNull(projectService.get(owner, project.id()).referenceVideoId());
        assertTrue(projectService.selections(owner, project.id()).isEmpty());
        var references = mock(ReferenceService.class);
        var briefs = new ProjectBriefService(projectService, mock(PlanService.class), mock(CreatorService.class), references,
                mock(AnalysisService.class), mock(RuleService.class), mock(AssetService.class), mock(ProfileService.class));
        var brief = briefs.brief(owner, project.id());
        assertNull(brief.referenceId()); assertNull(brief.reference()); assertTrue(brief.otherReferences().isEmpty());
        verifyNoInteractions(references);
    }

    @Test void staleCancellationOfOldReferenceCannotClearNewPrimaryAndLegacyMainOnlyCanBeRemoved() {
        long owner = user(); long first = reference(owner, null), second = reference(owner, null);
        var project = projectService.create(owner, referenceSetup(first));
        projectService.updateSetup(owner, project.id(), referenceSetup(second));
        projectService.select(owner, project.id(), "REFERENCE", first, false);
        assertEquals(second, projectService.get(owner, project.id()).referenceVideoId());
        assertEquals(List.of(second), referenceIds(owner, project.id()));
        projects.removeSelection(project.id(), "REFERENCE", second);
        projectService.select(owner, project.id(), "REFERENCE", second, false);
        assertNull(projectService.get(owner, project.id()).referenceVideoId());
        assertTrue(referenceIds(owner, project.id()).isEmpty());
    }

    @Test void primaryReferenceColumnFailureRollsBackTheRemovedSelection() {
        long owner = user(); long reference = reference(owner, null);
        var project = projectService.create(owner, referenceSetup(reference));
        var failing = mock(ProjectMapper.class, delegatesTo(projects));
        doThrow(new IllegalStateException("fixture-reference-failure")).when(failing)
                .updateReferenceSelection(eq(project.id()), isNull(), any());
        var target = proxy(new ProjectService(failing, mock(CreatorService.class), mock(ReferenceService.class), clock, generationInputs), ProjectService.class);
        assertThrows(IllegalStateException.class, () -> target.select(owner, project.id(), "REFERENCE", reference, false));
        assertEquals(reference, projectService.get(owner, project.id()).referenceVideoId());
        assertEquals(List.of(reference), referenceIds(owner, project.id()));
    }

    private ProjectService.Setup setup(Long creator, Long rule) {
        return new ProjectService.Setup(creator, ProjectService.Mode.SAME_STYLE, ProjectService.ReplaceMode.NONE,
                "规则选用测试", null, rule);
    }

    private ProjectService.Setup referenceSetup(Long reference) {
        return new ProjectService.Setup(null, ProjectService.Mode.REFERENCE, ProjectService.ReplaceMode.NONE,
                "主参考选用测试", reference, null);
    }

    private List<Long> referenceIds(long owner, long project) {
        return projectService.selections(owner, project).stream().filter(s -> "REFERENCE".equals(s.itemType()))
                .map(com.vimix.workbench.model.WorkbenchRows.SelectionRow::itemId).toList();
    }

    private void assertRule(long owner, long project, Long expected) {
        ProjectRow current = projectService.get(owner, project); assertEquals(expected, current.ruleVersionId());
        var selected = projectService.selections(owner, project).stream().filter(s -> "RULE".equals(s.itemType())).toList();
        assertEquals(expected == null ? 0 : 1, selected.size());
        if (expected != null) assertEquals(expected.longValue(), selected.getFirst().itemId());
    }
}
