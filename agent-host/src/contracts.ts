/** Spring Boot ↔ 宿主的内部契约。所有入站 JSON 先作为 unknown 校验后再使用。 */

export type UnitPurpose = "CHAT" | "ANALYSIS" | "DISTILL" | "VIDEO_REVIEW" | "STUDIO";
export type TextAdapter = "openai-completions" | "openai-responses" | "anthropic-messages";

export interface UnitRoute {
  readonly adapter: TextAdapter;
  readonly model: string;
  readonly baseUrl: string;
  readonly apiKeyEnv: string | null;
  readonly apiKey: string | null;
  readonly acceptsImages: boolean;
  readonly reasoningEffort: string | null;
  readonly supportedReasoningEfforts: readonly string[];
  readonly contextWindow: number;
  readonly maxOutputTokens: number;
  readonly isDev: boolean;
}

export interface UnitImage {
  readonly name: string;
  readonly mimeType: string;
  readonly base64: string;
}

/** 后端按规则版本生成的 SKILL.md；只接受 creator- 前缀名称，正文 frontmatter 名称必须一致。 */
export interface InlineSkill {
  readonly name: string;
  readonly source: string;
}

export const INLINE_SKILL_NAME = /^(?:creator|reference)-[a-z0-9-]{3,56}$/;
export const INLINE_SKILL_MAX_BYTES = 64 * 1024;
const INLINE_SKILL_MAX_COUNT = 2;
export const UNIT_ID_PATTERN = /^[A-Za-z0-9_-]{8,64}$/;
export const UNIT_IMAGE_LIMIT = 20;

export interface UnitRequest {
  readonly unitId: string;
  readonly unitToken: string;
  readonly billingAccount: string;
  readonly purpose: UnitPurpose;
  readonly route: UnitRoute;
  readonly instructions: string;
  readonly text: string;
  /** Backend-owned Studio JSON contract, executed by the SDK's native output tool. */
  readonly outputSchema?: Record<string, unknown>;
  readonly images: readonly UnitImage[];
  readonly skillNames: readonly string[];
  readonly inlineSkills: readonly InlineSkill[];
  readonly tools: readonly string[];
  readonly maxSteps: number;
}

export type UnitStatus = "completed" | "failed" | "cancelled" | "interrupted";

export interface ChatStreamSnapshot {
  readonly sequence: number;
  readonly messages: readonly { readonly sdkMessageId: string; readonly text: string }[];
  readonly progressText: string | null;
  readonly process?: ChatPublicProcess;
}

export interface ChatProcessActivity {
  readonly id: string;
  readonly label: string;
  readonly status: "RUNNING" | "DONE" | "FAILED";
  /** Phase start offset from this process observer's monotonic origin. */
  readonly elapsedMs: number;
}

export interface ChatDraftShot {
  readonly shotNo: number;
  readonly durationSec: number | null;
  readonly visual: string;
  readonly action: string;
  readonly copy: string;
  readonly subtitle: string;
  readonly audioNote: string;
  readonly state: "WRITING" | "SAVED";
}

export interface ChatPublicProcess {
  readonly activities: readonly ChatProcessActivity[];
  readonly draft: null | {
    readonly title: string | null;
    readonly targetDurationSec: number | null;
    readonly savedShots: number;
    readonly durationSec: number;
    readonly complete: boolean;
    readonly shots: readonly ChatDraftShot[];
  };
}

export interface UnitResult {
  readonly unitId: string;
  readonly status: UnitStatus;
  readonly finalText: string;
  readonly error: string | null;
  readonly sdkRunId: string | null;
  readonly cleaned: boolean;
}

export class ContractError extends Error {}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function str(record: Record<string, unknown>, key: string, max = 200_000): string {
  const value = record[key];
  if (typeof value !== "string" || value.length > max) throw new ContractError(`字段 ${key} 无效`);
  return value;
}

function optStr(record: Record<string, unknown>, key: string): string | null {
  const value = record[key];
  if (value === undefined || value === null) return null;
  if (typeof value !== "string") throw new ContractError(`字段 ${key} 无效`);
  return value;
}

function strArray(record: Record<string, unknown>, key: string): string[] {
  const value = record[key];
  if (value === undefined || value === null) return [];
  if (!Array.isArray(value) || !value.every((v) => typeof v === "string")) {
    throw new ContractError(`字段 ${key} 无效`);
  }
  return value as string[];
}

function int(record: Record<string, unknown>, key: string, min: number, max: number): number {
  const value = record[key];
  if (typeof value !== "number" || !Number.isInteger(value) || value < min || value > max) {
    throw new ContractError(`字段 ${key} 无效`);
  }
  return value;
}

function inlineSkills(record: Record<string, unknown>): InlineSkill[] {
  const value = record.inlineSkills;
  if (value === undefined || value === null) return [];
  if (!Array.isArray(value) || value.length > INLINE_SKILL_MAX_COUNT) throw new ContractError("inlineSkills 无效");
  return value.map((item) => {
    if (!isRecord(item)) throw new ContractError("inlineSkills 无效");
    const name = str(item, "name", 64);
    const source = str(item, "source", INLINE_SKILL_MAX_BYTES);
    if (!INLINE_SKILL_NAME.test(name)) throw new ContractError("规则 Skill 名称无效");
    if (Buffer.byteLength(source, "utf8") > INLINE_SKILL_MAX_BYTES) throw new ContractError("规则 Skill 超出大小上限");
    // 只接受后端生成的规则 Skill：frontmatter 首行即同名 name（能力声明在安装后校验）
    const head = /^---\r?\nname: ([^\r\n]*)\r?\n/.exec(source);
    if (head?.[1] !== name) {
      throw new ContractError("规则 Skill 内容与名称不符");
    }
    return { name, source };
  });
}

const ADAPTERS: readonly TextAdapter[] = ["openai-completions", "openai-responses", "anthropic-messages"];
const PURPOSES: readonly UnitPurpose[] = ["CHAT", "ANALYSIS", "DISTILL", "VIDEO_REVIEW", "STUDIO"];

function outputSchema(raw: Record<string, unknown>, purpose: string): Record<string, unknown> | undefined {
  const value = raw.outputSchema;
  if (value === undefined || value === null) return undefined;
  if (purpose !== "STUDIO" || !isRecord(value) || value.type !== "object") throw new ContractError("outputSchema 仅接受工坊对象结构");
  let serialized: string;
  try { serialized = JSON.stringify(value); } catch { throw new ContractError("outputSchema 必须是 JSON 对象"); }
  if (Buffer.byteLength(serialized, "utf8") > 64 * 1024) throw new ContractError("outputSchema 超出大小上限");
  const visit = (item: unknown, depth: number): void => {
    if (depth > 32) throw new ContractError("outputSchema 超出嵌套上限");
    if (item === null || typeof item !== "object") return;
    if (!Array.isArray(item)) {
      const object = item as Record<string, unknown>;
      if (object.$async === true || typeof object.$ref === "string" && !object.$ref.startsWith("#"))
        throw new ContractError("outputSchema 不允许异步或外部引用");
    }
    for (const child of Object.values(item)) visit(child, depth + 1);
  };
  // Snapshot the contract; SDK performs the complete schema validation before execution.
  const checked = JSON.parse(serialized) as Record<string, unknown>;
  visit(checked, 0);
  return checked;
}

export function parseUnitRequest(raw: unknown): UnitRequest {
  if (!isRecord(raw)) throw new ContractError("请求体必须是对象");
  const unitId = str(raw, "unitId", 64);
  if (!UNIT_ID_PATTERN.test(unitId) || unitId.trim() !== unitId) throw new ContractError("非法单元标识");
  const routeRaw = raw.route;
  if (!isRecord(routeRaw)) throw new ContractError("缺少 route");
  const adapter = str(routeRaw, "adapter");
  if (!ADAPTERS.includes(adapter as TextAdapter)) throw new ContractError("不支持的文本协议");
  const purpose = str(raw, "purpose");
  const billingAccount = str(raw, "billingAccount", 100);
  if (!/^user:[A-Za-z0-9_-]{1,80}$/.test(billingAccount) || billingAccount.trim() !== billingAccount) throw new ContractError("计费账户无效");
  if (!PURPOSES.includes(purpose as UnitPurpose)) throw new ContractError("不支持的单元用途");
  const imagesRaw = raw.images;
  const images: UnitImage[] = [];
  if (imagesRaw !== undefined && imagesRaw !== null && (!Array.isArray(imagesRaw) || imagesRaw.length > UNIT_IMAGE_LIMIT)) {
    throw new ContractError(`images 必须是最多 ${UNIT_IMAGE_LIMIT} 张图片的数组`);
  }
  if (Array.isArray(imagesRaw)) {
    for (const item of imagesRaw) {
      if (!isRecord(item)) throw new ContractError("images 无效");
      images.push({ name: str(item, "name", 180), mimeType: str(item, "mimeType", 60), base64: str(item, "base64", 8_000_000) });
    }
  }
  return {
    unitId,
    unitToken: str(raw, "unitToken", 128),
    billingAccount,
    purpose: purpose as UnitPurpose,
    route: {
      adapter: adapter as TextAdapter,
      model: str(routeRaw, "model", 200),
      baseUrl: str(routeRaw, "baseUrl", 500),
      apiKeyEnv: optStr(routeRaw, "apiKeyEnv"),
      apiKey: modelKey(routeRaw),
      acceptsImages: routeRaw.acceptsImages === true,
      reasoningEffort: optStr(routeRaw, "reasoningEffort"),
      supportedReasoningEfforts: strArray(routeRaw, "supportedReasoningEfforts"),
      contextWindow: int(routeRaw, "contextWindow", 512, 10_000_000),
      maxOutputTokens: int(routeRaw, "maxOutputTokens", 64, 1_000_000),
      isDev: routeRaw.isDev === true,
    },
    instructions: str(raw, "instructions", 100_000),
    text: str(raw, "text", 100_000),
    outputSchema: outputSchema(raw, purpose),
    images,
    skillNames: strArray(raw, "skillNames"),
    inlineSkills: inlineSkills(raw),
    tools: strArray(raw, "tools"),
    maxSteps: int(raw, "maxSteps", 1, 64),
  };
}

function modelKey(route: Record<string, unknown>): string | null {
  const value = optStr(route, "apiKey");
  if (value && (value.length > 4096 || /[\r\n]/.test(value))) throw new ContractError("模型凭据格式无效");
  return value;
}
