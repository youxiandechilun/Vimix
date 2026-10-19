import { api } from "@/api";
import { parseVoid } from "@/http/parse";
import { parseModels, parseModelView } from "./contracts";
import type { ModelRow, ModelView, PriceInput } from "./types";

export const getModels = (signal?: AbortSignal): Promise<ModelView[]> => api.get("/models", { signal, parse: parseModels });
export const saveModel = (model: ModelRow, reason: string): Promise<ModelView> => api.post("/models", { model, reason }, { parse: parseModelView });
export const setModelEnabled = (id: number, enabled: boolean, reason: string): Promise<ModelView> => api.post(`/models/${id}/enabled`, { enabled, reason }, { parse: parseModelView });
export const setModelDefault = (id: number, reason: string): Promise<ModelView> => api.post(`/models/${id}/default`, { reason }, { parse: parseModelView });
export const deleteModel = (id: number, reason: string): Promise<void> => api.delete(`/models/${id}`, { reason }, { parse: parseVoid });
export const addModelPrice = (id: number, input: PriceInput): Promise<ModelView> => api.post(`/models/${id}/prices`, input, { parse: parseModelView });
