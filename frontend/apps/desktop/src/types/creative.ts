import type { PlanDetail } from "./content";

export type CreationOutputKind = "VIDEO" | "IMAGE" | "POSTER" | "PRODUCT_IMAGE";
export interface ChatReference { type: "CANDIDATE" | "ASSET" | "SHOT"; id: number }
export interface ComposerReference extends ChatReference { label: string; previewUrl: string | null }
export interface ImageDesignReanalysis { sourceAssetIds: number[]; text: string }
export interface ImageDesign {
  id: number; planVersionId: number; outputKind: "POSTER" | "PRODUCT_IMAGE"; aspectRatio: "1:1" | "9:16" | "16:9"; title: string; sourceAssetIds: number[];
  visibleElements: string[]; colorPalette: string[]; composition: string; visibleText: string[]; uncertainties: string[];
  headline: string; body: string; prompt: string; createdAt: string;
}
export interface ImageDesignInput {
  title: string; aspectRatio: "1:1" | "9:16" | "16:9"; sourceAssetIds: number[]; visibleElements: string[]; colorPalette: string[]; composition: string;
  visibleText: string[]; uncertainties: string[]; headline: string; body: string; prompt: string; expectedPlanVersionId: number;
}
export interface CanvasCandidate {
  candidateId: number; kind: "IMAGE" | "VIDEO" | "AUDIO" | "TEXT"; title: string; status: "PENDING" | "AVAILABLE" | "DISCARDED" | "EXPIRED" | "SAVED";
  taskStatus: string; planVersionId: number | null; shotId: number | null; shotNo: number | null;
  previewUrl: string | null; thumbnailUrl: string | null; textContent: string | null; generatedAt: string; expiresAt: string;
  selectedForCompose: boolean; selectedForVideo: boolean; canRestore: boolean; restoreUnavailableReason: string | null; isDev: boolean;
}
export interface CreativeState {
  copyBlocksTruncated: boolean; candidatesTruncated: boolean; designsTruncated: boolean;
  latestPlan: PlanDetail | null;
  copyBlocks: { messageId: number; title: string; text: string; createdAt: string }[];
  candidates: CanvasCandidate[];
  designs: ImageDesign[];
}
export type CreativeHistoryKind = "CANDIDATE" | "COPY" | "DESIGN";
export interface CreativeHistory {
  kind: CreativeHistoryKind; copyBlocks: CreativeState["copyBlocks"]; candidates: CanvasCandidate[]; designs: ImageDesign[];
  total: number; page: number; pageSize: number;
}
