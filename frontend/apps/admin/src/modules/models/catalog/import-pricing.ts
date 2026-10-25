import type { ModelKind, ModelRow, ModelView, PriceInput } from '../types';

export interface ImportPriceDraft {
  configured: boolean;
  rateUncachedInput: number | null; rateOutput: number | null;
  rateCacheRead: number | null; rateCacheWrite: number | null;
  unitPrice: number | null; costEvidence: string;
  retainedFor?: { modelId: string; kind: ModelKind; protocol: string };
}
export interface ImportPrice { modelId: string; kind: ModelKind; protocol: string; price: PriceInput }
export const catalogSaveReason = '管理后台批量保存模型独立配置';

export function blankImportPrice(): ImportPriceDraft {
  return { configured: false, rateUncachedInput: null, rateOutput: null, rateCacheRead: null,
    rateCacheWrite: null, unitPrice: null, costEvidence: '' };
}

export function retainedImportPrice(view: ModelView, now = Date.now()): ImportPriceDraft {
  const current = view.prices.find(row => row.enabled && Date.parse(row.effectiveAt) <= now);
  if (!current) return blankImportPrice();
  return { configured: false, rateUncachedInput: current.rateUncachedInput, rateOutput: current.rateOutput,
    rateCacheRead: current.rateCacheRead, rateCacheWrite: current.rateCacheWrite,
    unitPrice: current.unitPriceMicro === null ? null : Number(current.unitPriceMicro) / 1_000_000, costEvidence: current.costEvidence,
    retainedFor: { modelId: view.model.modelId, kind: view.model.kind, protocol: view.model.protocol } };
}
export function hasRetainedPrice(model: ModelRow, price: ImportPriceDraft | undefined): boolean {
  return Boolean(price?.retainedFor && price.retainedFor.modelId === model.modelId
    && price.retainedFor.kind === model.kind && price.retainedFor.protocol === model.protocol);
}

export function importPriceIssue(model: ModelRow, price: ImportPriceDraft | undefined): string | null {
  if (!price?.configured) return model.enabled && !hasRetainedPrice(model, price) ? '启用前请填写这个模型的独立价格与成本说明' : null;
  if (!price.costEvidence.trim() || price.costEvidence.trim().length > 500) return '请填写 1—500 个字的成本说明';
  if (model.kind === 'TEXT') {
    if ([price.rateUncachedInput, price.rateOutput, price.rateCacheRead, price.rateCacheWrite]
      .some(value => value === null || !Number.isFinite(value) || value < 0)) return '请完整填写四项文字模型价格，可为 0';
  } else if (price.unitPrice === null || !Number.isFinite(price.unitPrice) || price.unitPrice < 0.000001) {
    return '每成功单位积分至少为 0.000001';
  }
  return null;
}

export function selectedPrices(models: ModelRow[], prices: ReadonlyMap<string, ImportPriceDraft>): ImportPrice[] {
  return models.flatMap<ImportPrice>(model => {
    const price = prices.get(model.modelId);
    const issue = importPriceIssue(model, price);
    if (issue) throw new Error(`${model.modelId}：${issue}`);
    if (!price?.configured) return [];
    const reason = catalogSaveReason;
    const common = { costEvidence: price.costEvidence.trim(), reason };
    // 校验已确保必填数值存在；逐项检查同时为 TypeScript 收窄类型。
    if (model.kind === 'TEXT') {
      const { rateUncachedInput, rateOutput, rateCacheRead, rateCacheWrite } = price;
      if (rateUncachedInput === null || rateOutput === null || rateCacheRead === null || rateCacheWrite === null) throw new Error('文字价格尚未填写完整');
      return [{ modelId: model.modelId, kind: model.kind, protocol: model.protocol,
        price: { ...common, rateUncachedInput, rateOutput, rateCacheRead, rateCacheWrite } }];
    }
    if (price.unitPrice === null) throw new Error('单位价格尚未填写');
    return [{ modelId: model.modelId, kind: model.kind, protocol: model.protocol,
      price: { ...common, unitPricePointsDecimal: price.unitPrice } }];
  });
}
