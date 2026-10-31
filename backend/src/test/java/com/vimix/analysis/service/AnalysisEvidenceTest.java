package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.analysis.model.AnalysisModels.*;
import com.vimix.common.web.BusinessException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AnalysisEvidenceTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<MediaEvidenceService.Shot> timeline = List.of(
            new MediaEvidenceService.Shot(0, 4), new MediaEvidenceService.Shot(4, 9));

    @Test void actualFrameTimesAndCoverageArePreservedInsteadOfUsingReportRowTimes() {
        var coverage = AnalysisEvidence.verify(json, evidence(true), List.of(described(0, 4, "frame-1"), described(4, 9, "frame-2")));
        assertEquals(2, coverage.totalShots());
        assertEquals(2, coverage.sampledShots());
        assertEquals(2, coverage.describedShots());
        assertTrue(coverage.complete());
        assertEquals(6.5, coverage.frames().get(1).atSec());
        assertEquals(2, coverage.frames().get(1).shotIndex());
    }

    @Test void sampledShotWithOnlyTimeOrTranscriptCannotBeSaved() {
        var ex = assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, evidence(true), List.of(
                described(0, 4, "frame-1"), new ShotObservation(4., 9., null, null, null, null, "ASR说到了河边", null, "frame-2"))));
        assertTrue(ex.getMessage().contains("补全景别、主体"));
    }

    @Test void missingFramesAllowHonestPartialTimelineButNeverInventedVisuals() {
        var coverage = AnalysisEvidence.verify(json, evidence(false), List.of(described(0, 4, "frame-1"), empty(4, 9)));
        assertFalse(coverage.complete());
        assertEquals(1, coverage.sampledShots());
        assertEquals(1, coverage.describedShots());
        assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, evidence(false), List.of(
                described(0, 4, "frame-1"), described(4, 9, "frame-2"))));
    }

    @Test void cannotBorrowDifferentShotsFrameOrChangeRealCutBoundaries() {
        assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, evidence(true), List.of(
                described(0, 4, "frame-2"), described(4, 9, "frame-1"))));
        assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, evidence(true), List.of(
                described(0, 5, "frame-1"), described(5, 9, "frame-2"))));
        assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, evidence(true), List.of(described(0, 9, "frame-1"))));
    }

    @Test void modelCannotAssertVisualsWithoutAnyActualEvidence() {
        assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, null, List.of(described(0, 4, "frame-1"))));
        assertNull(AnalysisEvidence.verify(json, null, List.of()));
    }

    @Test void unrequestedPagesCannotBeSavedAsIfTheirFramesHadFailed() {
        var root = json.readTree(evidence(false));
        ((tools.jackson.databind.node.ObjectNode) root.path("visualEvidence")).remove("attemptedShots");
        var error = assertThrows(BusinessException.class, () -> AnalysisEvidence.verify(json, json.writeValueAsString(root),
                List.of(described(0, 4, "frame-1"), empty(4, 9))));
        assertTrue(error.getMessage().contains("尚未请求视觉取证"));
        var page = AnalysisEvidence.visualPage(new MediaEvidenceService.Evidence(9, false, timeline, List.of(), "test"), 2, 24);
        assertEquals(Map.of("2", true), page.get("attemptedShots"));
    }

    @Test void legacyAndExtendedStoredTranscriptRemainTheSameActualWords() {
        String legacy = "{\"available\":true,\"language\":\"zh\",\"segments\":[{\"text\":\"实际口播\",\"source\":\"ASR\"}],\"note\":\"已有转写\"}";
        var actual = AnalysisEvidence.transcript(json, legacy);
        var extended = json.readTree(legacy);
        ((tools.jackson.databind.node.ObjectNode) extended).set("visualEvidence", json.readTree(evidence(true)).get("visualEvidence"));
        assertEquals(actual, AnalysisEvidence.transcript(json, json.writeValueAsString(extended)));
        assertNull(actual.segments().getFirst().startSec());
        assertEquals("实际口播", actual.segments().getFirst().text());
    }

    private String evidence(boolean second) {
        var frames = new java.util.LinkedHashMap<String, EvidenceFrame>();
        frames.put("frame-1", new EvidenceFrame("frame-1", 1, 2));
        if (second) frames.put("frame-2", new EvidenceFrame("frame-2", 2, 6.5));
        return json.writeValueAsString(Map.of("visualEvidence", Map.of("shots", timeline, "frames", frames,
                "attemptedShots", Map.of("1", true, "2", true))));
    }

    private ShotObservation described(double start, double end, String frame) {
        return new ShotObservation(start, end, "人物中景", "手持花盆的人物", "站立并手持花盆的可见状态", "室内", null, null, frame);
    }

    private ShotObservation empty(double start, double end) {
        return new ShotObservation(start, end, null, null, null, null, null, null, null);
    }
}
