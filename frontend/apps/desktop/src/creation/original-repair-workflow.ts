import { buildReorderPrompt, repairLocal, runReorder, type LaomaOriginalProject, type LaomaReorderReceipt, type LaomaReorderResult } from "./laoma-director-engine.js";
import { automaticAssetIds, buildDialogueUnits, buildSourcePlan, hasDirectorDesignPrefix, ORIGINAL_SHARED, parseSourceDialogue,
  parseStructuredShots, renderStructuredPrompt, type LaomaPersistedShot, type LaomaRawShot, type LaomaSourcePlan } from "./laoma-kernel.js";
import { originalEditorFingerprint, originalProjectionCurrent, validateOriginalStoryboardState, type OriginalStoryboardState } from "./original-storyboard-state";
import { projectOriginalShots, sameOriginalSnapshot } from "./studio-original-director";
import type { OriginalDirectorRequest } from "./laoma-original-workflow";
import type { StudioDocument } from "./studio-document";
import type { CreationShot } from "./types";

const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const message = (error: unknown) => error instanceof Error ? error.message : String(error);
const checks = ORIGINAL_SHARED as {
  Pl(plan: LaomaSourcePlan, shots: LaomaRawShot[]): unknown;
  wn(shots: LaomaRawShot[], context: Record<string, unknown>): void;
  Ja(shots: LaomaRawShot[], context: Record<string, unknown>): void;
  Nl(script: string, characters: string[]): unknown;
  Es(script: string, names: { characters: string[]; scenes: string[] }): unknown;
};

/** Native source comes exclusively from the original current/packed snapshots.
 * Only authoring IDs, explicit links, episode and actual media metadata come from
 * the display records. Scene/action/timing/structuredPrompt never do.
 */
export function originalRepairProject(document: StudioDocument, projectId: number): LaomaOriginalProject & { id: string } {
  const state = document.originalStoryboard;
  if (!state) throw Error("缺少原始分镜快照，不能从显示镜头猜测重排内容");
  validateOriginalStoryboardState(state);
  if (!originalProjectionCurrent(document)) throw Error("分镜显示内容已变化，请先核对原始快照；未从显示镜头重建原文");
  const definitions = (kind: "character" | "scene" | "prop") => document.assets.filter(asset => asset.kind === kind).map(asset => clone(asset));
  const project: LaomaOriginalProject & { id: string } = { id: String(projectId), scriptText: document.script,
    visualStyle: document.settings.visualStyle, characters: definitions("character"), scenes: definitions("scene"), props: definitions("prop"), storyboards: [] };
  project.storyboards = (state.currentShots ?? state.packed.shots).map((raw, index) => {
    const editor = document.shots[index]!, native = clone(raw) as LaomaPersistedShot;
    const override = (editor as unknown as { promptOverride?: unknown }).promptOverride;
    if (override !== undefined && override !== null && override !== false && override !== "")
      throw Error(`第${index + 1}镜存在完整提示词覆盖，未自动重排`);
    // Initial original plans are applied by LC with Zr(shot, template). Reproduce
    // that exact formatting step without changing nonempty original prompts.
    if (!native.prompt) native.prompt = renderStructuredPrompt(native, state.template);
    if (editor.prompt?.trim() && editor.prompt !== raw.prompt && editor.prompt !== native.prompt)
      throw Error(`第${index + 1}镜存在手工提示词，未自动重排`);
    native.id = state.shotIds[index]!;
    native.episodeId = editor.episodeId;
    native.imageUrl = editor.imageUrl ?? "";
    // A Vimix candidate ID is not an original upstream video task ID.
    native.videoTaskId = editor.videoUrl || editor.videoCandidateId ? native.videoTaskId ?? "" : "";
    native.referenceImages = clone(native.referenceImages ?? []);
    native.linkedAssetIds = clone(editor.linkedAssetIds ?? native.linkedAssetIds ?? []);
    native.excludedAssetIds = clone(editor.excludedAssetIds ?? native.excludedAssetIds ?? []);
    native.automaticAssetIds ??= automaticAssetIds(project, native);
    return native;
  });
  return project;
}

/** Original LC.G / RR / MR guard checks stored native prompt format. */
export function originalDirectorDesignLocked(project: LaomaOriginalProject): boolean {
  return project.storyboards.some(shot => hasDirectorDesignPrefix(shot.prompt));
}
function requireAutomaticReorderAllowed(project: LaomaOriginalProject, local: boolean): void {
  if (originalDirectorDesignLocked(project)) throw Error(local
    ? "这套模板已按15秒安排机位与节奏，可直接编辑本镜时间轴；自动重排会改变已有导演设计。"
    : "请直接编辑对应分镜；旧版自动重排会改变这套模板的导演设计。");
}

/** LC validation surrounding both hC and yC, with only its UI scheduling removed. */
function validateCurrentShots(project: LaomaOriginalProject, shots: LaomaPersistedShot[], duration: number): void {
  const characters = project.characters.map(asset => asset.name), source = project.scriptText;
  const cues = parseSourceDialogue(source, characters), plan = buildSourcePlan(source, characters, cues, buildDialogueUnits(cues, duration));
  const sourceActionProofs = checks.Pl(plan, shots);
  checks.wn(shots, { knownScenes: project.scenes.map(asset => asset.name), knownCharacters: characters,
    knownProps: project.props.map(asset => asset.name), propAssets: project.props });
  checks.Ja(shots, { source, characters, props: project.props.map(asset => asset.name), sourceCues: cues,
    requireState: true, sourceActionProofs, sourceScope: { source, start: 0, end: source.length },
    characterRelations: checks.Nl(source, characters), sourceSetupProofs: checks.Es(source, { characters, scenes: project.scenes.map(asset => asset.name) }) });
}

export interface OriginalRepairApplication {
  shots: CreationShot[];
  originalState: OriginalStoryboardState;
  nativeShots: LaomaPersistedShot[];
  /** Actual local media impacts are distinct from the original upstream task IDs. */
  localMediaAffectedShotIds: string[];
}
function materialize(document: StudioDocument, nativeShots: LaomaPersistedShot[]): OriginalRepairApplication {
  const ids = nativeShots.map(shot => shot.id), retained = new Set(ids);
  const shots = projectOriginalShots(document, nativeShots, ids, true);
  const originalState: OriginalStoryboardState = { ...clone(document.originalStoryboard!), currentShots: clone(nativeShots),
    shotIds: ids, editorFingerprint: originalEditorFingerprint(shots) };
  validateOriginalStoryboardState(originalState);
  return { shots, originalState, nativeShots: clone(nativeShots), localMediaAffectedShotIds: document.shots.filter(shot => !retained.has(shot.id)
    && (shot.imageUrl || shot.videoUrl || shot.imageCandidateId || shot.videoCandidateId || shot.firstFrameAssetId)).map(shot => shot.id) };
}

/** Original hC is local only. The caller must finish its real project/media backup
 * and recheck the live draft before applying this returned suggestion.
 */
export function repairOriginalStudioDocument(document: StudioDocument, duration = document.originalStoryboard?.packed.durationSeconds ?? 15,
  newId: () => string = () => crypto.randomUUID()): OriginalRepairApplication & { retained: number; changed: number } {
  const source = clone(document), project = originalRepairProject(source, 0);
  requireAutomaticReorderAllowed(project, true);
  const result = repairLocal(project, duration, newId);
  validateCurrentShots(project, result.shots, duration);
  for (const shot of result.shots) parseStructuredShots(JSON.stringify({ shots: [shot] }), duration, true);
  if (!result.changed) return { shots: source.shots, originalState: source.originalStoryboard!, nativeShots: result.shots,
    localMediaAffectedShotIds: [], retained: result.retained, changed: 0 };
  return { ...materialize(source, result.shots), retained: result.retained, changed: result.changed };
}

export interface OriginalReorderSource {
  sourceScript: string;
  sourceAssets: StudioDocument["assets"];
  sourceSettings: StudioDocument["settings"];
  sourceShots: CreationShot[];
  sourceOriginalState: OriginalStoryboardState;
}
export interface OriginalReorderInput {
  project: LaomaOriginalProject & { id: string };
  chunk: string;
  template: OriginalStoryboardState["template"];
  modelId: string;
  singleRequestKey: string;
  indices: number[];
  targetDurationSeconds: number;
}
export interface FrozenOriginalReorderRequest extends OriginalDirectorRequest, OriginalReorderSource {
  mode: "original-reorder-v1";
  attempt: 1 | 2;
  flowKey: string;
  targetShotIds: string[];
  priorResponses: string[];
  input: OriginalReorderInput;
}
export interface OriginalReorderContinuation extends OriginalReorderSource {
  mode: "original-reorder-v1";
  flowKey: string;
  input: OriginalReorderInput;
  targetShotIds: string[];
  priorResponses: string[];
}
export interface OriginalReorderOptions { projectId: number; modelId: number; requestKey: string; shotIds: string[]; signal?: AbortSignal }
type PendingMessage = { modelId: string; system: string; content: string };
type Evaluation = { status: "complete"; result: LaomaReorderResult; receipts: LaomaReorderReceipt[] }
  | { status: "waiting"; pending: PendingMessage; receipts: LaomaReorderReceipt[] }
  | { status: "failed"; error: string; receipts: LaomaReorderReceipt[] };

function assertCurrent(document: StudioDocument, source: OriginalReorderSource): void {
  if (document.script !== source.sourceScript || !sameOriginalSnapshot(document.assets, source.sourceAssets)
    || !sameOriginalSnapshot(document.settings, source.sourceSettings) || !sameOriginalSnapshot(document.shots, source.sourceShots)
    || !sameOriginalSnapshot(document.originalStoryboard, source.sourceOriginalState))
    throw Error("剧本、设定、分镜或媒体已变化，局部重排原请求和回包已保留");
}
function sourceSnapshot(document: StudioDocument): OriginalReorderSource {
  return { sourceScript: document.script, sourceAssets: clone(document.assets), sourceSettings: clone(document.settings),
    sourceShots: clone(document.shots), sourceOriginalState: clone(document.originalStoryboard!) };
}
function validKey(key: string): boolean { return /^[A-Za-z0-9_-]{8,64}$/.test(key); }
const record = (value: unknown): value is Record<string, unknown> => !!value && typeof value === "object" && !Array.isArray(value);
/** Synchronous envelope check. A second phase needs trusted parent identity and
 * must additionally pass validateOriginalReorderMessages before submission/application. */
export function validateFrozenOriginalReorderRequest(value: unknown,
  expected: { projectId?: number; modelId?: number; requestKey?: string; sourceScript?: string; parentTaskId?: number } = {}): asserts value is FrozenOriginalReorderRequest {
  try {
    const second=expected.parentTaskId!==undefined;
    if (second&&(!Number.isSafeInteger(expected.parentTaskId)||expected.parentTaskId! < 1))throw Error("invalid parent");
    if (!record(value) || value.version !== 1 || value.mode !== "original-reorder-v1" || value.attempt !== (second?2:1)
      || typeof value.singleRequestKey !== "string" || !validKey(value.singleRequestKey)
      || (second?value.singleRequestKey!==`original_reorder_2_${expected.parentTaskId}`:value.flowKey!==value.singleRequestKey)
      || typeof value.flowKey!=="string"||!validKey(value.flowKey)
      || typeof value.modelId !== "string" || !value.modelId || typeof value.template !== "string"
      || typeof value.system !== "string" || !value.system || typeof value.content !== "string" || !value.content
      || typeof value.sourceScript !== "string" || !value.sourceScript.trim() || value.sourceScript.length > 50000
      || !Array.isArray(value.sourceAssets) || !record(value.sourceSettings) || !Array.isArray(value.sourceShots)
      || !Array.isArray(value.targetShotIds) || !value.targetShotIds.length || value.targetShotIds.length > 8
      || value.targetShotIds.some(id => typeof id !== "string" || !id || id.length > 100)
      || new Set(value.targetShotIds).size !== value.targetShotIds.length || !Array.isArray(value.priorResponses) || value.priorResponses.length!==(second?1:0)
      ||value.priorResponses.some(raw=>typeof raw!=="string"||!raw.trim())
      || !record(value.input) || !record(value.input.project) || typeof value.input.project.id !== "string"
      || !/^\d+$/.test(value.input.project.id) || value.input.chunk !== value.sourceScript || value.input.project.scriptText !== value.sourceScript
      || value.input.modelId !== value.modelId || value.input.template !== value.template || value.input.singleRequestKey !== value.singleRequestKey
      || !Array.isArray(value.input.indices) || value.input.indices.length !== value.targetShotIds.length
      || value.input.indices.some(index => !Number.isSafeInteger(index) || Number(index) < 0 || Number(index) >= (value.sourceShots as unknown[]).length)
      || new Set(value.input.indices).size !== value.input.indices.length
      || expected.projectId !== undefined && value.input.project.id !== String(expected.projectId)
      || expected.modelId !== undefined && value.modelId !== String(expected.modelId)
      || expected.requestKey !== undefined && value.singleRequestKey !== expected.requestKey
      || expected.sourceScript !== undefined && value.sourceScript !== expected.sourceScript) throw Error("invalid");
    validateOriginalStoryboardState(value.sourceOriginalState);
    const state = value.sourceOriginalState;
    if (state.sourceScript !== value.sourceScript || state.template !== value.template
      || value.input.targetDurationSeconds !== state.packed.durationSeconds
      || !sameOriginalSnapshot(value.input.indices.map(index => state.shotIds[Number(index)]), value.targetShotIds)) throw Error("invalid");
    const document = { script: value.sourceScript, assets: value.sourceAssets, settings: value.sourceSettings,
      shots: value.sourceShots, originalStoryboard: value.sourceOriginalState } as unknown as StudioDocument;
    const project = originalRepairProject(document, Number(value.input.project.id));
    requireAutomaticReorderAllowed(project, false);
    if (!sameOriginalSnapshot(project, value.input.project)) throw Error("invalid");
    if(!second) {
      const original = buildReorderPrompt(project, value.input.indices as number[]);
      if (original.system !== value.system || original.content !== value.content) throw Error("invalid");
    }
  } catch { throw Error("原始局部重排冻结请求不完整或与本次任务不一致，原记录已保留"); }
}
/** Replay only saved text through the unchanged original yC; never calls a model. */
export async function validateOriginalReorderMessages(value:unknown,
  expected:{projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string;parentTaskId?:number}={},signal=new AbortController().signal):Promise<void> {
  validateFrozenOriginalReorderRequest(value,expected);
  if(value.attempt===1)return;
  const replay=await evaluate(value.input,value.priorResponses,signal);
  if(replay.status!=="waiting"||replay.pending.modelId!==value.modelId||replay.pending.system!==value.system||replay.pending.content!==value.content)
    throw Error("第二轮消息不属于原始修正流程，原请求和回包已保留");
}
async function evaluate(input: OriginalReorderInput, responses: string[], signal: AbortSignal, expected?: FrozenOriginalReorderRequest): Promise<Evaluation> {
  let receipts: LaomaReorderReceipt[] = [], ordinal = 0, pending: PendingMessage | undefined;
  const capture = new Error("ORIGINAL_REORDER_REQUEST_CAPTURED"), project = clone(input.project);
  try {
    const result = await runReorder({ project, indices: [...input.indices], modelId: input.modelId, signal,
      onReceipt: value => { receipts = clone(value); }, validate: shots => validateCurrentShots(project, shots, input.targetDurationSeconds) },
    async (modelId, system, content) => {
      const index = ordinal++;
      if (index < responses.length) {
        if (expected && index === expected.attempt - 1 && (expected.modelId !== modelId || expected.system !== system || expected.content !== content))
          throw Error("局部重排回包不属于冻结的原消息，原分镜已保留");
        return { content: responses[index]! };
      }
      pending = { modelId, system, content }; throw capture;
    });
    return { status: "complete", result, receipts };
  } catch (error) {
    if (error === capture && pending) return { status: "waiting", pending, receipts };
    if (signal.aborted) throw error;
    return { status: "failed", error: message(error), receipts };
  }
}

/** Freeze exactly one original yC phase. No payment or transport is performed. */
export async function buildOriginalReorderRequest(document: StudioDocument, options: OriginalReorderOptions,
  continuation?: OriginalReorderContinuation): Promise<FrozenOriginalReorderRequest> {
  if (!validKey(options.requestKey)) throw Error("局部重排请求标识无效，未提交");
  const source = clone(document), project = originalRepairProject(source, options.projectId);
  requireAutomaticReorderAllowed(project, false);
  let snapshot: OriginalReorderSource, input: OriginalReorderInput, targetShotIds: string[], priorResponses: string[], flowKey: string;
  if (continuation) {
    assertCurrent(source, continuation);
    if (continuation.input.project.id !== String(options.projectId) || continuation.input.modelId !== String(options.modelId)
      || !sameOriginalSnapshot(options.shotIds, continuation.targetShotIds) || options.requestKey === continuation.input.singleRequestKey
      || continuation.priorResponses.length !== 1) throw Error("二次重排范围、模型或请求标识不一致，未提交");
    snapshot = clone(continuation); input = { ...clone(continuation.input), singleRequestKey: options.requestKey };
    targetShotIds = [...continuation.targetShotIds]; priorResponses = [...continuation.priorResponses]; flowKey = continuation.flowKey;
  } else {
    if (!options.shotIds.length || options.shotIds.length > 8 || new Set(options.shotIds).size !== options.shotIds.length
      || options.shotIds.some(id => !source.originalStoryboard!.shotIds.includes(id))) throw Error("请选择1至8个不重复的原始分镜");
    const wanted = new Set(options.shotIds);
    targetShotIds = source.originalStoryboard!.shotIds.filter(id => wanted.has(id));
    const indices = targetShotIds.map(id => source.originalStoryboard!.shotIds.indexOf(id));
    snapshot = sourceSnapshot(source); priorResponses = []; flowKey = options.requestKey;
    input = { project, chunk: source.script, template: source.originalStoryboard!.template, modelId: String(options.modelId),
      singleRequestKey: options.requestKey, indices, targetDurationSeconds: source.originalStoryboard!.packed.durationSeconds };
  }
  const evaluation = await evaluate(input, priorResponses, options.signal ?? new AbortController().signal);
  if (evaluation.status === "failed") throw Error(evaluation.error);
  if (evaluation.status === "complete") throw Error("本次局部重排已完成，不再建立新任务");
  return clone({ ...snapshot, version: 1, mode: "original-reorder-v1", attempt: priorResponses.length + 1, flowKey,
    template: input.template, modelId: input.modelId, system: evaluation.pending.system, content: evaluation.pending.content,
    singleRequestKey: options.requestKey, targetShotIds, priorResponses, input }) as FrozenOriginalReorderRequest;
}

export type OriginalReorderOutcome = { status: "complete"; application: OriginalRepairApplication; repaired: number[]; mediaAffected: number[];
  receipts: LaomaReorderReceipt[]; acceptedShotIds: string[]; failedShotIds: string[] }
  | { status: "retry"; continuation: OriginalReorderContinuation; receipts: LaomaReorderReceipt[]; error: string;
    acceptedShotIds: string[]; failedShotIds: string[] }
  | { status: "failed"; receipts: LaomaReorderReceipt[]; error: string; acceptedShotIds: string[]; failedShotIds: string[] };

/** Replays only saved responses through original yC. A retry is a suggestion;
 * the caller must provide a shared total-budget authorization before phase two.
 */
export async function decodeOriginalReorderResponse(document: StudioDocument, frozen: FrozenOriginalReorderRequest, rawText: string,
  signal: AbortSignal = new AbortController().signal): Promise<OriginalReorderOutcome> {
  assertCurrent(document, frozen);
  if (frozen.mode !== "original-reorder-v1" || ![1, 2].includes(frozen.attempt) || frozen.priorResponses.length !== frozen.attempt - 1
    || frozen.input.singleRequestKey !== frozen.singleRequestKey || frozen.modelId !== frozen.input.modelId || frozen.template !== frozen.input.template
    || !sameOriginalSnapshot(originalRepairProject(document, Number(frozen.input.project.id)), frozen.input.project))
    throw Error("局部重排原始输入快照不一致，原分镜已保留");
  const responses = [...frozen.priorResponses, rawText], evaluation = await evaluate(frozen.input, responses, signal, frozen);
  assertCurrent(document, frozen);
  if (evaluation.status === "complete") {
    const oldIds = new Set(frozen.input.project.storyboards.map(shot => shot.id));
    const native = evaluation.result.shots.map((shot, index) => oldIds.has(shot.id) ? shot : { ...shot, id: `original-reorder-${frozen.flowKey}-${index}` });
    if (new Set(native.map(shot => shot.id)).size !== native.length) throw Error("局部重排编辑编号冲突，原分镜已保留");
    return { status: "complete", application: materialize(document, native), repaired: evaluation.result.repaired,
      mediaAffected: evaluation.result.mediaAffected, receipts: evaluation.receipts, acceptedShotIds: [...frozen.targetShotIds], failedShotIds: [] };
  }
  if (evaluation.status === "waiting") {
    // The next exact original request identifies which tasks remain. Successful
    // candidates stay in the original transcript and are replayed without fees.
    const tasks = (JSON.parse(evaluation.pending.content) as { tasks?: { shot: number }[] }).tasks ?? [];
    const failedShotIds = tasks.map(task => frozen.input.project.storyboards[task.shot - 1]!.id);
    return { status: "retry", continuation: { ...sourceSnapshot(document), mode: "original-reorder-v1", flowKey: frozen.flowKey,
      input: clone(frozen.input), targetShotIds: [...frozen.targetShotIds], priorResponses: responses }, receipts: evaluation.receipts,
      error: evaluation.receipts.at(-1)?.validationError ?? "局部重排未通过原校验", failedShotIds,
      acceptedShotIds: frozen.targetShotIds.filter(id => !failedShotIds.includes(id)) };
  }
  return { status: "failed", receipts: evaluation.receipts, error: evaluation.error, acceptedShotIds: [], failedShotIds: [...frozen.targetShotIds] };
}
