import { http } from "./http";
import type { CreativeHistory, CreativeHistoryKind, ImageDesign, ImageDesignInput } from "@/types/creative";
export const creativeApi = {
  designs: (projectId: number, signal?: AbortSignal) => http.get<ImageDesign[]>(`/api/v1/projects/${projectId}/image-designs`, signal),
  saveDesign: (id: number, input: ImageDesignInput) => http.put<ImageDesign>(`/api/v1/image-designs/${id}`, input),
  history: (id: number, kind: CreativeHistoryKind, page: number, signal?: AbortSignal) => http.get<CreativeHistory>(`/api/v1/projects/${id}/creative-history?kind=${kind}&page=${page}&pageSize=12`, signal),
  mediaHistory: (id: number, kind: CreativeHistoryKind, page: number, signal?: AbortSignal) => http.get<CreativeHistory>(`/api/v1/projects/${id}/creative-history?kind=${kind}&page=${page}&pageSize=12&studio=true&workshop=media`, signal),
  studioHistory: (id: number, kind: CreativeHistoryKind, page: number, signal?: AbortSignal) => http.get<CreativeHistory>(`/api/v1/projects/${id}/creative-history?kind=${kind}&page=${page}&pageSize=12&studio=true`, signal),
};
