package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** 使用真实临时文件核对看图输入与完整多镜头资料，而非只依据标题猜测。 */
class CandidateFeedbackContextServiceTest {
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final PlanService plans = mock(PlanService.class);
    private final CandidateMediaAccess media = mock(CandidateMediaAccess.class);
    private final StorageService storage = mock(StorageService.class);
    private final CandidateFeedbackContextService service = new CandidateFeedbackContextService(tasks, plans, media,
            storage, JsonMapper.builder().build());
    @TempDir Path directory;
    private ObjectRow object;
    private Path file;
    private final PlanRow plan = plan(30);
    private final ShotRow target = shot(31, 1, "原始目标提示词");

    @BeforeEach
    void prepare() throws Exception {
        file = directory.resolve("candidate.png");
        Files.write(file, new byte[] { (byte) 137, 80, 78, 71 });
        object = new ObjectRow(9, 7, "TEMPORARY", "hash", 4, "image/png", "temporary/7/hash.png",
                8, 8, null, Instant.EPOCH);
        when(tasks.candidate(7, 50)).thenReturn(Optional.of(candidate(7, 3, "IMAGE", 1)));
        when(tasks.candidateContext(7, 50)).thenReturn(Optional.of(new TaskMapper.CandidateContext(30L, 31L)));
        when(plans.detail(7, 30)).thenReturn(new PlanDetail(plan,
                List.of(target, shot(32, 2, "第二镜头必须完整保留")), Map.of(31L, List.of(101L), 32L, List.of(102L))));
        when(plans.latest(3)).thenReturn(plan);
        when(media.resolve(7, 50)).thenReturn(object);
        when(storage.path(object)).thenReturn(file);
    }

    @Test
    void includesRealImageAndCompleteTargetAndOtherShots() {
        var context = service.prepare(7, 3, 50L, true);
        assertEquals(30L, context.planVersionId());
        assertEquals(1, context.images().size());
        assertArrayEquals(new byte[] { (byte) 137, 80, 78, 71 }, Base64.getDecoder().decode(context.images().getFirst().base64()));
        assertTrue(context.text().contains("\"candidateId\":50"));
        assertTrue(context.text().contains("\"shotId\":31"));
        assertTrue(context.text().contains("原始目标提示词"));
        assertTrue(context.text().contains("第二镜头必须完整保留"));
        assertTrue(context.text().contains("整段口播"));
        assertTrue(context.text().contains("102"));
        assertTrue(context.text().contains("新 DRAFT"));
        assertTrue(context.text().contains("本轮不生成图片或视频"));
        assertFalse(context.toString().contains(context.images().getFirst().base64()));
    }

    @Test
    void ordinaryChatDoesNotReadCandidateFiles() {
        assertEquals(CandidateFeedbackContextService.Context.none(), service.prepare(7, 3, null, false));
        verifyNoInteractions(tasks, plans, media, storage);
    }

    @Test
    void unknownOrOtherUsersCandidateCannotBeRead() {
        when(tasks.candidate(8, 50)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.prepare(8, 3, 50L, true)).code());
        verifyNoInteractions(media, storage);
    }

    @Test
    void differentProjectIsRejectedBeforeFileAccess() {
        when(tasks.candidate(7, 50)).thenReturn(Optional.of(candidate(7, 4, "IMAGE", 1)));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.prepare(7, 3, 50L, true)).code());
        verifyNoInteractions(media, storage);
    }

    @Test
    void nonImageCannotEnterVisualFeedback() {
        when(tasks.candidate(7, 50)).thenReturn(Optional.of(candidate(7, 3, "VIDEO", 1)));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> service.prepare(7, 3, 50L, true)).code());
        verifyNoInteractions(media, storage);
    }

    @Test
    void oldPlanCannotOverwriteLatestPlan() {
        when(plans.latest(3)).thenReturn(plan(40));
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class,
                () -> service.prepare(7, 3, 50L, true)).code());
        verifyNoInteractions(media, storage);
    }

    @Test
    void missingOriginalStepShotOrWrongShotNumberIsRejected() {
        when(tasks.candidateContext(7, 50)).thenReturn(Optional.of(new TaskMapper.CandidateContext(30L, null)));
        assertThrows(BusinessException.class, () -> service.prepare(7, 3, 50L, true));
        when(tasks.candidateContext(7, 50)).thenReturn(Optional.of(new TaskMapper.CandidateContext(30L, 31L)));
        when(tasks.candidate(7, 50)).thenReturn(Optional.of(candidate(7, 3, "IMAGE", 2)));
        assertThrows(BusinessException.class, () -> service.prepare(7, 3, 50L, true));
        verifyNoInteractions(media, storage);
    }

    @Test
    void unavailableCandidateUsesSharedMediaPolicy() {
        when(media.resolve(7, 50)).thenThrow(new BusinessException(ErrorCode.CANDIDATE_EXPIRED, "请先找回这张候选结果"));
        assertTrue(assertThrows(BusinessException.class, () -> service.prepare(7, 3, 50L, true))
                .getMessage().contains("先找回"));
        verifyNoInteractions(storage);
    }

    @Test
    void modelWithoutVisionCannotPretendToSeeImage() {
        var error = assertThrows(BusinessException.class, () -> service.prepare(7, 3, 50L, false));
        assertEquals(ErrorCode.CAPABILITY_UNSUPPORTED, error.code());
        assertTrue(error.getMessage().contains("不支持看图"));
        verifyNoInteractions(storage);
    }

    @Test
    void actualOversizedFileIsRejectedEvenWhenMetadataClaimsSmall() throws Exception {
        Files.write(file, new byte[5 * 1024 * 1024 + 1]);
        assertEquals(ErrorCode.FILE_REJECTED, assertThrows(BusinessException.class,
                () -> service.prepare(7, 3, 50L, true)).code());
    }

    @Test
    void missingActualFileNeverStartsVisualFeedback() throws Exception {
        Files.delete(file);
        assertEquals(ErrorCode.CANDIDATE_EXPIRED, assertThrows(BusinessException.class,
                () -> service.prepare(7, 3, 50L, true)).code());
    }

    private static CandidateRow candidate(long user, long project, String kind, int shotNo) {
        return new CandidateRow(50, user, project, 60, 61L, shotNo, kind, "候选", 9L, null, "AVAILABLE", false,
                false, Instant.EPOCH, Instant.MAX);
    }
    private static PlanRow plan(long id) {
        return new PlanRow(id, 3, 1, "CONFIRMED", "完整方案", "主题", "整段口播", "声音", "字幕", "保留项", "调整项",
                "USER", false, Instant.EPOCH, Instant.EPOCH);
    }
    private static ShotRow shot(long id, int number, String prompt) {
        return new ShotRow(id, 30, number, 3000, "画面" + number, "口播" + number, "字幕" + number, "音效",
                "IMAGE_TO_VIDEO", prompt, null, false);
    }
}
