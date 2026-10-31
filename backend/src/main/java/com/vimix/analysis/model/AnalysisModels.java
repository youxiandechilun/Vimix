package com.vimix.analysis.model;

import java.time.Instant;
import java.util.List;

/** 分析报告与创作规则的结构化文档（JSON 列的类型化模型），及数据库行。 */
public final class AnalysisModels {

    private AnalysisModels() {
    }

    public record TranscriptSegment(Double startSec, Double endSec, String text, String source) {
    }

    /** 实际转写工具返回的覆盖状态；空分句可以是无音轨或无人声，不等于转写失败。 */
    public record TranscriptionCoverage(boolean available, String note) { }

    /** 由实际取帧工具记录的时刻，不由模型填写或按报告行号推算。 */
    public record EvidenceFrame(String label, int shotIndex, double atSec) { }

    public record VisualCoverage(int totalShots, int sampledShots, int describedShots, boolean complete,
            List<EvidenceFrame> frames) { }

    public record ShotObservation(Double startSec, Double endSec, String framing, String subject, String action,
            String scene, String subtitle, String transition, String evidenceFrame) {
    }

    public record Structure(String hook, String progression, String sellingPoints, String ending) {
    }

    /** basis: OBSERVED（画面事实）/ COMMENT（评论反馈）/ INFERRED（模型推断） */
    public record Finding(String claim, String basis, String evidence) {
    }

    /**
     * 视频元素拆解（元素画布的节点）：type 为 CHARACTER 人物 / PRODUCT 商品 / SCENE 场景 / PLOT 剧情段落 /
     * VOICE 口播 / MUSIC 音乐 / SFX 音效。id 在一份报告内唯一（如 P1、G1、S1、B1、V1）；shots 为镜头时间轴序号（从 1 开始）；
     * 时间范围用于剧情与声音；evidence 写依据（frame-N、转写分句或 INFERRED 说明）。
     */
    public record VideoElement(String id, String type, String name, String description, List<Integer> shots,
            Double startSec, Double endSec, String evidence) {
    }

    /** elements 为后加字段：旧报告读取时为 null。 */
    public record VideoAnalysisReport(String coverage, List<TranscriptSegment> transcript, List<ShotObservation> shots,
            Structure structure, String template, List<Finding> findings, List<String> uncertainties,
            List<VideoElement> elements, TranscriptionCoverage transcription, VisualCoverage visualCoverage) {
        public VideoAnalysisReport(String coverage, List<TranscriptSegment> transcript, List<ShotObservation> shots,
                Structure structure, String template, List<Finding> findings, List<String> uncertainties,
                List<VideoElement> elements, TranscriptionCoverage transcription) {
            this(coverage, transcript, shots, structure, template, findings, uncertainties, elements, transcription, null);
        }
    }

    public record AnalysisRow(long id, long referenceVideoId, long userId, int versionNo, String status,
            String contentType, String summary, String reportJson, String modelCode, Long taskId, boolean editedByUser,
            boolean isDev, Instant createdAt) {
    }

    /** 博主最新报告或精确选中报告的只读查询投影；正文由服务从保存的报告中提取。 */
    public record CreatorTranscriptRow(long referenceVideoId, long analysisId, String title, int versionNo,
            String reportJson) {
    }

    /** confidence: PRELIMINARY（样本少，初步）/ STABLE */
    public record CreatorRuleBody(String strategy, String structure, String audiovisual, String variables,
            String evidence, String counterExamples, String examples, String checklist, String confidence) {
    }

    public record RuleRow(long id, long userId, Long creatorId, Long referenceVideoId, String seriesName, Long currentVersionId,
            Instant createdAt) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public RuleRow { }
        public RuleRow(long id, long userId, long creatorId, String seriesName, Long currentVersionId, Instant createdAt) {
            this(id, userId, creatorId, null, seriesName, currentVersionId, createdAt);
        }
    }

    public record RuleVersionRow(long id, long ruleId, int versionNo, String status, String bodyJson,
            String skillMarkdown, int sampleCount, String author, boolean isDev, Instant createdAt) {
    }
}
