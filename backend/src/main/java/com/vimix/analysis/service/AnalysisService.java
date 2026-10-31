package com.vimix.analysis.service;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.CreatorTranscriptRow;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisTranscriptText;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.ReferenceService;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** 单视频分析版本：Agent 保存或用户修正都追加新版本，不覆盖已有项目依赖的分析依据。 */
@Service
public class AnalysisService {

    public record AnalysisView(AnalysisRow row, VideoAnalysisReport report) {
    }

    private final AnalysisMapper mapper;
    private final ReferenceMapper referenceMapper;
    private final ReferenceService references;
    private final JsonMapper json;
    private final Clock clock;

    public AnalysisService(AnalysisMapper mapper, ReferenceMapper referenceMapper, ReferenceService references,
            JsonMapper json, Clock clock) {
        this.mapper = mapper;
        this.referenceMapper = referenceMapper;
        this.references = references;
        this.json = json;
        this.clock = clock;
    }

    public List<AnalysisRow> versions(long userId, long referenceId) {
        references.get(userId, referenceId);
        return mapper.versions(userId, referenceId);
    }

    public AnalysisView get(long userId, long analysisId) {
        AnalysisRow row = mapper.find(userId, analysisId).orElseThrow(BusinessException::notFound);
        return new AnalysisView(row, parse(row.reportJson()));
    }

    /** 面向资料库的读取；执行中任务和已选项目仍由 get 按原版本读取依据。 */
    public AnalysisView getVisible(long userId, long analysisId) {
        AnalysisRow row = mapper.findVisible(userId, analysisId).orElseThrow(BusinessException::notFound);
        return new AnalysisView(row, parse(row.reportJson()));
    }

    /** 编辑与删除在同一参考视频行上串行化，已删除的基版不得被迟到编辑重新保存。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AnalysisView edit(long userId, long analysisId, String contentType, String summary, VideoAnalysisReport report) {
        var original = mapper.find(userId, analysisId).orElseThrow(BusinessException::notFound);
        mapper.lockReference(userId, original.referenceVideoId()).orElseThrow(BusinessException::notFound);
        var base = getVisible(userId, analysisId).row();
        var saved = save(userId, base.referenceVideoId(), contentType, summary, report, base.modelCode(), null, true, base.isDev());
        return getVisible(userId, saved.id());
    }

    public AnalysisView latest(long userId, long referenceId) {
        return mapper.versions(userId, referenceId).stream().findFirst()
                .map(row -> new AnalysisView(row, parse(row.reportJson()))).orElse(null);
    }

    public AnalysisView latestForProject(long userId, long referenceId, long projectId) {
        AnalysisView visible = latest(userId, referenceId);
        AnalysisRow bound = mapper.latestProjectBinding(userId, referenceId, projectId).orElse(null);
        return bound != null && (visible == null || bound.versionNo() > visible.row().versionNo())
                ? new AnalysisView(bound, parse(bound.reportJson())) : visible;
    }

    public List<AnalysisRow> latestByCreator(long userId, long creatorId) {
        return mapper.latestByCreator(userId, creatorId);
    }

    /** 用户选用的精确报告版本；批量读取转写与标题，不按视频替换成最新分析。 */
    public List<CreatorTranscriptRow> selectedTranscripts(long userId, List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        if (ids.size() > 30) throw new BusinessException(ErrorCode.BAD_REQUEST, "每次最多读取30份视频文案");
        List<CreatorTranscriptRow> rows = mapper.selectedTranscripts(userId, ids);
        if (rows.size() != ids.stream().distinct().count()) throw BusinessException.notFound();
        return rows;
    }

    /** status: COMPLETE / PARTIAL（覆盖不全，例如未接入转写或音频解释）。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AnalysisRow save(long userId, long referenceId, String contentType, String summary, VideoAnalysisReport report,
            String modelCode, Long taskId, boolean editedByUser, boolean isDev) {
        mapper.lockReference(userId, referenceId).orElseThrow(BusinessException::notFound);
        references.get(userId, referenceId);
        if (summary == null || summary.isBlank() || report == null || report.coverage() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "分析需包含摘要与覆盖说明");
        }
        boolean partial = report.uncertainties() != null && !report.uncertainties().isEmpty()
                || report.visualCoverage() != null && !report.visualCoverage().complete()
                || (report.transcription() == null
                    ? report.transcript() == null || report.transcript().isEmpty()
                    : !report.transcription().available());
        GeneratedId key = new GeneratedId();
        mapper.insert(key, new AnalysisRow(0, referenceId, userId, mapper.maxVersion(referenceId) + 1,
                partial ? "PARTIAL" : "COMPLETE", clip(contentType, 32), clip(summary, 1000), json.writeValueAsString(report),
                modelCode, taskId, editedByUser, isDev, null), clock.instant());
        referenceMapper.updateAnalysisStatus(referenceId, "DONE");
        if (contentType != null) {
            var ref = references.get(userId, referenceId);
            if (ref.contentType() == null) {
                referenceMapper.updateClassification(userId, referenceId, clip(contentType, 32), ref.seriesName());
            }
        }
        return mapper.find(userId, key.value()).orElseThrow();
    }

    public VideoAnalysisReport parse(String reportJson) {
        if (reportJson == null) {
            return null;
        }
        return json.readValue(reportJson, VideoAnalysisReport.class);
    }

    /** 目录与项目上下文共用；缺失/无效报告没有文案，禁止布尔字符串等强制转换伪造覆盖证据。 */
    public AnalysisTranscriptText.Text transcriptText(String reportJson) {
        if (reportJson == null) return AnalysisTranscriptText.read(null);
        try {
            var report = json.readTree(reportJson);
            if (report == null || !report.path("transcription").path("available").isBoolean()
                    || !report.path("transcription").path("available").asBoolean()
                    || !report.path("transcript").isArray()) return AnalysisTranscriptText.read(null);
            for (var segment : report.path("transcript")) {
                if (segment.path("source").isString() && "ASR".equals(segment.path("source").asString())
                        && !segment.path("text").isString() && !segment.path("text").isNull()
                        && !segment.path("text").isMissingNode()) return AnalysisTranscriptText.read(null);
            }
            return AnalysisTranscriptText.read(json.treeToValue(report, VideoAnalysisReport.class));
        } catch (JacksonException ex) {
            return AnalysisTranscriptText.read(null);
        }
    }

    private static String clip(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
