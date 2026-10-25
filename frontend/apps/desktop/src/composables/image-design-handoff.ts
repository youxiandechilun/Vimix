import { assetApi, workbenchApi } from "@/api/modules";
import { getToken } from "@/api/http";
import type { Asset, Selection } from "@/types/content";
import type { ComposerReference, ImageDesign } from "@/types/creative";

/** 仅准备受控素材引用，不调用模型；每次写入前核对原账号与项目。 */
export async function prepareImageDesignReferences(projectId: number, ids: number[], isCurrent: () => boolean): Promise<{ assets: Asset[]; selections: Selection[] | null }> {
  if (ids.length > 4 || ids.some(id => !Number.isSafeInteger(id) || id <= 0) || new Set(ids).size !== ids.length) throw new Error("请选择最多 4 张有效参考图片");
  const token = getToken();
  const check = () => { if (!isCurrent() || token !== getToken()) throw new Error("项目或登录身份已变化，请重新操作"); };
  check();
  const assets = await Promise.all(ids.map(id => assetApi.get(id).then(detail => detail.asset)));
  check();
  if (assets.some((asset, index) => asset.id !== ids[index] || asset.assetType !== "IMAGE")) throw new Error("重新设计只支持有效图片素材，请重新选择");
  let selections: Selection[] | null = null;
  for (const asset of assets) { check(); selections = await workbenchApi.select(projectId, "ASSET", asset.id, true); check(); }
  return { assets, selections };
}

export async function resolveImageDesignReference(projectId: number, design: ImageDesign, isCurrent: () => boolean): Promise<ComposerReference> {
  if (!isCurrent()) throw new Error("项目或登录身份已变化，请重新操作");
  const token = getToken();
  const plan = await workbenchApi.plan(design.planVersionId);
  if (!isCurrent() || token !== getToken()) throw new Error("项目或登录身份已变化，请重新操作");
  if (plan.plan.projectId !== projectId || !["POSTER", "PRODUCT_IMAGE"].includes(plan.plan.outputKind ?? "") || plan.shots.length !== 1 || !plan.shots[0]) throw new Error("图片设计引用已变化，请刷新后重试");
  return { type: "SHOT", id: plan.shots[0].id, label: design.title, previewUrl: null };
}
