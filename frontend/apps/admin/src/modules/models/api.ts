import { api } from "@/api";
import { parseVoid } from "@/http/parse";
import { parseModels, parseModelView, parseConnection, parseConnections } from "./contracts";
import type { ConnectionDraft, ModelConnection, ModelRow, ModelView, PriceInput } from "./types";

export const getConnections = (signal?: AbortSignal): Promise<ModelConnection[]> => api.get("/model-connections", { signal, parse: parseConnections });
export const saveConnection = (connection: ConnectionDraft, reason: string): Promise<ModelConnection> => api.post("/model-connections", { ...connection, reason }, { parse: parseConnection });
export const deleteConnection = (id: number, reason: string): Promise<void> => api.delete(`/model-connections/${id}`, { reason }, { parse: parseVoid });

export const getModels = (signal?: AbortSignal): Promise<ModelView[]> => api.get("/models", { signal, parse: parseModels });
export const saveModel = (model: ModelRow, reason: string, connection?: ConnectionDraft): Promise<ModelView> => api.post("/models", { model, reason, ...(connection ? { connection } : {}) }, { parse: parseModelView });
export const setModelEnabled = (id: number, enabled: boolean, reason: string): Promise<ModelView> => api.post(`/models/${id}/enabled`, { enabled, reason }, { parse: parseModelView });
export const setModelDefault = (id: number, reason: string): Promise<ModelView> => api.post(`/models/${id}/default`, { reason }, { parse: parseModelView });
export const deleteModel = (id: number, reason: string): Promise<void> => api.delete(`/models/${id}`, { reason }, { parse: parseVoid });
export const addModelPrice = (id: number, input: PriceInput): Promise<ModelView> => api.post(`/models/${id}/prices`, input, { parse: parseModelView });
