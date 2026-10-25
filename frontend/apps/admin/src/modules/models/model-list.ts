import type { ModelKind, ModelView } from './types';

export function routeModelKind(value: unknown): ModelKind | null {
  return value === 'TEXT' || value === 'IMAGE' || value === 'VIDEO' || value === 'TRANSCRIPTION' || value === 'SPEECH' ? value : null;
}
export function modelBelongsToPage(row: ModelView, kind: ModelKind | null): boolean {
  return !kind || row.model.kind === kind;
}
