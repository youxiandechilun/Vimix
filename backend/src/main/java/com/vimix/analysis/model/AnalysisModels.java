package com.vimix.analysis.model;

import java.time.Instant;
import java.util.List;

/** 分析报告与创作规则的结构化文档（JSON 列的类型化模型），及数据库行。 */
public final class AnalysisModels {

    private AnalysisModels() {
    }

    public record TranscriptSegment(Double startSec, Double endSec, String text, String source) {
    }

    public record ShotObservation(Double startSec, Double endSec, String framing, String subject, String action,
            String scene, String subtitle, String transition, String evidenceFrame) {
    }

    public record Structure(String hook, String progression, String sellingPoints, String ending) {
    }

    /** basis: OBSERVED（画面事实）/ COMMENT（评论反馈）/ INFERRED（模型推断） */
    public record Finding(String claim, String basis, String evidence) {
    }

    public record VideoAnalysisReport(String coverage, List<TranscriptSegment> transcript, List<ShotObservation> shots,
            Structure structure, String template, List<Finding> findings, List<String> uncertainties) {
    }

    public record AnalysisRow(long id, long referenceVideoId, long userId, int versionNo, String status,
            String contentType, String summary, String reportJson, String modelCode, Long taskId, boolean editedByUser,
            boolean isDev, Instant createdAt) {
    }

    /** confidence: PRELIMINARY（样本少，初步）/ STABLE */
    public record CreatorRuleBody(String strategy, String structure, String audiovisual, String variables,
            String evidence, String counterExamples, String examples, String checklist, String confidence) {
    }

    public record RuleRow(long id, long userId, long creatorId, String seriesName, Long currentVersionId,
            Instant createdAt) {
    }

    public record RuleVersionRow(long id, long ruleId, int versionNo, String status, String bodyJson,
            String skillMarkdown, int sampleCount, String author, boolean isDev, Instant createdAt) {
    }
}
