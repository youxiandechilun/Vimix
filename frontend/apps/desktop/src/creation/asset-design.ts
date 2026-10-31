import type { CreationAsset } from "./types";
import { SCRIPT_STYLE_PRESETS } from "./visual-presets";
import { LAOMA_ASSET_LAYOUTS } from "./laoma-asset-layouts";
import { buildOriginalAssetDescription, compileOriginalAssetLayout } from "./laoma-asset-prompt-engine.js";
import { ORIGINAL_SHARED } from "./laoma-kernel.js";

export const ASSET_IMAGE_RATIOS = ["1:1","2:1","3:4","4:3","16:9","9:16"] as const;
export type AssetImageRatio = typeof ASSET_IMAGE_RATIOS[number];
export function assetLayoutOptions(asset: Pick<CreationAsset,"kind">) { return LAOMA_ASSET_LAYOUTS[asset.kind].layouts; }
export function assetImageLayout(asset: CreationAsset) {
  const layouts=assetLayoutOptions(asset), selection=asset.layoutStyle==="九宫格" ? "多宫格" : asset.layoutStyle;
  // 原下拉不再列出1:1场景四视图，但旧草稿仍按其既有布局恢复。
  if (asset.kind==="scene" && selection==="场景四视图") {
    const horizontal=LAOMA_ASSET_LAYOUTS.scene.layouts.find(layout=>layout.value==="场景四视图横版")!;
    return {...horizontal,value:"场景四视图",aspectRatio:"1:1" as const,instruction:horizontal.instruction.replace("16:9横向长方形","1:1正方形")};
  }
  return layouts.find(layout=>layout.value===selection) ?? layouts.find(layout=>layout.value===LAOMA_ASSET_LAYOUTS[asset.kind].default)!;
}
export function assetDesignAspectRatio(asset: CreationAsset): AssetImageRatio {
  return assetImageLayout(asset).aspectRatio ?? asset.imageAspectRatio ?? "1:1";
}

/** Only real asset IDs become model references; UI example covers never enter this list. */
export function resolveAssetReferenceIds(asset: CreationAsset, assets: CreationAsset[]): number[] {
  const primary = asset.identityId ? assets.find(item => item.id === asset.identityId) : undefined;
  if (asset.identityId && !primary) throw Error(`${asset.name}的主角色已不存在`);
  if (primary && (!Number.isSafeInteger(primary.assetId) || !primary.assetId || primary.assetId <= 0))
    throw Error(`请先为主角色“${primary.name}”关联参考素材，再生成“${asset.name}”的造型变体`);
  const auxiliary = asset.referenceAssetIds ?? [];
  if (!Array.isArray(auxiliary) || auxiliary.length > 5 || new Set(auxiliary).size !== auxiliary.length)
    throw Error(`${asset.name}最多使用5张不重复的辅助参考图`);
  if (asset.referenceAssetIds !== undefined && (!Array.isArray(asset.referenceImages) || asset.referenceImages.length !== auxiliary.length
    || asset.referenceImages.some(url => typeof url !== "string" || !url.trim()))) throw Error(`${asset.name}的辅助参考图与素材编号不匹配，请重新关联`);
  const main = asset.mainReferenceAssetId ?? (assetImageLayout(asset).includeMainImage ? asset.assetId : undefined);
  const ids = [primary?.assetId, main, ...auxiliary].filter((id): id is number => id !== undefined);
  if (ids.some(id => !Number.isSafeInteger(id) || id <= 0)) throw Error(`${asset.name}的参考素材编号无效`);
  return [...new Set(ids)];
}

/** The same local prompt is shown in the asset editor and submitted by generation entry points. */
export function compileAssetDesignPrompt(asset: CreationAsset, assets: CreationAsset[], visualStyle: string): string {
  const primary = asset.identityId ? assets.find(item => item.id === asset.identityId) : undefined;
  const kind=asset.kind==="character" ? "角色" : asset.kind==="scene" ? "场景" : "物品";
  const fallback=asset.kind==="character" ? "外观、服饰、性格与人物关系" : asset.kind==="scene" ? "地点、时间、光线与环境氛围" : "重要道具、材质与外观细节";
  const identity=ORIGINAL_SHARED.Xa as (asset:CreationAsset,parent?:CreationAsset)=>string;
  const source=[identity(asset,primary),buildOriginalAssetDescription(asset,kind,fallback)].filter(Boolean).join("\n");
  const preset=SCRIPT_STYLE_PRESETS.find(style=>style.value===visualStyle && style.key!=="custom");
  const style={presetId:preset?.key ?? (visualStyle.trim() ? "custom" : "modern-realistic"),customPrompt:preset ? "" : visualStyle.trim()};
  return compileOriginalAssetLayout(source,style,assetImageLayout(asset).value,kind);
}
