import { array, boolean, integer, record, text } from "../../settings/contracts";
import { parseConnection, parseModels } from "../contracts";
import type { ConnectionDraft, ModelConnection, ModelRow, ModelView } from "../types";

export interface DiscoveredModel { modelId: string; displayName: string }
export interface DiscoveryResult { models: DiscoveredModel[]; truncated: boolean }
export interface DiscoveryInput { baseUrl: string; apiKey: string; connectionId: number | null; protocol: string }
export interface ImportInput { connection: ConnectionDraft; models: ModelRow[]; reason: string }
export interface ImportResult { connection: ModelConnection; models: ModelView[]; createdCount: number; enabledCount: number; existingCount: number }

export function parseDiscovery(value: unknown): DiscoveryResult {
  const row = record(value);
  const models = array(row.models, (item) => {
    const model = record(item);
    const modelId = text(model.modelId);
    if (!modelId.trim() || modelId.length > 200) throw new Error("模型 ID 无效");
    return { modelId, displayName: text(model.displayName) };
  });
  if (new Set(models.map(model => model.modelId)).size !== models.length) throw new Error("模型列表包含重复 ID");
  return { models, truncated: boolean(row.truncated) };
}
export function parseImport(value: unknown): ImportResult {
  const row = record(value);
  return { connection: parseConnection(row.connection), models: parseModels(row.models),
    createdCount: integer(row.createdCount, 0), enabledCount: integer(row.enabledCount, 0), existingCount: integer(row.existingCount, 0) };
}

/** 只导入明确勾选的模型，不推测上游未返回的能力或价格。 */
export function selectedModels(rows: DiscoveredModel[], selected: Set<string>, configuration: ModelRow): ModelRow[] {
  const chosen = rows.filter(row => selected.has(row.modelId));
  if (!chosen.length || chosen.length > 200) throw new Error("请勾选 1—200 个模型");
  return chosen.map(row => ({ ...configuration, id: 0, code: "", modelId: row.modelId,
    displayName: (row.displayName.trim() || row.modelId).slice(0, 64), connectionId: null, enabled: true, isDev: false }));
}
