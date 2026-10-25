import { array, flag, integer, invalid, nullable, oneOf, shape, text } from "../../http/parse";
import type { Parser } from "../../http/parse";
import type { PageResult } from "../../api";
import type { UsageCall, UsageDetail, UsageMedia, UsageSummary, UsageTask } from "./types";

const count: Parser<number> = (value) => { const result = integer(value); return result >= 0 ? result : invalid(); };
const id: Parser<number> = (value) => { const result = integer(value); return result > 0 ? result : invalid(); };
const instant: Parser<string> = (value) => {
  const result = text(value);
  return /^\d{4}-\d{2}-\d{2}T.+Z$/.test(result) && Number.isFinite(Date.parse(result)) ? result : invalid();
};
const micro: Parser<string> = (value) => typeof value === "string" && /^\d+$/.test(value) ? value : invalid();
const decimal: Parser<string> = (value) => typeof value === "string" && /^\d+(\.\d+)?$/.test(value) ? value : invalid();
export const parseUsageSummary = shape<UsageSummary>({
  id, user: shape({ id, nickname: text, accountName: nullable(text) }),
  contentType: oneOf("TEXT", "IMAGE", "VIDEO", "TRANSCRIPTION", "SPEECH", "OTHER"), purpose: text, modelName: text, modelCode: text,
  status: oneOf("RESERVED", "RUNNING", "AWAITING_USAGE", "PARTIALLY_SETTLED", "RECONCILING", "SETTLED", "RELEASED"),
  usageCalls: count, textTokens: nullable(count), mediaDelivered: count, mediaTotal: count,
  consumedMicro: micro, isDev: flag, createdAt: instant,
});
export const parseUsagePage = shape<PageResult<UsageSummary>>({ list: array(parseUsageSummary), total: count, page: id, pageSize: id });
export const parseUsageDetail = shape<UsageDetail>({
  summary: parseUsageSummary,
  billing: shape({ reservedMicro: micro, settledTextMicro: micro, settledMediaMicro: micro, pendingCalls: count, unknownMedia: count }),
  calls: array(shape<UsageCall>({
    id, businessRequestId: text, providerRequestId: nullable(text), modelCode: text,
    inputTokens: nullable(count), outputTokens: nullable(count), cacheReadTokens: nullable(count), cacheWriteTokens: nullable(count),
    exactPoints: nullable(decimal), integrity: text, createdAt: instant,
  })),
  mediaUnits: array(shape<UsageMedia>({ id, modelCode: text, status: text, unitPriceMicro: micro })),
  tasks: array(shape<UsageTask>({
    id, taskType: text, status: text, errorCode: nullable(text), errorMessage: nullable(text), createdAt: instant, updatedAt: instant,
  })),
});
