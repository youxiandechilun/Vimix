import { array, boolean, instant, integer, member, micro, nullable, numeric, record, text } from "../settings/contracts";
import type { ModelConnection, ModelRow, ModelView, PriceRow } from "./types";
import { allowsFreeLocalSpeech } from "./local-speech-price";

function parseModel(value: unknown): ModelRow {
  const row = record(value);
  return {
    connectionId: row.connectionId == null ? null : integer(row.connectionId, 1),
    id: integer(row.id, 1), code: text(row.code), displayName: text(row.displayName), kind: member(row.kind, ["TEXT", "IMAGE", "VIDEO", "TRANSCRIPTION", "SPEECH"]),
    protocol: text(row.protocol), provider: text(row.provider), baseUrl: nullable(row.baseUrl, text), apiKeyEnv: nullable(row.apiKeyEnv, text), modelId: text(row.modelId),
    acceptsImages: boolean(row.acceptsImages), reasoningEfforts: nullable(row.reasoningEfforts, text), contextWindow: nullable(row.contextWindow, integer),
    maxOutputTokens: nullable(row.maxOutputTokens, integer), inputTypes: nullable(row.inputTypes, text), maxDurationSeconds: nullable(row.maxDurationSeconds, integer),
    supportsCancel: boolean(row.supportsCancel), usageMappingVersion: nullable(row.usageMappingVersion, text), enabled: boolean(row.enabled),
    isDev: boolean(row.isDev), updatedAt: nullable(row.updatedAt, instant),
  };
}
function parsePrice(value: unknown): PriceRow {
  const row = record(value);
  return {
    id: integer(row.id, 1), versionNo: integer(row.versionNo, 1), rateUncachedInput: nullable(row.rateUncachedInput, numeric),
    rateOutput: nullable(row.rateOutput, numeric), rateCacheRead: nullable(row.rateCacheRead, numeric), rateCacheWrite: nullable(row.rateCacheWrite, numeric),
    unitPriceMicro: nullable(row.unitPriceMicro, micro), costEvidence: nullable(row.costEvidence, text), effectiveAt: instant(row.effectiveAt), enabled: boolean(row.enabled),
  };
}
export function parseModelView(value: unknown): ModelView {
  const row = record(value);
  const model = parseModel(row.model);
  const prices = array(row.prices, parsePrice);
  if (prices.some((price) => model.kind === "TEXT"
    ? [price.rateUncachedInput, price.rateOutput, price.rateCacheRead, price.rateCacheWrite].some((rate) => rate === null)
    : price.unitPriceMicro === null || BigInt(price.unitPriceMicro) < 0n
      || (BigInt(price.unitPriceMicro) === 0n && !allowsFreeLocalSpeech(model)))) throw new Error("模型价格配置不完整");
  return { model, prices };
}
export function parseModels(value: unknown): ModelView[] { return array(value, parseModelView); }

export function parseConnection(value: unknown): ModelConnection {
  const row = record(value);
  return { id: integer(row.id, 1), displayName: text(row.displayName), baseUrl: text(row.baseUrl),
    hasApiKey: boolean(row.hasApiKey), modelCount: integer(row.modelCount, 0), updatedAt: nullable(row.updatedAt, instant) };
}
export function parseConnections(value: unknown): ModelConnection[] { return array(value, parseConnection); }
