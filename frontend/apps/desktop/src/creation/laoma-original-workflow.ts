import { parseDirector15, parseLegacy, type LaomaOriginalInferenceInput, type LaomaOriginalResult,
  type LaomaOriginalTransport, type LaomaOriginalTransportOptions } from "./laoma-director-engine.js";
import { LAOMA_DIRECTOR_TEMPLATES, specialTemplateId } from "./laoma-inference-settings";

export type OriginalDirectorInput = Omit<LaomaOriginalInferenceInput, "signal" | "recovery"> & { signal?: AbortSignal };
export interface OriginalDirectorRequest {
  version: 1;
  template: string;
  modelId: string;
  system: string;
  content: string;
  singleRequestKey: string;
  maxOutputTokens?: number;
}

function canonicalInput(input: OriginalDirectorInput): LaomaOriginalInferenceInput {
  if (specialTemplateId(input.template) || input.template === "智能导演分镜")
    throw Error("当前模板需要原分段服务协议，不能使用旧模板请求替代");
  if (!(LAOMA_DIRECTOR_TEMPLATES as readonly string[]).includes(input.template)) throw Error("分镜模板无效，未发送");
  if (!input.singleRequestKey) throw Error("缺少任务编号，未提交");
  // The persisted request is JSON data. Materialize it before entering the exact
  // engine because Vue wraps restored job snapshots in proxies that native
  // structuredClone (used by the original engine) cannot clone.
  const serialized = JSON.parse(JSON.stringify({ ...input, signal: undefined })) as OriginalDirectorInput;
  return { ...serialized, previous: serialized.previous ?? [],
    precedingScript: serialized.precedingScript ?? "", precedingSource: serialized.precedingSource ?? serialized.precedingScript ?? "",
    requireContinuity: serialized.requireContinuity ?? true, requireSourceActions: serialized.requireSourceActions ?? true,
    signal: input.signal ?? new AbortController().signal, recovery: new Map() };
}
function drive(input: LaomaOriginalInferenceInput, transport: LaomaOriginalTransport): Promise<LaomaOriginalResult> {
  return input.template === "短剧15秒分镜专用" ? parseDirector15(input, transport) : parseLegacy(input, transport, 0, { remaining: 1 });
}

/** Capture the exact original driver's single request without dispatching it. */
export async function buildOriginalDirectorRequest(input: OriginalDirectorInput): Promise<OriginalDirectorRequest> {
  const source = canonicalInput(input), captured = { request: undefined as OriginalDirectorRequest | undefined };
  const capturedRequest = new Error("ORIGINAL_REQUEST_CAPTURED");
  try {
    await drive(source, async (modelId, system, content, options) => {
      captured.request = { version: 1, template: source.template, modelId, system, content,
        singleRequestKey: source.singleRequestKey, ...(options?.maxOutputTokens ? { maxOutputTokens: options.maxOutputTokens } : {}) };
      throw capturedRequest;
    });
  } catch (error) { if (error !== capturedRequest) throw error; }
  if (!captured.request) throw Error("原分镜请求未建立，未提交");
  return captured.request;
}

/** Replay one immutable response through the original parser/repairs/packing checks. */
export async function decodeOriginalDirectorResponse(input: OriginalDirectorInput, rawText: string,
  expectedRequest?: OriginalDirectorRequest): Promise<LaomaOriginalResult> {
  const source = canonicalInput(input);
  let consumed = false;
  const transport: LaomaOriginalTransport = async (modelId: string, system: string, content: string, options?: LaomaOriginalTransportOptions) => {
    if (consumed) throw Error("原回包校验未通过，未调用新任务或重复使用回包");
    if (expectedRequest && (expectedRequest.template !== source.template || expectedRequest.modelId !== modelId ||
      expectedRequest.system !== system || expectedRequest.content !== content || expectedRequest.singleRequestKey !== options?.singleRequestKey))
      throw Error("当前剧本或模板与冻结的原请求不一致，原回包未覆盖草稿");
    consumed = true; return { content: rawText };
  };
  return drive(source, transport);
}
