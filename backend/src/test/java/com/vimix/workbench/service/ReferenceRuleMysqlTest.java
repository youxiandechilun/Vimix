package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.RuleService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 独立视频规则的真实 MySQL 来源、采用与工作台快照；只使用随机私有测试库。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReferenceRuleMysqlTest extends ProjectConversationMysqlFixture {
    private AnalysisMapper analyses;
    private RuleService rules;
    private CreatorService ruleCreators;
    private final CreatorRuleBody body = new CreatorRuleBody("身份反差切入", "承诺、展示与回收", "人物中景与道具特写",
            "角色、道具与情境", "单视频观察", "尚无跨视频验证", "使用自己的经历与素材", "核对证据与资源条件", "STABLE");

    @BeforeAll void referenceRuleServices() {
        analyses = mapper(AnalysisMapper.class);
        ruleCreators = mock(CreatorService.class);
        rules = proxy(new RuleService(analyses, ruleCreators, json, clock), RuleService.class);
    }

    @Test void independentSourceStaysCreatorlessAndRequiresAdoptionBeforeWorkbenchUse() {
        long owner = user();
        long sample = analysis(owner, null);
        long video = analyses.find(owner, sample).orElseThrow().referenceVideoId();
        long creatorCount = jdbc.queryForObject("SELECT COUNT(*) FROM creator WHERE user_id=?", Long.class, owner);

        var draft = rules.saveReferenceVersion(owner, video, "关系反差规则", body, List.of(sample), "AGENT", false);
        var saved = rules.get(owner, draft.ruleId());
        assertNull(saved.rule().creatorId());
        assertEquals(Long.valueOf(video), saved.rule().referenceVideoId());
        assertNull(saved.current());
        assertEquals("DRAFT", draft.status());
        assertEquals("PRELIMINARY", rules.body(draft).confidence());
        assertEquals(1, draft.sampleCount());
        assertEquals(List.of(sample), rules.samples(draft.id()));
        assertEquals(1, rules.byReference(owner, video).size());
        assertEquals(creatorCount, jdbc.queryForObject("SELECT COUNT(*) FROM creator WHERE user_id=?", Long.class, owner));
        assertThrows(BusinessException.class, () -> projectService.create(owner, referenceSetup(video, draft.id())));

        var adopted = rules.adopt(owner, draft.id());
        assertEquals("ADOPTED", adopted.status());
        assertEquals(adopted.id(), rules.get(owner, draft.ruleId()).current().id());
        var skill = rules.skill(owner, adopted);
        assertTrue(skill.name().startsWith("reference-" + video + "-"));
        assertTrue(skill.source().startsWith("---\nname: " + skill.name() + "\ndescription: \""));
        assertTrue(skill.source().contains("单视频样本，初步"));
        assertTrue(skill.source().contains("身份反差切入"));

        var project = projectService.create(owner, referenceSetup(video, adopted.id()));
        assertNull(project.creatorId());
        assertEquals(Long.valueOf(adopted.id()), project.ruleVersionId());
        assertTrue(projectService.selections(owner, project.id()).stream()
                .anyMatch(selection -> "RULE".equals(selection.itemType()) && selection.itemId() == adopted.id()));
        assertEquals(skill, briefs().ruleSkill(owner, project.id()));
        verifyNoInteractions(ruleCreators);
    }

    @Test void foreignVideoOrAnalysisAndAnotherOwnVideosAnalysisAreRejectedWithoutCreatingRules() {
        long owner = user(), other = user();
        long sample = analysis(owner, null), different = analysis(owner, null), foreign = analysis(other, null);
        long video = analyses.find(owner, sample).orElseThrow().referenceVideoId();
        long foreignVideo = analyses.find(other, foreign).orElseThrow().referenceVideoId();

        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> rules.saveReferenceVersion(owner, foreignVideo, "越权来源", body, List.of(foreign), "AGENT", false)).code());
        for (long invalid : List.of(different, foreign, Long.MAX_VALUE)) {
            assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                    () -> rules.saveReferenceVersion(owner, video, "错误样本", body, List.of(invalid), "AGENT", false)).code());
        }
        assertTrue(rules.all(owner).isEmpty(), "样本校验失败应回滚此前插入的规则行");
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> rules.byReference(other, video)).code());

        var draft = rules.saveReferenceVersion(owner, video, "有效规则", body, List.of(sample), "AGENT", false);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> rules.version(other, draft.id())).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> rules.adopt(other, draft.id())).code());
        assertEquals("DRAFT", rules.version(owner, draft.id()).status());
    }

    @Test void initialReferenceRuleNeedsExactlyOneActualAnalysisVersion() {
        long owner = user(), sample = analysis(owner, null);
        long video = analyses.find(owner, sample).orElseThrow().referenceVideoId();
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> rules.saveReferenceVersion(owner, video, "缺失样本", body, null, "AGENT", false)).code());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> rules.saveReferenceVersion(owner, video, "空样本", body, List.of(), "AGENT", false)).code());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> rules.saveReferenceVersion(owner, video, "重复样本", body, List.of(sample, sample), "AGENT", false)).code());
        assertTrue(rules.byReference(owner, video).isEmpty());
    }

    @Test void editsKeepTheSourceAndExistingProjectsKeepTheirExactAdoptedSkillSnapshot() {
        long owner = user(), other = user(), sample = analysis(owner, null), unrelated = analysis(owner, null);
        long video = analyses.find(owner, sample).orElseThrow().referenceVideoId();
        var draft = rules.saveReferenceVersion(owner, video, "初版规则", body, List.of(sample), "AGENT", false);
        var original = rules.adopt(owner, draft.id());
        var originalSkill = rules.skill(owner, original);
        var project = projectService.create(owner, referenceSetup(video, original.id()));

        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> rules.saveVersionForRule(other, draft.ruleId(), body, List.of(sample))).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> rules.saveVersionForRule(owner, draft.ruleId(), body, List.of(unrelated))).code());
        rules.rename(owner, draft.ruleId(), "手动修正规则");
        var edited = rules.saveVersionForRule(owner, draft.ruleId(), body, List.of(sample));
        assertEquals(2, edited.versionNo());
        assertEquals("ADOPTED", edited.status());
        assertEquals("PRELIMINARY", rules.body(edited).confidence());
        assertEquals("SUPERSEDED", rules.version(owner, original.id()).status());
        assertEquals(original.bodyJson(), rules.version(owner, original.id()).bodyJson());
        assertEquals(original.skillMarkdown(), rules.version(owner, original.id()).skillMarkdown());
        assertEquals(originalSkill, briefs().ruleSkill(owner, project.id()));
        assertEquals(Long.valueOf(original.id()), projectService.get(owner, project.id()).ruleVersionId());
        assertNull(rules.get(owner, draft.ruleId()).rule().creatorId());
        assertEquals(Long.valueOf(video), rules.get(owner, draft.ruleId()).rule().referenceVideoId());
        assertTrue(rules.skill(owner, edited).source().contains("手动修正规则"));
    }

    @Test void referenceRuleNamesAreUniquePerVideoAndRenamingPreservesVersionSnapshots() {
        long owner = user(), sample = analysis(owner, null), anotherSample = analysis(owner, null);
        long video = analyses.find(owner, sample).orElseThrow().referenceVideoId();
        long anotherVideo = analyses.find(owner, anotherSample).orElseThrow().referenceVideoId();
        var first = rules.saveReferenceVersion(owner, video, "同名", body, List.of(sample), "AGENT", false);
        var second = rules.saveReferenceVersion(owner, video, "另一个名称", body, List.of(sample), "AGENT", false);
        var independent = rules.saveReferenceVersion(owner, anotherVideo, "同名", body, List.of(anotherSample), "AGENT", false);
        assertNotEquals(first.ruleId(), independent.ruleId());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> rules.rename(owner, second.ruleId(), "同名")).code());
        var renamed = rules.rename(owner, first.ruleId(), "新名");
        assertNull(renamed.rule().creatorId());
        assertEquals(Long.valueOf(video), renamed.rule().referenceVideoId());
        assertEquals(first.skillMarkdown(), rules.version(owner, first.id()).skillMarkdown());
        assertEquals(2, rules.byReference(owner, video).size());
    }

    @Test void legacySkillRegenerationAndHistoricalSamplesRemainSafeWithoutACreator() {
        long owner = user(), sample = analysis(owner, null);
        long video = analyses.find(owner, sample).orElseThrow().referenceVideoId();
        var original = rules.saveReferenceVersion(owner, video, "旧版参考规则", body, List.of(sample), "USER", false);
        // 旧版 frontmatter 不能识别时，从同一版本正文重建，不对 null creatorId 拆箱。
        jdbc.update("UPDATE creator_rule_version SET skill_markdown='旧版无 frontmatter' WHERE id=?", original.id());
        var rebuilt = rules.skill(owner, rules.version(owner, original.id()));
        assertTrue(rebuilt.name().startsWith("reference-" + video + "-"));
        assertTrue(rebuilt.source().contains("身份反差切入"));
        assertTrue(rebuilt.source().contains("单视频样本，初步"));
        assertEquals("旧版无 frontmatter", rules.version(owner, original.id()).skillMarkdown(),
                "兼容读取不得改写已保存的版本正文");

        jdbc.update("UPDATE video_analysis SET deleted_at=UTC_TIMESTAMP(3) WHERE id=?", sample);
        var edited = rules.saveVersionForRule(owner, original.ruleId(), body, List.of(sample));
        assertEquals(List.of(sample), rules.samples(edited.id()), "已选历史依据可以保留，不自动替换成最新报告");
        assertEquals("PRELIMINARY", rules.body(edited).confidence());
        assertNull(rules.get(owner, original.ruleId()).rule().creatorId());
    }

    private ProjectService.Setup referenceSetup(long video, long version) {
        return new ProjectService.Setup(null, ProjectService.Mode.REFERENCE, ProjectService.ReplaceMode.NONE,
                "独立视频规则测试", video, version);
    }

    private ProjectBriefService briefs() {
        return new ProjectBriefService(projectService, mock(PlanService.class), mock(CreatorService.class),
                mock(ReferenceService.class), mock(AnalysisService.class), rules, mock(AssetService.class), mock(ProfileService.class));
    }
}
