import type { ModelKind, ModelView } from './types';

export function routeModelKind(value: unknown): ModelKind | null {
  return value === 'TEXT' || value === 'IMAGE' || value === 'VIDEO' || value === 'TRANSCRIPTION' ? value : null;
}
export function routeProviderId(value: unknown): number | null {
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) return null;
  const id = Number(value);
  return Number.isSafeInteger(id) ? id : null;
}
export function modelBelongsToPage(row: ModelView, kind: ModelKind | null, providerId: number | null): boolean {
  return (!kind || row.model.kind === kind) && (providerId === null || row.model.connectionId === providerId);
}
