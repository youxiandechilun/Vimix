/** Fixed metadata only: original errors may contain model output, URLs, or credentials. */
export function unitFailureDiagnostic(status: string, error: unknown): { status: string; category: string; errorCharacters: number } {
  const text = typeof error === "string" ? error : error instanceof Error ? error.message : "";
  const known = /^(?:failed|interrupted|cancelled)$/.test(status) ? status : "unknown";
  let category = "UNCLASSIFIED";
  if (/stream ended without a terminal status|no conclusive terminal usage/i.test(text)) category = "MISSING_TERMINAL_RESPONSE";
  else if (/terminal text differs from streamed text/i.test(text)) category = "STREAM_RESULT_MISMATCH";
  else if (/tool arguments must be a JSON object|unexpected.*JSON|JSON.*(?:parse|position)|unterminated.*JSON/i.test(text)) category = "INVALID_TOOL_OR_RESPONSE_JSON";
  else if (/invalid.*(?:tool|schema)|tool.*(?:invalid|schema)/i.test(text)) category = "INVALID_TOOL_SCHEMA";
  else if (/Provider HTTP (?:401|403)/i.test(text)) category = "UPSTREAM_AUTH_FAILED";
  else if (/Provider HTTP 429/i.test(text)) category = "UPSTREAM_RATE_LIMITED";
  else if (/Provider HTTP (?:408|5\d\d)/i.test(text)) category = "UPSTREAM_UNAVAILABLE";
  else if (/context.*(?:exceed|overflow)|prompt.*too long/i.test(text)) category = "CONTEXT_LIMIT";
  else if (/billing|authorization|budget|授权|计费|预算/i.test(text)) category = "BILLING_OR_BUDGET";
  else if (/run time limit|recovery time limit|timeout|timed out/i.test(text)) category = "TIME_LIMIT";
  else if (/cancel|abort/i.test(text)) category = "CANCELLED_OR_ABORTED";
  else if (/network|fetch failed|connection|socket|stream.*(?:interrupt|fail)/i.test(text)) category = "TRANSPORT_OR_STREAM";
  return { status: known, category, errorCharacters: text.length };
}
