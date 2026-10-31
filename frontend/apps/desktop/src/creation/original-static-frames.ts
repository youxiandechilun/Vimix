import { packStoryboards, ORIGINAL_SHARED, type LaomaRawShot } from "./laoma-kernel.js";
import { decodeOriginalDirectorResponse, type OriginalDirectorInput, type OriginalDirectorRequest } from "./laoma-original-workflow";
import type { LaomaOriginalResult } from "./laoma-director-engine.js";

export const ORIGINAL_STATIC_FRAME_CONTRACT = { kind: "vimix-original-shot-details", version: 1 } as const;
export type OriginalStaticFrameContract = typeof ORIGINAL_STATIC_FRAME_CONTRACT;
const record = (value: unknown): value is Record<string, unknown> => !!value && typeof value === "object" && !Array.isArray(value);
export function validOriginalStaticFrameContract(value: unknown): value is OriginalStaticFrameContract {
  return record(value) && Object.keys(value).length === 2 && value.kind === ORIGINAL_STATIC_FRAME_CONTRACT.kind && value.version === 1;
}
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const canonical = (value: unknown): string => JSON.stringify(value, (_key, item: unknown) => record(item)
  ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
const warning = "部分静态首帧描述无法核实与编排起点的对应关系，已保留原始起点，请核对首帧。";
interface Atom { shot: number; beat: number; first: boolean }
interface FrameDetails { prompts: Map<number, string>; warnings: string[] }
const equalNames = (left: string[] = [], right: string[] = []) => canonical([...left].sort()) === canonical([...right].sort());
function sameStart(raw: LaomaRawShot, packed: LaomaRawShot): boolean {
  const before = raw.timeline[0], after = packed.timeline[0];
  return !!before && !!after && !after.actionContinuation && raw.sceneName === packed.sceneName
    && equalNames(raw.structuredPrompt?.characters, packed.structuredPrompt?.characters)
    && canonical(before.continuityState?.start) === canonical(after.continuityState?.start)
    && before.action === after.action && before.verifiedSourceAction === after.verifiedSourceAction
    && before.speaker === after.speaker && (before.dialogue ?? "").startsWith(after.dialogue ?? "");
}

/** Apply only after both equivalent replays have proved these provenance tables. */
export function projectOriginalFrameSources(rawShots: LaomaRawShot[], packedShots: LaomaRawShot[], sourceIndices: number[],
  sources: number[][], atoms: Atom[][], details: Map<number, string>): FrameDetails {
  const seen = new Set<number>(), applied = new Set<number>(), prompts = new Map<number, string>();
  for (const [index, rawSources] of sources.entries()) {
    const first = atoms[index]?.[0], origin = first ? sourceIndices[first.shot] : undefined;
    const fresh = origin !== undefined && !seen.has(origin);
    // Consume every contributing source, including later sources in a merged
    // shot. Its next continuation can never masquerade as that source's start.
    for (const source of rawSources) { const original = sourceIndices[source]; if (original !== undefined) seen.add(original); }
    if (!first || first.beat !== 0 || !first.first || !fresh || origin === undefined || !details.has(origin)
      || !rawShots[first.shot] || !packedShots[index] || !sameStart(rawShots[first.shot]!, packedShots[index]!)) continue;
    prompts.set(index, details.get(origin)!); applied.add(origin);
  }
  return { prompts, warnings: applied.size === details.size && prompts.size === packedShots.length ? [] : [warning] };
}

/** Verify optional authoring details outside the immutable original decoder and snapshots.
 * Only an equivalent, bounded offline replay may establish provenance. No transport is used.
 */
export async function originalStaticFrames(input: OriginalDirectorInput, response: string, expected: OriginalDirectorRequest,
  result: LaomaOriginalResult): Promise<FrameDetails> {
  const empty = (): FrameDetails => ({ prompts: new Map(), warnings: [warning] });
  try {
    const parse = (ORIGINAL_SHARED as { ct(text: string): unknown }).ct;
    const body = parse(response);
    if (!record(body) || !Array.isArray(body.shots) || !body.shots.length || body.shots.length > 300
      || !Array.isArray(body.vimixShotDetails) || !body.vimixShotDetails.length || body.vimixShotDetails.length > body.shots.length) return empty();
    const details = new Map<number, string>();
    for (const item of body.vimixShotDetails) {
      if (!record(item) || Object.keys(item).length !== 2 || !Number.isSafeInteger(item.sourceShotIndex)
        || Number(item.sourceShotIndex) < 1 || Number(item.sourceShotIndex) > body.shots.length
        || typeof item.firstFramePrompt !== "string" || !item.firstFramePrompt.trim() || item.firstFramePrompt.length > 2000
        || details.has(Number(item.sourceShotIndex) - 1)) return empty();
      details.set(Number(item.sourceShotIndex) - 1, item.firstFramePrompt);
    }
    // A unique shadow tag tracks source identity through original repairs. It is
    // never written into the real reply, frozen request, raw shots or packed shots.
    const prefix = `__VIMIX_SOURCE_${crypto.randomUUID().replace(/-/g, "")}__`;
    if (response.includes(prefix)) return empty();
    const tags = body.shots.map((_shot, index) => `${prefix}${index}__`), shadow = clone(body);
    const titleKey = input.template === "短剧15秒分镜专用" ? "t" : "title";
    for (const [index, shot] of (shadow.shots as unknown[]).entries()) {
      if (!record(shot)) return empty();
      shot[titleKey] = tags[index]! + (typeof shot[titleKey] === "string" ? shot[titleKey] : "");
    }
    const replay = await decodeOriginalDirectorResponse(input, JSON.stringify(shadow), expected);
    const strip = (value: unknown) => JSON.parse(tags.reduce((text, tag) => text.replaceAll(tag, ""), JSON.stringify(value)));
    if (canonical(strip(replay)) !== canonical(result)) return empty();
    const sourceIndices = replay.rawShots.map(shot => tags.findIndex(tag => shot.title.startsWith(tag)));
    if (sourceIndices.some(index => index < 0)) return empty();
    const sources: number[][] = [], atoms: Atom[][] = [];
    const packed = packStoryboards(clone(result.rawShots), result.durationSeconds, undefined, false,
      indices => sources.push(indices), { render: (items: Atom[], _raw: LaomaRawShot[], shot: LaomaRawShot) => {
        atoms.push(items.map(({ shot, beat, first }) => ({ shot, beat, first }))); return shot;
      } });
    if (canonical(packed.shots) !== canonical(result.shots) || sources.length !== result.shots.length || atoms.length !== sources.length) return empty();
    const projection = projectOriginalFrameSources(result.rawShots, result.shots, sourceIndices, sources, atoms, details);
    if (details.size < body.shots.length && !projection.warnings.length) projection.warnings.push(warning);
    return projection;
  } catch { return empty(); }
}
