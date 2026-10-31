import { buildStoryboards, canCarryPreviousTail, parseScreenplay, validateDialogueCoverage } from "./algorithms";
import { splitCreationShot } from "./shot-editing";
import { readStudio, type StoryboardGroup, type StudioDocument } from "./studio-document";
import type { CreationShot, CreationTimelineBeat, ScriptBeat } from "./types";

const clone = <T>(value: T): T => value === undefined ? value : JSON.parse(JSON.stringify(value));
const sourceSignature = (shots: Pick<CreationShot, "timeline">[]) => JSON.stringify(shots.flatMap(shot => shot.timeline.map(beat => ({
  sourceBeatId: beat.sourceBeatId, sourceStart: beat.sourceStart, sourceEnd: beat.sourceEnd, actionContinuation: beat.actionContinuation,
}))));
const timelineSignature = (shot: CreationShot) => JSON.stringify({ duration: shot.durationSeconds, timeline: shot.timeline });
const union = (lists: (string[] | undefined)[]) => [...new Set(lists.flatMap(list => list ?? []))];
const clearResults = (shot: CreationShot): CreationShot => ({ ...shot, imageUrl: undefined, videoUrl: undefined,
  imageAssetId: undefined, videoAssetId: undefined, imageCandidateId: undefined, videoCandidateId: undefined, firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined,
  firstFrameSource: undefined, firstFrameSourceCandidateId: undefined });

function ready(document: StudioDocument): ScriptBeat[] {
  if (!document.script.trim() || document.script !== document.analysedScript || !document.beats.length)
    throw Error("请先识别当前剧本的角色、场景与物品");
  const canonical = parseScreenplay(document.script).beats;
  const signature = (beats: ScriptBeat[]) => JSON.stringify(beats.map(({ id, kind, text, speaker, sourceOrder }) => ({ id, kind, text, speaker, sourceOrder })));
  if (signature(canonical) !== signature(document.beats)) throw Error("原文依据已变化，请重新识别剧本");
  return document.beats;
}
function playable(shot: CreationShot, maxSeconds: number): CreationShot[] {
  if (shot.durationSeconds <= maxSeconds) return [shot];
  const count = Math.ceil(shot.durationSeconds / maxSeconds);
  if (shot.durationSeconds / count < 1) throw Error("当前模型时长无法在保留总时长的前提下拆分，请手动调整镜长");
  const output: CreationShot[] = []; let remaining = shot;
  for (let pieces = count; pieces > 1; pieces--) {
    const boundary = Math.round(remaining.durationSeconds / pieces * 10) / 10;
    const [first, rest] = splitCreationShot(remaining, boundary); output.push(first); remaining = rest;
  }
  output.push(remaining);
  if (output.some(item => item.durationSeconds < 1 || item.durationSeconds > maxSeconds + .001))
    throw Error("导演段落无法按当前模型时长拆分，原分镜未修改");
  return output;
}

/** Compatibility path for old flat drafts. New original-protocol drafts use laoma-kernel. */
export function buildDirectedStoryboards(document: StudioDocument, maxShotDurationSeconds = 60): { shots: CreationShot[]; groups: StoryboardGroup[] } {
  const source = readStudio(document), beats = ready(source), template = source.settings.storyboardTemplate ?? "SMART";
  if (!Number.isFinite(maxShotDurationSeconds) || maxShotDurationSeconds < 1) throw Error("视频模型时长能力无效");
  const limit = Math.min(60, Math.floor(maxShotDurationSeconds));
  const target = template === "FIXED_15" ? 15 : template === "FIXED_30" ? 30 : Math.min(source.settings.durationSeconds, limit);
  const logical = buildStoryboards(beats, { targetDurationSeconds: target });
  const shots: CreationShot[] = [], groups: StoryboardGroup[] = [];
  for (const [index, original] of logical.entries()) {
    // Photography is authored or model supplied. The original client never rotates
    // shot size, camera movement or angle by the index of a director block.
    const clips = playable(original, limit);
    for (const clip of clips) {
      clip.order = shots.length + 1;
      clip.title = template === "SMART" ? clip.title : `导演段 ${index + 1} · 镜头 ${clips.indexOf(clip) + 1}`;
      const previous = shots.at(-1);
      if (!previous || !canCarryPreviousTail(previous, clip)) clip.transition = "rebuild";
      shots.push(clip);
    }
    if (template !== "SMART") groups.push({ id: `director-${index + 1}-${original.id}`, title: `导演段 ${index + 1}`,
      targetDurationSeconds: target, shotIds: clips.map(clip => clip.id) });
  }
  if (shots.length > 300) throw Error("分镜超过300个，请按剧集拆分项目，原文未截断");
  const check = validateDialogueCoverage(beats, shots);
  if (!check.valid) throw Error(check.errors[0]);
  return { shots, groups };
}

/** A single durable undo snapshot; it never includes a recursive backup or rewrites the script. */
export function withStoryboardBackup(document: StudioDocument): StudioDocument {
  const source = readStudio(document);
  return readStudio({ ...source, storyboardBackup: { createdAt: new Date().toISOString(), script: source.script,
    sourceScript: source.storyboardSourceScript ?? "", shots: clone(source.shots), groups: clone(source.storyboardGroups),
    originalStoryboard: clone(source.originalStoryboard) } });
}
export function restoreStoryboardBackup(document: StudioDocument): StudioDocument {
  const source = readStudio(document), backup = source.storyboardBackup;
  if (!backup) throw Error("当前项目没有分镜备份");
  if (backup.script !== source.script) throw Error("备份属于其他剧本版本，请先恢复对应剧本再还原分镜");
  const next = withStoryboardBackup(source);
  return readStudio({ ...next, shots: clone(backup.shots), storyboardSourceScript: backup.sourceScript,
    storyboardGroups: clone(backup.groups), originalStoryboard: clone(backup.originalStoryboard) });
}

function sameSource(a: CreationTimelineBeat, b: CreationTimelineBeat) {
  if (a.sourceBeatId !== b.sourceBeatId) return false;
  if (a.sourceStart === a.sourceEnd || b.sourceStart === b.sourceEnd) return a.sourceStart === b.sourceStart;
  return a.sourceStart < b.sourceEnd && b.sourceStart < a.sourceEnd;
}

/** Repack verified source intervals; retain untouched shots and reject conflicting manual directions. */
export function repairStoryboards(document: StudioDocument, maxShotDurationSeconds = 60): StudioDocument {
  const source = readStudio(document); ready(source);
  if (source.storyboardSourceScript !== source.script) throw Error("当前分镜属于旧剧本，请先AI重排，原分镜已保留");
  const coverage = validateDialogueCoverage(source.beats, source.shots);
  if (!coverage.valid) throw Error(`原文校准未通过：${coverage.errors[0]}。请使用AI重排，原分镜未修改`);
  if (!Number.isFinite(maxShotDurationSeconds) || maxShotDurationSeconds < 1) throw Error("视频模型时长能力无效");
  const limit = Math.min(60, Math.floor(maxShotDurationSeconds));
  if (source.shots.some(shot => shot.durationSeconds > limit)) {
    const replacements = new Map<string, string[]>();
    const split = source.shots.flatMap(old => {
      const pieces = playable(clone(old), limit);
      const output = pieces.length === 1 ? pieces : pieces.map(piece => clearResults({ ...piece, id: crypto.randomUUID() }));
      replacements.set(old.id, output.map(item => item.id)); return output;
    }).map((shot, index) => ({ ...shot, order: index + 1 }));
    if (split.length > 300) throw Error("修复后的分镜超过300个，请按剧集拆分，原分镜未修改");
    let changed = false;
    for (const shot of split) {
      if (shot.transition === "rebuild") changed = false;
      changed ||= !source.shots.some(old => old.id === shot.id);
      if (changed) { shot.videoUrl = undefined; shot.videoAssetId = undefined; shot.videoCandidateId = undefined; }
    }
    const checked = validateDialogueCoverage(source.beats, split);
    if (!checked.valid) throw Error(checked.errors[0]);
    return readStudio({ ...withStoryboardBackup(source), shots: split, storyboardGroups: source.storyboardGroups?.map(group => ({ ...group,
      shotIds: group.shotIds.flatMap(id => replacements.get(id) ?? []) })).filter(group => group.shotIds.length) });
  }
  const { shots, groups } = buildDirectedStoryboards(source, maxShotDurationSeconds);
  const used = new Set<string>();
  const repaired = shots.map(next => {
    const contributors = source.shots.filter(old => old.timeline.some(a => next.timeline.some(b => sameSource(a, b))));
    const exact = source.shots.find(old => !used.has(old.id) && sourceSignature([old]) === sourceSignature([next]));
    if (exact) used.add(exact.id);
    if (exact && timelineSignature(exact) === timelineSignature(next)) return clone(exact);
    if (contributors.some(old => old.prompt?.trim()) && (!exact || contributors.length !== 1))
      throw Error("涉及手写补充要求的镜头需要调整结构，请先核对或清空对应补充要求，原分镜未修改");
    const linked = union(contributors.map(old => old.linkedAssetIds)), excluded = union(contributors.map(old => old.excludedAssetIds));
    if (linked.some(id => excluded.includes(id))) throw Error("相邻镜头的手动关联与排除素材冲突，原分镜未修改");
    if (new Set(contributors.map(old => old.episodeId ?? "")).size > 1) throw Error("不能将不同剧集的镜头合并，原分镜未修改");
    return clearResults({ ...(exact ? clone(exact) : next), id: crypto.randomUUID(), timeline: next.timeline,
      durationSeconds: next.durationSeconds, sourceBeatIds: next.sourceBeatIds, dialogue: next.dialogue,
      linkedAssetIds: linked, excludedAssetIds: excluded });
  }).map((shot, index) => ({ ...shot, order: index + 1 }));
  let chainChanged = false;
  for (const shot of repaired) {
    if (shot.transition === "rebuild") chainChanged = false;
    chainChanged ||= !source.shots.some(old => old.id === shot.id);
    if (chainChanged) { shot.videoUrl = undefined; shot.videoAssetId = undefined; shot.videoCandidateId = undefined; }
  }
  const byFreshId = new Map(shots.map((shot, index) => [shot.id, repaired[index]!.id]));
  const next = withStoryboardBackup(source);
  return readStudio({ ...next, shots: repaired, storyboardGroups: groups.map(group => ({ ...group,
    shotIds: group.shotIds.map(id => byFreshId.get(id)!) })), storyboardSourceScript: source.script });
}
