import { http } from "@/api/http";
import type { CanvasCandidate } from "@/types/creative";

export interface StudioCandidateLink { planVersionId: number; shotId: number; kind: "IMAGE" | "VIDEO"; candidateId?: number }
export interface StudioCandidateLinkResult { planVersionId: number; shotId: number; kind: "IMAGE" | "VIDEO"; candidate: CanvasCandidate | null; unavailableReason: string | null }
export const candidateLinkKey = (link: Pick<StudioCandidateLink,"planVersionId"|"shotId"|"kind">) => `${link.planVersionId}:${link.shotId}:${link.kind}`;
export const studioCandidateLinks = (projectId: number, items: StudioCandidateLink[], _signal?: AbortSignal) =>
  http.post<StudioCandidateLinkResult[]>(`/api/v1/projects/${projectId}/studio/candidate-links/resolve`,{items});
export function checkedCandidateLinks(items: StudioCandidateLink[], rows: StudioCandidateLinkResult[]): StudioCandidateLinkResult[] {
  const requested=new Map(items.map(item=>[candidateLinkKey(item),item]));
  if(!Array.isArray(rows)||rows.length!==requested.size)throw Error("候选关联响应不完整，原媒体记录已保留");
  const seen=new Set<string>();
  for(const row of rows){
    const key=row&&candidateLinkKey(row),input=key?requested.get(key):undefined,candidate=row?.candidate;
    if(!input||seen.has(key!)||candidate&&(!Number.isSafeInteger(candidate.candidateId)||candidate.candidateId<1
      ||candidate.planVersionId!==input.planVersionId||candidate.shotId!==input.shotId||candidate.kind!==input.kind
      ||input.candidateId!==undefined&&candidate.candidateId!==input.candidateId))throw Error("候选关联响应与当前镜头不一致，原媒体记录已保留");
    seen.add(key!);
  }
  return rows;
}
export function usableStudioCandidate(candidate: CanvasCandidate | null | undefined, now=Date.now()): candidate is CanvasCandidate {
  return !!candidate&&!candidate.isDev&&["AVAILABLE","SAVED"].includes(candidate.status)&&!!candidate.previewUrl
    &&(candidate.status==="SAVED"||Number.isFinite(Date.parse(candidate.expiresAt))&&Date.parse(candidate.expiresAt)>now);
}
export interface StudioMediaSelection {shotId: string; imageCandidateId?: number; videoCandidateId?: number}
