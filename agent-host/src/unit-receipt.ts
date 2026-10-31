import { open, readFile, rename, rm } from "node:fs/promises";
import path from "node:path";
import { parseUnitRequest, UNIT_ID_PATTERN, type UnitRequest, type UnitResult, type UnitRoute } from "./contracts.js";

/** 最小恢复信息；不保存模型密钥、提示词、图片或工具参数。单元令牌只用于内部回执。 */
export interface UnitReceipt {
  version: 1;
  unitId: string;
  unitToken: string;
  billingAccount: string;
  route: Pick<UnitRoute, "adapter" | "model" | "contextWindow" | "maxOutputTokens">;
  billingConfirmed: boolean;
  result: UnitResult | null;
}

export function createReceipt(req: UnitRequest): UnitReceipt {
  return {
    version: 1, unitId: req.unitId, unitToken: req.unitToken, billingAccount: req.billingAccount,
    route: { adapter: req.route.adapter, model: req.route.model,
      contextWindow: req.route.contextWindow, maxOutputTokens: req.route.maxOutputTokens },
    billingConfirmed: false, result: null,
  };
}

export async function saveReceipt(dir: string, receipt: UnitReceipt): Promise<void> {
  const temporary = path.join(dir, "receipt.json.tmp");
  const file = await open(temporary, "w", 0o600);
  try {
    await file.writeFile(JSON.stringify(receipt));
    await file.sync();
  } finally {
    await file.close();
  }
  await rename(temporary, path.join(dir, "receipt.json"));
}

export async function readReceipt(dir: string): Promise<UnitReceipt> {
  const raw: unknown = JSON.parse(await readFile(path.join(dir, "receipt.json"), "utf8"));
  if (!isRecord(raw) || raw.version !== 1 || typeof raw.billingConfirmed !== "boolean" || !isRecord(raw.route)) {
    throw new Error("单元恢复回执无效");
  }
  const request = parseUnitRequest({ ...raw, purpose: "CHAT", instructions: "", text: "", maxSteps: 1,
    route: { ...raw.route, baseUrl: "http://127.0.0.1:1", acceptsImages: false } });
  if (path.basename(dir) !== request.unitId) throw new Error("单元恢复目录与回执不符");
  const receipt = createReceipt(request);
  receipt.billingConfirmed = raw.billingConfirmed;
  const result = raw.result;
  if (result !== null) {
    if (!isRecord(result) || result.unitId !== request.unitId ||
      !["completed", "failed", "cancelled", "interrupted"].includes(String(result.status)) ||
      typeof result.finalText !== "string" || typeof result.cleaned !== "boolean" ||
      !(result.error === null || typeof result.error === "string") ||
      !(result.sdkRunId === null || typeof result.sdkRunId === "string")) throw new Error("单元结果回执无效");
    receipt.result = {
      unitId: request.unitId,
      status: result.status as UnitResult["status"],
      finalText: result.finalText, cleaned: result.cleaned, error: result.error, sdkRunId: result.sdkRunId,
    };
  }
  return receipt;
}

/** 所有递归清理必须在已校验的单元目录内。 */
export function unitDirectory(root: string, unitId: string): string {
  if (!UNIT_ID_PATTERN.test(unitId) || unitId.trim() !== unitId) throw new Error("非法单元标识");
  const dir = path.resolve(root, unitId);
  if (path.dirname(dir) !== path.resolve(root)) throw new Error("单元目录越界");
  return dir;
}

export async function removeUnitContent(dir: string): Promise<void> {
  for (const name of ["sdk", "workspace"]) {
    await rm(path.join(dir, name), { recursive: true, force: true, maxRetries: 5, retryDelay: 300 });
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
