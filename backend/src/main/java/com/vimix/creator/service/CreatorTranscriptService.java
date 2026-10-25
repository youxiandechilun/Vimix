package com.vimix.creator.service;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.service.AnalysisService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** 工作台文案目录只读取已保存的真实转写，不触发模型、媒体下载或转写费用。 */
@Service
public class CreatorTranscriptService {
    public static final int MAX_ITEMS = 30;
    public static final int BATCH_SIZE = 30;
    public static final int MAX_SCANNED_REPORTS = 300;
    public record TranscriptView(long referenceVideoId, long analysisId, String title, int versionNo,
            String text, boolean truncated) { }

    private final CreatorService creators;
    private final AnalysisMapper mapper;
    private final AnalysisService analyses;

    public CreatorTranscriptService(CreatorService creators, AnalysisMapper mapper, AnalysisService analyses) {
        this.creators = creators;
        this.mapper = mapper;
        this.analyses = analyses;
    }

    public List<TranscriptView> list(long userId, long creatorId) {
        creators.get(userId, creatorId);
        List<TranscriptView> result = new ArrayList<>();
        Long beforeId = null;
        int scanned = 0;
        while (result.size() < MAX_ITEMS && scanned < MAX_SCANNED_REPORTS) {
            int limit = Math.min(BATCH_SIZE, MAX_SCANNED_REPORTS - scanned);
            var rows = mapper.latestTranscriptCandidates(userId, creatorId, beforeId, limit);
            if (rows.isEmpty()) break;
            for (var row : rows) {
                var text = analyses.transcriptText(row.reportJson());
                if (!text.text().isBlank()) result.add(new TranscriptView(row.referenceVideoId(), row.analysisId(),
                        row.title(), row.versionNo(), text.text(), text.truncated()));
                if (result.size() == MAX_ITEMS) break;
            }
            scanned += rows.size();
            beforeId = rows.getLast().analysisId();
            if (rows.size() < limit) break;
        }
        return List.copyOf(result);
    }
}
