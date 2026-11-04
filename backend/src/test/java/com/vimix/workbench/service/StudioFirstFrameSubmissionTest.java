package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.CreationStudioTailFrameMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import com.vimix.workbench.mapper.StudioCompositionMapper.VideoBinding;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.CreationStudioModels.MediaPlan;
import com.vimix.workbench.model.CreationStudioModels.Row;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationPlanner.QuoteLine;
import com.vimix.workbench.service.GenerationPlanner.UnitPlan;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class StudioFirstFrameSubmissionTest {
    private final Instant now = Instant.parse("2026-11-04T00:00:00Z");
    private final JsonMapper json = JsonMapper.builder().build();
    private final CreationStudioMapper documents = mock(CreationStudioMapper.class);
    private final StudioCompositionMapper mapper = mock(StudioCompositionMapper.class);
    private final CandidateMediaAccess media = mock(CandidateMediaAccess.class);
    private final CreationStudioTailFrameMapper tailFrames = mock(CreationStudioTailFrameMapper.class);
    private final StudioVideoBindingService guard = new StudioVideoBindingService(mapper, documents, json,
            Clock.fixed(now, ZoneOffset.UTC), media, tailFrames);

    @Test void everyBoundVideoRequiresItsSavedImageAndIndependentOpeningsMayRunInParallel() {
        var previous = shot("previous");
        previous.put("firstFrameAssetId", 24L);
        var next = shot("next");
        next.put("firstFrameAssetId", 25L);
        for (String origin : List.of("MANUAL", "GENERATED")) {
            next.put("firstFrameSource", origin);
            save(previous, next);
            assertNotNull(guard.capture(7, 4, 3L, request("previous", 24L), Set.of("previous", "next")));
            assertNotNull(guard.capture(7, 4, 3L, request("next", 25L), Set.of("previous", "next")));
            assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request("next", null), Set.of()));
            assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request("next", 26L), Set.of()));
        }
        next.remove("firstFrameSource");
        save(previous, next);
        assertNotNull(guard.capture(7, 4, 3L, request("next", 25L), Set.of()));
        verifyNoInteractions(mapper, media, tailFrames);
    }

    @Test void importedOnlyPredecessorAllowsAnIndependentOpening() {
        var previous = continuousShot("previous");previous.put("videoAssetId", 45L);
        var next = continuousShot("next");
        next.put("firstFrameAssetId", 25L);next.put("firstFrameSource", "GENERATED");
        save(previous, next);
        assertNotNull(guard.capture(7, 4, 3L, request("next", 25L), Set.of()));
        verifyNoInteractions(mapper, media, tailFrames);
    }

    @Test void tailFrameMustMatchTheAdjacentVideoAndItsActualVisibleEnd() {
        var previous = continuousShot("previous");
        var next = continuousShot("next");
        next.put("firstFrameDecision", Map.of("mode", "PREVIOUS_TAIL"));
        next.put("firstFrameSource", "PREVIOUS_TAIL");
        next.put("firstFrameAssetId", 25L);
        next.put("firstFrameSourceCandidateId", 123L);
        var document = save(previous, next);
        var request = request("next", 25L);
        when(mapper.deliveredCandidates(7, 4, "previous", guard.fingerprint(document, "previous"), now)).thenReturn(List.of(99L));
        assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request, Set.of()));
        verifyNoInteractions(media, tailFrames);

        next.put("firstFrameSourceCandidateId", 99L);
        document = save(previous, next);
        when(media.resolve(7, 99)).thenReturn(videoObject(7, 5000L));
        when(tailFrames.visibleDuration(7, 4, 99)).thenReturn(Optional.of(3000));
        when(tailFrames.findCachedAsset(7, 4, 99, "9:16", 5000)).thenReturn(Optional.of(25L));
        when(tailFrames.findCachedAsset(7, 4, 99, "9:16", 3000)).thenReturn(Optional.of(26L));
        assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request, Set.of()));

        when(tailFrames.findCachedAsset(7, 4, 99, "9:16", 3000)).thenReturn(Optional.of(25L));
        assertNotNull(guard.capture(7, 4, 3L, request, Set.of()));
        when(mapper.deliveredCandidates(7, 4, "previous", guard.fingerprint(document, "previous"), now)).thenReturn(List.of(100L,99L));
        when(media.resolve(7, 100)).thenReturn(videoObject(7, 5000L));
        assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request, Set.of()));
        when(media.resolve(7, 100)).thenThrow(new BusinessException(ErrorCode.CANDIDATE_EXPIRED));
        assertNotNull(guard.capture(7, 4, 3L, request, Set.of()));
        when(mapper.planBindings(7, 4, 50)).thenReturn(List.of(new VideoBinding(62, 4, "next", guard.fingerprint(document, "next"))));
        assertDoesNotThrow(() -> guard.validateFirstFrameConfirmation(7, 4, 50, List.of(unit(62, 25L)), false));
        assertThrows(BusinessException.class, () -> guard.validateFirstFrameConfirmation(7, 4, 50, List.of(unit(62, 26L)), true));

        when(tailFrames.findCachedAsset(7, 4, 99, "9:16", 3000)).thenReturn(Optional.empty());
        assertThrows(BusinessException.class, () -> guard.validateFirstFrameConfirmation(7, 4, 50, List.of(unit(62, 25L)), true));
        verify(tailFrames, never()).findCachedAsset(7, 4, 99, "9:16", 5000);
    }

    @Test void aProvenContinuationDoesNotAllowIndependentGeneratedOrManualOverride() {
        var previous = continuousShot("previous");
        var next = continuousShot("next");
        next.put("firstFrameDecision", Map.of("mode", "DIRECT"));
        next.put("promptOverride", true);
        next.put("firstFrameAssetId", 25L);
        save(previous, next);
        var request = request("next", 25L);
        assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request, Set.of()));
        assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request("next", null), Set.of()));

        for (String source : List.of("MANUAL", "GENERATED")) {
            next.put("firstFrameSource", source);
            save(previous, next);
            assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request, Set.of()));
        }
        next.put("transition", "rebuild");save(previous, next);
        assertNotNull(guard.capture(7, 4, 3L, request, Set.of()));
        verifyNoInteractions(mapper, media, tailFrames);
    }

    @Test void preparedTailBatchCannotRunInParallelWithItsPredecessor() {
        var previous=continuousShot("previous");previous.put("firstFrameAssetId", 24L);
        var next=continuousShot("next");
        next.put("firstFrameAssetId",25L);next.put("firstFrameSource","PREVIOUS_TAIL");next.put("firstFrameSourceCandidateId",99L);
        var document = save(previous, next);
        when(mapper.planBindings(7, 4, 50)).thenReturn(List.of(
                new VideoBinding(61, 4, "previous", guard.fingerprint(document, "previous")),
                new VideoBinding(62, 4, "next", guard.fingerprint(document, "next"))));
        when(mapper.deliveredCandidates(7, 4, "previous", guard.fingerprint(document, "previous"), now)).thenReturn(List.of(99L));
        when(media.resolve(7, 99)).thenReturn(videoObject(7));
        when(tailFrames.visibleDuration(7,4,99)).thenReturn(Optional.of(3000));
        when(tailFrames.findCachedAsset(7,4,99,"9:16",3000)).thenReturn(Optional.of(25L));
        var batch = List.of(unit(61, 24L), unit(62, 25L));
        assertTrue(assertThrows(BusinessException.class,
                () -> guard.validateFirstFrameConfirmation(7, 4, 50, batch, false)).getMessage().contains("同一批并行"));
        assertThrows(BusinessException.class, () -> guard.capture(7, 4, 3L, request("next", 25L), Set.of("previous", "next")));
        verifyNoInteractions(media);
        assertDoesNotThrow(() -> guard.validateFirstFrameConfirmation(7, 4, 50, List.of(unit(62, 25L)), true));
        verify(media).resolve(7, 99);
        var changed = shot("next");changed.put("visual", "已修改镜头");save(shot("previous"),changed);
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class,
                () -> guard.validateFirstFrameConfirmation(7, 4, 50, List.of(unit(62, 25L)), true)).code());
    }

    @Test void unboundVideoPlansDoNotReadTheStudioDocument() {
        assertDoesNotThrow(() -> guard.validateFirstFrameConfirmation(7, 4, 50, List.of(unit(62, 25L)), false));
        verifyNoInteractions(documents, media, tailFrames);
    }

    @Test void confirmationChecksDeliveryBeforeReservingAndAcceptedRetryDoesNotRecheckTheDraft() {
        var previous=continuousShot("previous");
        var next=continuousShot("next");
        next.put("firstFrameAssetId",25L);next.put("firstFrameSource","PREVIOUS_TAIL");next.put("firstFrameSourceCandidateId",99L);
        var document = save(previous, next);
        when(mapper.planBindings(7, 4, 50)).thenReturn(List.of(new VideoBinding(62, 4, "next", guard.fingerprint(document, "next"))));
        var plans = mock(PlanService.class);
        var planner = mock(GenerationPlanner.class);
        var tasks = mock(TaskMapper.class);
        var billing = mock(BillingService.class);
        var plan = mock(PlanRow.class);
        when(plan.id()).thenReturn(50L);when(plan.projectId()).thenReturn(4L);when(plan.status()).thenReturn("DRAFT");
        var detail = new PlanService.PlanDetail(plan, List.of(), Map.of());
        when(plans.detail(7, 50)).thenReturn(detail);
        when(planner.quote(7, detail, detail.shots(), null, 3L, "DIRECT_VIDEO", Map.of())).thenReturn(new Quote(50,
                List.of(new QuoteLine("VIDEO", 3, "视频", 8, 10, 1, 10, false, "EXPLICIT")),
                10, 100, 0, List.of(), List.of(unit(62, 25L)), "DIRECT_VIDEO"));
        var service = new GenerationService(plans, planner, billing, tasks, mock(ProjectMapper.class), null,
                null, json, Clock.systemUTC(), null, null, null, null, null);
        ReflectionTestUtils.setField(service, "studioVideoBindings", guard);
        var request = new GenerationService.ConfirmRequest("frame-key-abc", null, 3L, 10L, "DIRECT_VIDEO", null);
        assertThrows(BusinessException.class, () -> service.confirm(7, 50, request));
        verifyNoInteractions(billing);

        var accepted = mock(TaskRow.class);
        when(tasks.findByKey(7, "generate:50:direct-video:frame-key-abc")).thenReturn(Optional.of(accepted));
        clearInvocations(documents, mapper, plans);
        assertSame(accepted, service.confirm(7, 50, request));
        verifyNoInteractions(documents, mapper, plans, billing);
    }

    @Test void unacceptedLegacyTextPlanCannotBypassFirstFrameAtQuoteOrConfirmation() {
        var document=save(shot("previous"),shot("next"));
        when(mapper.planBindings(7,4,50)).thenReturn(List.of(new VideoBinding(62,4,"next",guard.fingerprint(document,"next"))));
        for (boolean locked : List.of(false,true)) {
            var error=assertThrows(BusinessException.class,
                    ()->guard.validateFirstFrameConfirmation(7,4,50,List.of(unit(62,null)),locked));
            assertTrue(error.getMessage().contains("已绑定的实际首帧图"));
        }
    }

    private Map<String,Object> save(Map<String,Object> previous, Map<String,Object> next) {
        var document = Map.<String,Object>of("script", "按原文表演", "settings", Map.of("aspectRatio", "9:16"),
                "shots", List.of(previous, next), "assets", List.of());
        var row = new Row(4, 3, json.writeValueAsString(document), now);
        when(documents.lock(4)).thenReturn(Optional.of(row));
        when(documents.find(4)).thenReturn(Optional.of(row));
        return document;
    }

    private static Map<String,Object> shot(String id) {
        return new LinkedHashMap<>(Map.of("id", id, "durationSeconds", 3, "transition", "rebuild"));
    }

    private static Map<String,Object> continuousShot(String id) {
        var shot=shot(id);
        shot.putAll(Map.of("transition","continue","sceneName","雨棚","cameraPosition","平视","shotSize","中景",
                "startState","两人在雨棚内停步","endState","两人在雨棚内停步","characters",List.of("小满","林予")));
        return shot;
    }

    private static MediaPlan request(String shot, Long frame) {
        return new MediaPlan("VIDEO", "原镜头正文", "镜头", "9:16", List.of(), 1, 3, frame, 3L, shot);
    }

    private static UnitPlan unit(long id, Long frame) {
        return new UnitPlan(1, "VIDEO", id, 1, frame == null ? "TEXT_TO_VIDEO" : "IMAGE_TO_VIDEO", frame,
                false, "原镜头正文", 3000, List.of(), null);
    }

    private ObjectRow videoObject(long owner) {
        return videoObject(owner, 3000L);
    }

    private ObjectRow videoObject(long owner, long durationMs) {
        return new ObjectRow(86, owner, "PERSISTENT", "a".repeat(64), 1234, "video/mp4",
                "persistent/" + owner + "/86.mp4", 720, 1280, durationMs, now);
    }
}
