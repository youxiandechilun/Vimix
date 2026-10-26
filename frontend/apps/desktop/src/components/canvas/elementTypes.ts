import type { ElementType } from "@/types/content";

/** 元素画布的元素类型：泳道顺序、颜色、图标与可接受的替换来源（与后端 ElementCanvasService 的校验一致）。 */
export interface TypeMeta {
  label: string;
  color: string;
  icon: string;
  /** 可拖入的素材类型（IMAGE／AUDIO）与资料类型（PERSON／PRODUCT） */
  assets: ("IMAGE" | "AUDIO")[];
  profile: "PERSON" | "PRODUCT" | null;
  /** 可以用文字替换（剧情改写、新口播、新场景描述） */
  text: string | null;
  removable: boolean;
}

export const TYPE_META: Record<ElementType, TypeMeta> = {
  PLOT: { label: "剧情", color: "var(--info)", icon: "text", assets: [], profile: null, text: "改写后的这一段剧情", removable: false },
  CHARACTER: { label: "人物", color: "var(--primary-text)", icon: "user", assets: ["IMAGE"], profile: "PERSON", text: null, removable: true },
  PRODUCT: { label: "商品", color: "var(--gold)", icon: "bag", assets: ["IMAGE"], profile: "PRODUCT", text: null, removable: true },
  SCENE: { label: "场景", color: "var(--primary-text)", icon: "image", assets: ["IMAGE"], profile: null, text: "用文字描述新场景", removable: true },
  VOICE: { label: "口播", color: "var(--violet)", icon: "volume", assets: ["AUDIO"], profile: null, text: "新的口播文案", removable: true },
  MUSIC: { label: "音乐", color: "var(--warning)", icon: "music", assets: ["AUDIO"], profile: null, text: null, removable: true },
  SFX: { label: "音效", color: "var(--muted)", icon: "sparkle", assets: ["AUDIO"], profile: null, text: null, removable: true },
};

/** 泳道：声音类合为一条。 */
export const LANES: { key: string; label: string; types: ElementType[] }[] = [
  { key: "plot", label: "剧情", types: ["PLOT"] },
  { key: "character", label: "人物", types: ["CHARACTER"] },
  { key: "product", label: "商品", types: ["PRODUCT"] },
  { key: "scene", label: "场景", types: ["SCENE"] },
  { key: "sound", label: "声音", types: ["VOICE", "MUSIC", "SFX"] },
];

/** 从素材面板拖到元素上的来源。 */
export interface DragSource {
  kind: "ASSET" | "PROFILE";
  id: number;
  /** IMAGE／AUDIO 或 PERSON／PRODUCT */
  type: string;
  name: string;
  url: string | null;
}

export const DRAG_MIME = "application/x-vimix-source";

export function parseDragSource(raw: string): DragSource | null {
  if (!raw || raw.length > 65536) return null;
  try {
    const source = JSON.parse(raw) as Partial<DragSource> | null;
    if (!source || !Number.isSafeInteger(source.id) || source.id! <= 0 || typeof source.name !== "string"
      || typeof source.type !== "string" || !(source.url === null || typeof source.url === "string")) return null;
    const types = source.kind === "ASSET" ? ["IMAGE", "VIDEO", "AUDIO", "TEXT"] : source.kind === "PROFILE" ? ["PERSON", "PRODUCT"] : [];
    return types.includes(source.type) ? source as DragSource : null;
  } catch { return null; }
}

export function accepts(type: ElementType, source: DragSource): boolean {
  const meta = TYPE_META[type];
  return source.kind === "PROFILE" ? meta.profile === source.type : (meta.assets as string[]).includes(source.type);
}

export const ACTION_LABEL: Record<string, string> = { KEEP: "保留", REPLACE: "已替换", REMOVE: "去掉" };
