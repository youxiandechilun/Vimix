/** 全文只接受分析版本里有明确 ASR 来源的转写段，不用标题、描述、字幕或摘要代替。 */
export function asrTranscriptText(report: unknown): string {
  if (!report || typeof report !== 'object' || !('transcript' in report) || !Array.isArray(report.transcript)) return '';
  if ('transcription' in report && report.transcription && typeof report.transcription === 'object'
    && 'available' in report.transcription && report.transcription.available === false) return '';
  return report.transcript.flatMap((segment: unknown) => segment && typeof segment === 'object'
    && 'source' in segment && segment.source === 'ASR' && 'text' in segment && typeof segment.text === 'string'
    && segment.text.trim() ? [segment.text.trim()] : []).join('\n');
}
