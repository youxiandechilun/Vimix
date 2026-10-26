import type { CanvasElementAsset, CanvasElementView, CanvasSelectedMaterial, CanvasView } from "@/types/content";
import { ACTION_LABEL, type DragSource } from "./elementTypes";

/** 展示真实关联素材；文字修改仍保留原素材，明确替换素材则优先显示替换结果。 */
export function elementAssets(view: CanvasElementView): CanvasElementAsset[] {
  const replacement = view.action === "REPLACE" ? view.replacement : null;
  if (replacement && replacement.kind !== "TEXT") {
    const ids = replacement.assetIds?.length ? replacement.assetIds : replacement.kind === "ASSET" && replacement.id ? [replacement.id] : [];
    return ids.map((id, index) => view.assets?.find(asset => asset.id === id) ?? {
      id, name: replacement.name || "关联素材", assetType: ["PERSON", "PRODUCT"].includes(replacement.assetType ?? "") ? "IMAGE" : replacement.assetType ?? "IMAGE",
      previewUrl: index === 0 ? replacement.previewUrl : null,
    });
  }
  return view.assets ?? [];
}

export function elementState(view: CanvasElementView, source: CanvasView["source"]): string {
  if (source === "REFERENCE") return ACTION_LABEL[view.action] ?? "保留";
  if (view.action === "REMOVE") return "不使用";
  if (view.action === "REPLACE") return "已调整";
  return view.origin === "MODEL" ? "对话整理" : view.origin === "USER" ? "已编辑" : view.origin === "PLACEHOLDER" ? "待设置" : "已保留";
}

export function materialSource(material: CanvasSelectedMaterial): DragSource {
  return { kind: material.kind, id: material.id, type: material.type, name: material.name, url: material.previewUrl };
}

export function currentShotNos(view: CanvasElementView, canvas: CanvasView): number[] {
  if (canvas.source === "CREATION" && view.planVersionId != null && view.planVersionId !== canvas.planId) return [];
  const available = new Set(canvas.shots.map(shot => shot.no));
  return (view.element.shots ?? []).filter(no => available.has(no));
}
