import { kindLabels } from '../types';
import type { ModelConnection, ModelKind, ModelView } from '../types';

export interface ProviderSnapshot { providers: ModelConnection[]; models: ModelView[] }
export interface ProviderSummary {
  provider: ModelConnection;
  totalCount: number;
  protocols: string[];
  enabledKinds: ModelKind[];
  enabledNames: string[];
}
export interface ProviderModelsState {
  kind: ModelKind | '';
  keyword: string;
  enabled: '' | 'enabled' | 'disabled';
  page: number;
  pageSize: number;
  selectedIds: number[];
}
export function providerModels(models: readonly ModelView[], providerId: number): ModelView[] {
  return models.filter(row => row.model.connectionId === providerId);
}
export function summarizeProviders(snapshot: ProviderSnapshot): ProviderSummary[] {
  return snapshot.providers.map(provider => {
    const models = providerModels(snapshot.models, provider.id);
    const enabled = models.filter(row => row.model.enabled);
    return {
      provider,
      totalCount: Math.max(provider.modelCount, models.length),
      protocols: [...new Set(models.map(row => row.model.protocol))],
      enabledKinds: [...new Set(enabled.map(row => row.model.kind))],
      enabledNames: enabled.map(row => row.model.displayName),
    };
  });
}
export function providerMatches(row: ProviderSummary, keyword: string): boolean {
  return [row.provider.displayName, row.provider.baseUrl, ...row.protocols,
    ...row.enabledKinds.map(kind => kindLabels[kind]), ...row.enabledNames]
    .join(' ').toLowerCase().includes(keyword.trim().toLowerCase());
}
export function initialProviderModelsState(kind: ModelKind | '' = ''): ProviderModelsState {
  return { kind, keyword: '', enabled: '', page: 1, pageSize: 10, selectedIds: [] };
}
export function filterProviderModels(models: readonly ModelView[], state: ProviderModelsState): ModelView[] {
  const keyword = state.keyword.trim().toLowerCase();
  return models.filter(({ model }) => (!state.kind || model.kind === state.kind)
    && (!state.enabled || model.enabled === (state.enabled === 'enabled'))
    && (!keyword || `${model.displayName} ${model.modelId} ${model.protocol}`.toLowerCase().includes(keyword)));
}
export function retainProviderSelection(models: readonly ModelView[], selectedIds: readonly number[]): number[] {
  const available = new Set(models.map(row => row.model.id));
  return [...new Set(selectedIds)].filter(id => available.has(id));
}
