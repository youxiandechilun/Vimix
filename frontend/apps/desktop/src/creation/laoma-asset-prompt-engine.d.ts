import type { LaomaAssetInput } from "./laoma-kernel.js";
export function buildOriginalAssetDescription(asset: LaomaAssetInput & { imagePrompt?: string }, kind: string, fallbackDescription: string): string;
export function applyOriginalAssetLayout(prompt: string, layout: string, kind: string): { prompt: string; layoutStyle: string };
export function compileOriginalAssetLayout(prompt: string, visualStyle: { presetId: string; customPrompt: string }, layout: string, kind: string): string;
