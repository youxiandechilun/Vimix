import { api } from '@/api';
import { parseVoid } from '@/http/parse';
import { parseConnection, parseConnections } from '../contracts';
import type { ConnectionDraft, ModelConnection } from '../types';

export const getProviders = (signal?: AbortSignal): Promise<ModelConnection[]> =>
  api.get('/model-connections', { signal, parse: parseConnections });
export const saveProvider = (input: ConnectionDraft, reason: string, signal?: AbortSignal): Promise<ModelConnection> =>
  api.post('/model-connections', { ...input, reason }, { signal, parse: parseConnection, timeoutMs: 60_000 });
export const deleteProvider = (id: number, reason: string): Promise<void> =>
  api.delete(`/model-connections/${id}`, { reason }, { parse: parseVoid });
