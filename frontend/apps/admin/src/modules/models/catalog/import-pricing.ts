import type { ModelKind, ModelRow, ModelView, PriceInput } from '../types';
import { unitPriceIssue } from '../local-speech-price';

export interface ImportPriceDraft {
  configured: boolean;
  rateUncachedInput: number | null; rateOutput: number | null;
  rateCacheRead: number | null; rateCacheWrite: number | null;
  unitPrice: number | null;
  retainedFor?: { modelId: string; kind: ModelKind; protocol: string };
}
export interface ImportPrice { modelId: string; kind: ModelKind; protocol: string; price: PriceInput }
export const catalogSaveReason = '管理后台批量保存模型独立配置';

export function blankImportPrice(): ImportPriceDraft {
  return { configured: false, rateUncachedInput: null, rateOutput: null, rateCacheRead: null,
    rateCacheWrite: null, unitPrice: null };
}

export function retainedImportPrice(view: ModelView, now = Date.now()): ImportPriceDraft {
  const current = view.prices.find(row => row.enabled && Date.parse(row.effectiveAt) <= now);
  if (!current) return blankImportPrice();
  return { configured: false, rateUncachedInput: current.rateUncachedInput, rateOutput: current.rateOutput,
    rateCacheRead: current.rateCacheRead, rateCacheWrite: current.rateCacheWrite,
    unitPrice: current.unitPriceMicro === null ? null : Number(current.unitPriceMicro) / 1_000_000,
    retainedFor: { modelId: view.model.modelId, kind: view.model.kind, protocol: view.model.protocol } };
}
export function hasRetainedPrice(model: ModelRow, price: ImportPriceDraft | undefined): boolean {
  return Boolean(price?.retainedFor && price.retainedFor.modelId === model.modelId
    && price.retainedFor.kind === model.kind && price.retainedFor.protocol === model.protocol);
}

export function importPriceIssue(model: ModelRow, price: ImportPriceDraft | undefined, providerBaseUrl?: string | null): string | null {
  if (!price?.configured) return model.enabled && !hasRetainedPrice(model, price) ? '启用前请填写这个模型的独立价格' : null;
  if (model.kind === 'TEXT') {
    if ([price.rateUncachedInput, price.rateOutput, price.rateCacheRead, price.rateCacheWrite]
      .some(value => value === null || !Number.isFinite(value) || value < 0)) return '请完整填写四项文字模型价格，可为 0';
  } else {
    // 新候选的行内 URL 不作为供应商凭据来源；只有实际供应商地址能放行免费配音。
    return unitPriceIssue(model, price.unitPrice, providerBaseUrl === undefined ? (model.id > 0 ? model.baseUrl : null) : providerBaseUrl);
  }
  return null;
}

export function selectedPrices(models: ModelRow[], prices: ReadonlyMap<string, ImportPriceDraft>, providerBaseUrl?: string | null): ImportPrice[] {
  return models.flatMap<ImportPrice>(model => {
    const price = prices.get(model.modelId);
    const issue = importPriceIssue(model, price, providerBaseUrl);
    if (issue) throw new Error(`${model.modelId}：${issue}`);
    if (!price?.configured) return [];
    const reason = catalogSaveReason;
    const common = { reason };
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
