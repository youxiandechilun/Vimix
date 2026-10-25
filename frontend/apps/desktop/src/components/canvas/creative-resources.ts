import type { Node } from "@vue-flow/core";
import type { CandidateView, CanvasView } from "@/types/content";
import type { CanvasCandidate, ImageDesign } from "@/types/creative";
import type { CreativeResourceData } from "./CreativeResourceNode.vue";

export interface ResourceActions {
  candidate: (candidate: CandidateView) => void; modify: (candidate: CandidateView) => void;
  preview: (candidate: CandidateView) => void; copy: (value: { content: string }) => void;
  design: (design: ImageDesign) => void; designReference: (design: ImageDesign) => void; generate: (planId: number) => void;
}
export function canvasCandidate(candidate: CanvasCandidate): CandidateView {
  return { id: candidate.candidateId, kind: candidate.kind, title: candidate.title, shotNo: candidate.shotNo,
    url: candidate.previewUrl, status: candidate.status, selectedForCompose: candidate.selectedForCompose,
    planVersionId: candidate.planVersionId, shotId: candidate.shotId, canRestore: candidate.canRestore,
    restoreUnavailableReason: candidate.restoreUnavailableReason, selectedForVideo: candidate.selectedForVideo,
    expiresAt: candidate.expiresAt, isDev: candidate.isDev };
}
export function resourceNodes(canvas: CanvasView | null, actions: ResourceActions, top: number, columns: number): Node<CreativeResourceData>[] {
  if (!canvas?.creativeState) return [];
  const content: { id: string; data: CreativeResourceData }[] = [];
  const state = canvas.creativeState;
  for (const copy of state.copyBlocks) content.push({ id: `copy-${copy.messageId}`, data: { category: "对话文本", title: copy.title, text: copy.text, previewUrl: null, kind: "TEXT", status: "",
    onReference: () => actions.copy({ content: copy.text }) } });
  for (const design of state.designs) content.push({ id: `design-${design.id}`, data: { category: design.outputKind === "POSTER" ? "海报设计" : "商品宣传图设计", title: design.title, text: [design.headline, design.body, design.composition].filter(Boolean).join("\n"), previewUrl: null, kind: "DESIGN", status: "",
    onReference: () => actions.designReference(design), onEdit: () => actions.design(design), onGenerate: () => actions.generate(design.planVersionId) } });
  for (const row of state.candidates) {
    const candidate = canvasCandidate(row);
    const usable = ["AVAILABLE", "SAVED"].includes(row.status);
    content.push({ id: `candidate-${row.candidateId}`, data: { category: row.shotNo ? `镜头 ${row.shotNo} · 生成结果` : "生成结果", title: row.title, text: row.textContent,
      previewUrl: usable ? row.previewUrl : null, kind: row.kind, status: row.status, onReference: () => actions.candidate(candidate),
      ...(usable && row.kind === "IMAGE" ? { onModify: () => actions.modify(candidate), onPreview: () => actions.preview(candidate) } : {}) } });
  }
  return content.map((resource, index) => ({ id: resource.id, type: "resource", data: resource.data, position: { x: index % columns * 280, y: top + Math.floor(index / columns) * 272 } }));
}
