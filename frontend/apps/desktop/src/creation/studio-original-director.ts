import { buildOriginalDirectorRequest, decodeOriginalDirectorResponse, type OriginalDirectorInput, type OriginalDirectorRequest } from "./laoma-original-workflow";
import { parseScreenplay } from "./algorithms";
import { originalEditorFingerprint, validateOriginalStoryboardState, type OriginalStoryboardState } from "./original-storyboard-state";
import type { LaomaDirectorTemplate } from "./laoma-inference-settings";
import type { CreationShot } from "./types";
import type { StudioDocument } from "./studio-document";
import type { LaomaRawShot } from "./laoma-kernel.js";
import { ORIGINAL_STATIC_FRAME_CONTRACT, originalStaticFrames, validOriginalStaticFrameContract, type OriginalStaticFrameContract } from "./original-static-frames";

export interface FrozenOriginalDirectorRequest extends OriginalDirectorRequest {
  outputContract?: OriginalStaticFrameContract;
  sourceScript: string;
  sourceAssets: StudioDocument["assets"];
  sourceSettings: StudioDocument["settings"];
  sourceShots?: CreationShot[];
  input: OriginalDirectorInput;
}
export function portableOriginalTemplate(document: StudioDocument): boolean {
  const template = document.settings.inference?.template;
  return !!template && !["智能导演分镜", "短剧专用15秒分镜", "短剧专用30秒分镜"].includes(template);
}
const record = (value: unknown): value is Record<string, unknown> => !!value && typeof value === "object" && !Array.isArray(value);
/** JSON transports may reorder object keys; array order and prompt strings stay exact. */
export function sameOriginalSnapshot(left: unknown, right: unknown): boolean {
  const canonical = (value: unknown) => JSON.stringify(value, (_key, item: unknown) => record(item)
    ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
  return canonical(left) === canonical(right);
}
/** Validate a persisted original request before an uncertain submission can be replayed. */
export function validateFrozenOriginalDirectorRequest(value: unknown, expected: { projectId?: number; modelId?: number; requestKey?: string; sourceScript?: string } = {}):
  asserts value is FrozenOriginalDirectorRequest {
  if (!record(value) || value.version !== 1 || typeof value.template !== "string" || !value.template
    || typeof value.system !== "string" || !value.system || typeof value.content !== "string" || !value.content
    || typeof value.singleRequestKey !== "string" || !value.singleRequestKey || typeof value.modelId !== "string" || !value.modelId
    || value.outputContract !== undefined && !validOriginalStaticFrameContract(value.outputContract)
    || typeof value.sourceScript !== "string" || !value.sourceScript.trim() || value.sourceScript.length > 50000
    || !Array.isArray(value.sourceAssets) || !record(value.sourceSettings) || value.sourceShots!==undefined&&!Array.isArray(value.sourceShots) || !record(value.input) || !record(value.input.project)
    || value.input.chunk !== value.sourceScript || value.input.project.scriptText !== value.sourceScript
    || value.input.template !== value.template || value.input.modelId !== value.modelId || value.input.singleRequestKey !== value.singleRequestKey
    || !Array.isArray(value.input.project.characters) || !Array.isArray(value.input.project.scenes) || !Array.isArray(value.input.project.props)
    || expected.projectId !== undefined && value.input.project.id !== String(expected.projectId)
    || expected.modelId !== undefined && value.modelId !== String(expected.modelId)
    || expected.sourceScript !== undefined && value.sourceScript !== expected.sourceScript
    || expected.requestKey !== undefined && value.singleRequestKey !== expected.requestKey)
    throw Error("原始分镜冻结请求不完整或与本次任务不一致，原记录已保留");
}
export async function freezeOriginalDirectorRequest(document: StudioDocument, projectId: number, modelId: number, requestKey: string): Promise<FrozenOriginalDirectorRequest> {
  const source = JSON.parse(JSON.stringify(document)) as StudioDocument;
  if (!portableOriginalTemplate(source)) throw Error("当前模板需要专用分镜服务，不能用旧模板代替");
  const definitions = (kind: "character" | "scene" | "prop") => source.assets.filter(asset => asset.kind === kind).map(asset => ({
    id: asset.id, name: asset.name, description: asset.description, ...(asset.identityId ? { identityId: asset.identityId } : {}),
    ...(asset.lookStage ? { lookStage: asset.lookStage } : {}), ...(asset.lookEvidence ? { lookEvidence: asset.lookEvidence } : {}),
    ...(asset.voiceDescription ? { voiceDescription: asset.voiceDescription } : {}),
  }));
  const input: OriginalDirectorInput = { project: { id: String(projectId), scriptText: source.script,
    visualStyle: source.settings.visualStyle, characters: definitions("character"), scenes: definitions("scene"), props: definitions("prop") },
    chunk: source.script, duration: source.settings.inference!.preferredDuration,
    template: source.settings.inference!.template, modelId: String(modelId), singleRequestKey: requestKey,
    sourceScope: { source: source.script, start: 0, end: source.script.length }, previous: [] };
  const request = await buildOriginalDirectorRequest(input);
  return JSON.parse(JSON.stringify({ ...request, outputContract: ORIGINAL_STATIC_FRAME_CONTRACT, sourceScript: source.script, sourceAssets: source.assets,
    sourceSettings: source.settings, sourceShots:source.shots, input })) as FrozenOriginalDirectorRequest;
}

/** Native-to-display projection only; original semantic data is never rebuilt from the display. */
export function projectOriginalShots(document: StudioDocument, nativeShots: LaomaRawShot[], ids: string[], preserveExisting = false): CreationShot[] {
  if (ids.length !== nativeShots.length || ids.some(id => !id || id.length > 100) || new Set(ids).size !== ids.length)
    throw Error("原始镜头与编辑编号不一致，原草稿已保留");
  const beats = parseScreenplay(document.script).beats;
  return nativeShots.map((shot, index): CreationShot => {
    const id = ids[index]!, existing = preserveExisting ? document.shots.find(item => item.id === id) : undefined;
    if (existing) return { ...JSON.parse(JSON.stringify(existing)) as CreationShot, order: index + 1 };
    return { id, order: index + 1,
    title: shot.title, sceneName: shot.sceneName, visual: shot.visual, dialogue: shot.dialogue,
    ...(typeof shot.firstFramePrompt === "string" ? { firstFramePrompt: shot.firstFramePrompt } : {}),
    durationSeconds: shot.durationSeconds, characters: [...(shot.structuredPrompt?.characters ?? [])],
    characterLooks: Object.fromEntries((shot.structuredPrompt?.characterLooks ?? []).map(look => [look.character, look.assetName])),
    prompt: shot.prompt, shotSize: shot.timeline[0]?.shotSize, camera: shot.timeline[0]?.camera,
    transition: "rebuild", startState: shot.timeline[0]?.continuityState?.start ?? "",
    endState: shot.timeline.at(-1)?.continuityState?.end ?? "", sourceBeatIds: [],
    timeline: shot.timeline.map(piece => {
      const text = piece.dialogue || piece.verifiedSourceAction || piece.action;
      const beat = beats.find(item => text && item.text.includes(text));
      const start = beat ? beat.text.indexOf(text) : 0;
      return { startSeconds: piece.startSeconds, endSeconds: piece.endSeconds, dialogue: piece.dialogue ?? "", action: piece.action,
        ...(piece.speaker ? { speaker: piece.speaker } : {}), sourceBeatId: beat?.id ?? "", sourceStart: start, sourceEnd: beat ? start + text.length : 0,
        actionContinuation: piece.actionContinuation ?? false };
    }) };
  });
}

/** Display projection only. The untouched raw/packed snapshots remain authoritative. */
export async function applyOriginalDirectorResponse(document: StudioDocument, frozen: FrozenOriginalDirectorRequest, raw: string, taskId: number, revision: number) {
  validateFrozenOriginalDirectorRequest(frozen);
  const matches = () => document.script === frozen.sourceScript && sameOriginalSnapshot(document.assets, frozen.sourceAssets)
    && sameOriginalSnapshot(document.settings, frozen.sourceSettings)
    && (frozen.sourceShots===undefined||originalEditorFingerprint(document.shots)===originalEditorFingerprint(frozen.sourceShots));
  if (!matches()) throw Error("剧本、素材或模板已变化，原始分镜回复已保留");
  const result = await decodeOriginalDirectorResponse(frozen.input, raw, frozen);
  if (!matches()) throw Error("解码期间剧本、素材或模板已变化，原始分镜回复已保留");
  const beats = parseScreenplay(document.script).beats;
  const details = frozen.outputContract ? await originalStaticFrames(frozen.input, raw, frozen, result) : { prompts: new Map<number, string>(), warnings: [] };
  if (!matches()) throw Error("首帧核对期间草稿已变化，原始分镜回复已保留");
  const shots = projectOriginalShots(document, result.shots, result.shots.map((_shot, index) => `original-${taskId}-${index}`))
    .map((shot, index) => details.prompts.has(index) ? { ...shot, firstFramePrompt: details.prompts.get(index)! } : shot);
  const state: OriginalStoryboardState = { version: 1, sourceScript: frozen.sourceScript, sourceRevision: revision,
    template: frozen.template as LaomaDirectorTemplate, responseText: raw, rawShots: result.rawShots,
    packed: { version: 1, durationSeconds: result.durationSeconds, rawShots: result.rawShots, shots: result.shots },
    shotIds: shots.map(shot => shot.id), editorFingerprint: originalEditorFingerprint(shots) };
  validateOriginalStoryboardState(state);
  return { shots, beats, originalStoryboard: state, warnings: [...(result.notices ?? []).map(item => item.issue), ...details.warnings] };
}
