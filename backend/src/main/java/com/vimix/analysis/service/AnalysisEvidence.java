package com.vimix.analysis.service;

import com.vimix.analysis.model.AnalysisModels.EvidenceFrame;
import com.vimix.analysis.model.AnalysisModels.ShotObservation;
import com.vimix.analysis.model.AnalysisModels.VisualCoverage;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 单元实际证据的投影与保存边界。帧时刻、镜头覆盖和原始转写都由服务端注入。 */
public final class AnalysisEvidence {
    private AnalysisEvidence() { }

    public static TranscriptService.Transcript transcript(JsonMapper json, String evidence) {
        if (evidence == null) return null;
        JsonNode root = json.readTree(evidence);
        if (!root.has("available")) return null;
        var actual = json.createObjectNode();
        for (String field : List.of("available", "language", "segments", "note")) {
            if (root.has(field)) actual.set(field, root.get(field));
        }
        return json.treeToValue(actual, TranscriptService.Transcript.class);
    }

    public static List<MediaEvidenceService.Shot> shots(JsonMapper json, String evidence) {
        if (evidence == null) return List.of();
        JsonNode shots = json.readTree(evidence).path("visualEvidence").path("shots");
        List<MediaEvidenceService.Shot> result = new ArrayList<>();
        if (shots.isArray()) for (JsonNode shot : shots) result.add(json.treeToValue(shot, MediaEvidenceService.Shot.class));
        return List.copyOf(result);
    }

    public static Map<String, Object> visualPage(MediaEvidenceService.Evidence evidence, int startShot, int maxFrames) {
        Map<String, EvidenceFrame> frames = new LinkedHashMap<>();
        for (var frame : evidence.frames()) {
            frames.put(frame.label(), new EvidenceFrame(frame.label(), frame.shotIndex(), frame.atSec()));
        }
        Map<String, Boolean> attempted = new LinkedHashMap<>();
        for (int index = Math.max(1, startShot); index <= MediaEvidenceService.pageEnd(evidence.shots(),startShot,maxFrames); index++) {
            attempted.put(String.valueOf(index), true);
        }
        return Map.of("durationSec", evidence.durationSec(), "shots", evidence.shots(), "frames", frames, "attemptedShots", attempted);
    }

    public static VisualCoverage verify(JsonMapper json, String evidence, List<ShotObservation> observations) {
        List<MediaEvidenceService.Shot> timeline = shots(json, evidence);
        List<ShotObservation> report = observations == null ? List.of() : observations;
        if (timeline.isEmpty()) {
            if (report.stream().anyMatch(AnalysisEvidence::hasVisualClaim)) {
                throw bad("尚未取得本次视觉证据，不能保存画面判断；请先调用 vimix_media_evidence");
            }
            return null;
        }
        if (report.size() != timeline.size()) {
            throw bad("镜头时间轴需保留全部 " + timeline.size() + " 个真实镜头；未取得画面的镜头保留时间并明确待分析，不能省略");
        }
        JsonNode stored = json.readTree(evidence).path("visualEvidence").path("frames");
        JsonNode attempted = json.readTree(evidence).path("visualEvidence").path("attemptedShots");
        List<EvidenceFrame> frames = new ArrayList<>();
        if (stored.isObject()) stored.properties().forEach(entry -> frames.add(json.treeToValue(entry.getValue(), EvidenceFrame.class)));
        frames.sort(Comparator.comparingInt(EvidenceFrame::shotIndex));
        Map<String, EvidenceFrame> byLabel = new LinkedHashMap<>();
        for (var frame : frames) byLabel.put(frame.label(), frame);
        int described = 0;
        for (int i = 0; i < timeline.size(); i++) {
            var shot = report.get(i);
            var actual = timeline.get(i);
            if (shot == null || !sameTime(shot.startSec(), actual.startSec()) || !sameTime(shot.endSec(), actual.endSec())) {
                throw bad("镜头 " + (i + 1) + " 的时间与工具检测结果不一致，请保留真实切镜时间");
            }
            final int shotIndex = i + 1;
            boolean sampled = frames.stream().anyMatch(frame -> frame.shotIndex() == shotIndex);
            if (!sampled) {
                if (!attempted.path(String.valueOf(shotIndex)).asBoolean(false)) {
                    throw bad("镜头 " + shotIndex + " 尚未请求视觉取证，请继续调用 vimix_media_evidence 的对应页后再保存整片分析");
                }
                if (hasVisualClaim(shot)) throw bad("镜头 " + shotIndex + " 尚未取得证据帧，不能填写画面、动作或字幕；请继续读取对应页");
                continue;
            }
            var frame = byLabel.get(shot.evidenceFrame());
            if (frame == null || frame.shotIndex() != shotIndex || frame.atSec() < actual.startSec() || frame.atSec() > actual.endSec()) {
                throw bad("镜头 " + shotIndex + " 需要引用本镜头已取得的真实 evidenceFrame 标签，不能按行号猜测时刻");
            }
            if (!meaningful(shot.framing()) || !meaningful(shot.subject()) || !meaningful(shot.action())) {
                throw bad("镜头 " + shotIndex + " 已有视觉证据，请补全景别、主体和可见动作／静态状态；不能只保存时间或台词");
            }
            described++;
        }
        int sampled = (int) frames.stream().map(EvidenceFrame::shotIndex).distinct().count();
        return new VisualCoverage(timeline.size(), sampled, described,
                sampled == timeline.size() && described == timeline.size(), List.copyOf(frames));
    }

    private static boolean sameTime(Double reported, double actual) {
        return reported != null && Double.isFinite(reported) && Math.abs(reported - actual) <= .025;
    }

    private static boolean hasVisualClaim(ShotObservation shot) {
        return shot != null && (meaningful(shot.framing()) || meaningful(shot.subject()) || meaningful(shot.action())
                || meaningful(shot.scene()) || meaningful(shot.subtitle()) || meaningful(shot.transition()) || meaningful(shot.evidenceFrame()));
    }

    private static boolean meaningful(String text) {
        return text != null && !text.isBlank() && !List.of("—", "-", "未知", "未分析", "未描述", "null", "N/A").contains(text.strip());
    }

    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
