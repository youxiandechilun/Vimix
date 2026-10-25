package com.vimix.analysis.model;

import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;

/** 只提取有实际转写覆盖证据的 ASR 分句，标题、字幕与模型推断不作为音频文案。 */
public final class AnalysisTranscriptText {
    public static final int MAX_TEXT_LENGTH = 12_000;
    public record Text(String text, boolean truncated) { }

    private AnalysisTranscriptText() { }

    public static Text read(VideoAnalysisReport report) {
        if (report == null || report.transcription() == null || !report.transcription().available()
                || report.transcript() == null) return new Text("", false);
        StringBuilder result = new StringBuilder();
        boolean truncated = false;
        for (TranscriptSegment segment : report.transcript()) {
            if (segment == null || !"ASR".equals(segment.source()) || segment.text() == null
                    || segment.text().isBlank()) continue;
            String text = segment.text().strip();
            int remaining = MAX_TEXT_LENGTH - result.length() - (result.isEmpty() ? 0 : 1);
            if (remaining <= 0) { truncated = true; break; }
            if (!result.isEmpty()) result.append('\n');
            int end = Math.min(remaining, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            result.append(text, 0, end);
            if (end < text.length()) { truncated = true; break; }
        }
        return new Text(result.toString(), truncated);
    }
}
