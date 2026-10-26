package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 保存和修改只产生可审阅的方案；画幅属于方案版本而非全局开关。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = "jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
class VideoPlanAspectRatioMysqlTest extends ProjectConversationMysqlFixture {
    @Test
    void detailedSecondBySecondPlanKeepsEveryShotWithoutStartingGeneration() {
        long userId = user();
        long projectId = project(userId).id();
        var shots = IntStream.range(0, 30).mapToObj(i -> new PlanService.ShotDraft(1000,
                "第" + i + "秒的画面", "第" + i + "秒的口播", "第" + i + "秒的字幕", "轻音乐",
                "IMAGE_TO_VIDEO", "第" + i + "秒生成提示", i + "—" + (i + 1) + "秒", List.of())).toList();
        var saved = planService.save(userId, projectId, draft("16:9", shots), "AGENT", null, false);

        assertEquals("DRAFT", saved.plan().status());
        assertNull(saved.plan().confirmedAt());
        assertEquals("16:9", saved.plan().aspectRatio());
        assertEquals(30_000, saved.totalDurationMs());
        assertEquals(30, saved.shots().size());
        for (int i = 0; i < 30; i++) {
            assertEquals(i + 1, saved.shots().get(i).shotNo());
            assertEquals("第" + i + "秒的画面", saved.shots().get(i).visual());
            assertEquals("第" + i + "秒的口播", saved.shots().get(i).copyText());
            assertEquals("第" + i + "秒的字幕", saved.shots().get(i).subtitle());
            assertEquals(i + "—" + (i + 1) + "秒", saved.shots().get(i).sourceRange());
        }
        assertEquals(0, count("business_task", projectId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM billing_authorization WHERE user_id=?", Long.class, userId));
    }

    @Test
    void editInheritsItsBasisAndNewOrientationDoesNotMutateOlderVersions() {
        long userId = user();
        long projectId = project(userId).id();
        var horizontal = planService.save(userId, projectId, draft("16:9", shots()), "AGENT", null, false);
        var edited = planService.save(userId, projectId, draft(null, shots()), "USER", horizontal.plan().id(), false);
        assertEquals("16:9", edited.plan().aspectRatio());
        var vertical = planService.save(userId, projectId, draft("9:16", shots()), "USER", edited.plan().id(), false);
        assertEquals("9:16", vertical.plan().aspectRatio());
        assertEquals("16:9", planService.detail(userId, horizontal.plan().id()).plan().aspectRatio());
        assertEquals("16:9", planService.detail(userId, edited.plan().id()).plan().aspectRatio());
        assertEquals("DRAFT", vertical.plan().status());
        assertEquals(0, count("business_task", projectId));
    }

    @Test
    void defaultIsPortraitAndInvalidAspectOrOversizedPlanDoesNotSave() {
        long userId = user();
        long projectId = project(userId).id();
        var saved = planService.save(userId, projectId, draft(null, shots()), "AGENT", null, false);
        assertEquals("9:16", saved.plan().aspectRatio());
        assertThrows(BusinessException.class, () -> planService.save(userId, projectId,
                draft("1:1", shots()), "USER", saved.plan().id(), false));
        assertThrows(BusinessException.class, () -> planService.save(userId, projectId,
                draft("16:9", java.util.Collections.nCopies(121, shots().getFirst())), "USER", saved.plan().id(), false));
        assertEquals(1, plans.versions(projectId).size());
    }

    @Test
    void forkKeepsLandscapeInANewUnconfirmedPlanWithoutCopyingGeneration() {
        long userId = user();
        long projectId = project(userId).id();
        var saved = planService.save(userId, projectId, draft("16:9", shots()), "AGENT", null, false);
        var fork = service.fork(userId, projectId, key());
        var copied = plans.latest(fork.id()).orElseThrow();
        assertNotEquals(saved.plan().id(), copied.id());
        assertEquals("16:9", copied.aspectRatio());
        assertEquals("DRAFT", copied.status());
        assertEquals(0, count("business_task", fork.id()));
    }

    private static List<PlanService.ShotDraft> shots() {
        return List.of(new PlanService.ShotDraft(6000, "画面", "口播", "字幕", "音乐", "IMAGE_TO_VIDEO",
                "首帧与动态提示", "0—6秒", List.of()));
    }

    private static PlanService.PlanDraft draft(String aspect, List<PlanService.ShotDraft> shots) {
        return new PlanService.PlanDraft("视频方案", "主题", "完整脚本", "配音", "字幕", "保留细节", "可编辑",
                shots, aspect);
    }
}
