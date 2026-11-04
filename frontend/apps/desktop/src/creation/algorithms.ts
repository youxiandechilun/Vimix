import type {
  CreationAsset, CreationShot, CreationTimelineBeat, DialogueValidation,
  ImagePromptInput, ScreenplayParseResult, ScriptBeat, ShotAssetBinding, StoryboardBuildOptions,
} from "./types";
import { resolveScriptStylePrompt } from "./visual-presets";

const normalized = (value: string) => value.normalize("NFKC").trim().toLowerCase();
const unique = <T>(values: T[]) => [...new Set(values)];
const sortedNames = (names: string[]) => unique(names.map(normalized).filter(Boolean)).sort();
const sameNames = (a: string[], b: string[]) => JSON.stringify(sortedNames(a)) === JSON.stringify(sortedNames(b));
const spokenCharacter = (character: string) => /[\p{L}\p{N}]/u.test(character);
const spokenCount = (text: string) => Array.from(text).filter(spokenCharacter).length;
const roundTick = (value: number) => Math.round(value * 10);
const naturalBoundary = /[，。！？；：,.!?;:\n]/u;

/** Prompt compilation is local and deterministic; it never calls a paid model. */
export function compileImagePrompt(input: ImagePromptInput): string {
  const parts = [input.description.trim() || "根据参考图片进行创作", input.style, input.composition, input.lighting,
    input.avoidText ? "画面中不添加文字、字幕或水印" : ""];
  const result = parts.map(part => part?.trim()).filter(Boolean).join("\n");
  if (result.length > 4000) throw new Error("组合后的图片描述超过 4000 字符，请缩短描述或风格设置");
  return result;
}

/** A small rules-based writing helper, deliberately not presented as AI analysis. */
export function optimizeImageDescription(text: string): string {
  const original = text.trim();
  if (!original) return "";
  const additions: string[] = [];
  if (!/构图|主体|景别/u.test(original)) additions.push("主体突出，构图清晰");
  if (!/光|照明/u.test(original)) additions.push("光线层次自然");
  if (!/细节|材质|纹理/u.test(original)) additions.push("材质细节丰富");
  const result = [original, ...additions].join("\n");
  if (result.length > 4000) throw new Error("补全后的描述超过 4000 字符，请先缩短原文");
  return result;
}

/** Compile visible labels in the current reference order; unresolved mentions must be repaired first. */
export function compileReferenceMentions(prompt: string, referenceLabels: string[]): string {
  if (/@失效\d+/u.test(prompt)) throw new Error("描述中的 @失效 编号指向已移除或无法确定的图片，请删除该标记或重新选择引用。");
  const labels = referenceLabels.map(label => label.replace(/^@/u, "").trim());
  if (labels.some(label => !/^图片[1-9]\d*$/u.test(label)) || new Set(labels).size !== labels.length)
    throw new Error("参考图片编号无效或重复，请重新选择参考图片");
  return prompt.replace(/@(图片\d+)/gu, (_match, label: string) => {
    const index = labels.indexOf(label);
    if (index < 0) throw new Error(`@${label} 已被移除或尚未添加，请修改描述中的引用`);
    return `图${index + 1}`;
  });
}

/** Primary identities are generated before their variants; no input array is mutated. */
export function assetGenerationOrder(assets: CreationAsset[]): CreationAsset[] {
  const byId = new Map<string, CreationAsset>();
  for (const asset of assets) {
    if (!asset.id || byId.has(asset.id)) throw new Error("素材编号缺失或重复");
    byId.set(asset.id, asset);
  }
  const result: CreationAsset[] = [], visited = new Set<string>(), visiting = new Set<string>();
  const visit = (asset: CreationAsset) => {
    if (visited.has(asset.id)) return;
    if (visiting.has(asset.id)) throw new Error(`角色造型依赖形成循环：${asset.name}`);
    visiting.add(asset.id);
    if (asset.identityId) {
      const primary = byId.get(asset.identityId);
      if (!primary) throw new Error(`${asset.name} 的主角色已不存在`);
      if (asset.kind !== "character" || primary.kind !== "character") throw new Error("只有人物造型可以关联主角色");
      visit(primary);
    }
    visiting.delete(asset.id); visited.add(asset.id); result.push(asset);
  };
  assets.forEach(visit);
  return result;
}

function stableNameId(kind: string, name: string): string {
  let hash = 2166136261;
  for (const c of normalized(name)) hash = Math.imul(hash ^ c.codePointAt(0)!, 16777619);
  return `${kind}-${(hash >>> 0).toString(36)}`;
}

const sceneHeading = /^(?:【\s*场景\s*[：:]?\s*(.+?)\s*】|\[\s*场景\s*[：:]?\s*(.+?)\s*\]|场景(?:[一二三四五六七八九十\d]+)?\s*[：:]\s*(.+)|(?:INT\.|EXT\.|内景|外景)\s*[-—·：:]?\s*(.+))$/iu;
const dialogueLine = /^([^：:\n]{1,24})\s*[：:]\s*(.*)$/u;
const reservedLabels = /^(?:动作|画面|旁注|镜头|时间|地点|道具|人物|角色|字幕|备注|转场|音效|音乐|场景\d*|第.+集)$/u;
const narrator = /^(?:旁白|画外音|解说|VO|V\.O\.)$/iu;

function authoredAssets(text: string): { name: string; description: string }[] {
  const parts: string[] = []; let depth = 0, current = "";
  for (const c of text) {
    if (/[（(]/u.test(c)) depth++;
    if (/[）)]/u.test(c)) depth = Math.max(0, depth - 1);
    if (!depth && /[、,，;；]/u.test(c)) { if (current.trim()) parts.push(current.trim()); current = ""; }
    else current += c;
  }
  if (current.trim()) parts.push(current.trim());
  return parts.map(part => {
    const match = part.match(/^(.+?)[（(](.*)[）)]$/u);
    return { name: (match?.[1] ?? part).trim(), description: match?.[2]?.trim() ?? "" };
  }).filter(asset => !!asset.name && asset.name.length <= 40);
}

/**
 * Parses only authored labels: 场景：/【场景】/INT./EXT. and 姓名：台词.
 * Unlabelled lines remain actions; implicit people, props and identities are not invented.
 */
export function parseScreenplay(text: string): ScreenplayParseResult {
  if (text.length > 50000) throw new Error("剧本超过 50000 字符，请按集拆分后导入");
  const lines = text.replace(/^\uFEFF/u, "").replace(/\r\n?/gu, "\n").split("\n");
  const assets: CreationAsset[] = [], beats: ScriptBeat[] = [];
  const assetKeys = new Set<string>();
  let sceneName = "未标记场景", foundScene = false;
  const addAsset = (kind: CreationAsset["kind"], name: string, description = "") => {
    const key = `${kind}:${normalized(name)}`;
    if (assetKeys.has(key)) return;
    if (assets.filter(asset => asset.kind === kind).length >= 100) throw new Error("每类素材最多 100 个，请按集拆分剧本后导入");
    assetKeys.add(key);
    assets.push({ id: stableNameId(kind, name), kind, name, description });
  };
  for (const [lineIndex, rawLine] of lines.entries()) {
    const line = rawLine.trim();
    if (!line || /^#{1,6}\s*$/u.test(line)) continue;
    const heading = line.replace(/^#{1,6}\s*/u, "").match(sceneHeading);
    if (heading) {
      sceneName = heading.slice(1).find(Boolean)!.trim(); foundScene = true;
      addAsset("scene", sceneName);
      continue;
    }
    const definitions = line.match(/^(人物|角色|道具)\s*[：:]\s*(.+)$/u);
    if (definitions) {
      for (const asset of authoredAssets(definitions[2]!)) addAsset(definitions[1] === "道具" ? "prop" : "character", asset.name, asset.description);
      continue;
    }
    const match = line.match(dialogueLine);
    const speaker = match?.[1]?.trim();
    const isDialogue = !!speaker && !reservedLabels.test(speaker) && !!match?.[2]?.trim();
    if (isDialogue && !narrator.test(speaker)) addAsset("character", speaker);
    const actionMatch = line.match(/^(?:动作|画面|旁注|镜头)\s*[：:]\s*(.+)$/u);
    beats.push({ id: `beat-${lineIndex + 1}`, kind: isDialogue ? "dialogue" : "action",
      text: isDialogue ? match![2]! : actionMatch?.[1] ?? line, speaker: isDialogue ? speaker : undefined,
      sceneName, sourceOrder: beats.length });
  }
  // Scene cast candidates come only from declared names / explicit speakers.
  // A literal name in an action is a candidate, not semantic proof of being on screen.
  const knownCharacters = assets.filter(asset => asset.kind === "character").map(asset => asset.name);
  for (let start = 0; start < beats.length;) {
    let end = start + 1;
    while (end < beats.length && beats[end]!.sceneName === beats[start]!.sceneName) end++;
    const characters = unique(beats.slice(start, end).flatMap(beat => [
      ...(beat.speaker && !narrator.test(beat.speaker) ? [beat.speaker] : []),
      ...(beat.kind === "action" ? knownCharacters.filter(name => normalized(beat.text).includes(normalized(name))) : []),
    ]));
    for (let i = start; i < end; i++) beats[i]!.characters = [...characters];
    start = end;
  }
  const warnings = ["本地解析只读取明确的场景、人物、道具和说话人标记，不推测隐含人物、造型或剧情。请核对后继续。"];
  if (beats.some(beat => beat.kind === "action" && beat.characters?.length)) warnings.push("动作中的已知角色仅按姓名字面匹配为本场候选；提到姓名不一定代表出镜，请在分镜中核对人物。");
  if (!foundScene && beats.length) warnings.push("没有找到明确场景标记；请使用“场景：地点”划分场景，以免跨场景编排。");
  if (!beats.some(beat => beat.kind === "dialogue") && beats.length) warnings.push("没有找到“姓名：台词”格式的对白；当前内容按动作描述保留。");
  return { beats, assets, warnings };
}

/**
 * Exact-source dialogue allocation using cumulative-duration targets and punctuation costs.
 * Returns null when the supplied windows cannot contain the original spoken characters.
 */
export function splitDialogueByDuration(text: string, durations: number[], charactersPerSecond = 5.5): string[] | null {
  if (!Number.isFinite(charactersPerSecond) || charactersPerSecond <= 0) throw new Error("口播速度必须大于零");
  if (!durations.length || durations.some(value => !Number.isFinite(value) || value <= 0)) throw new Error("对白时间段必须为正数");
  if (text.length > 10000 || durations.length > 100) throw new Error("单句对白或时间段过多，请先按句拆分");
  const chars = Array.from(text), units = chars.map(char => spokenCharacter(char) ? 1 : 0);
  const total = units.reduce<number>((a, b) => a + b, 0);
  const capacities = durations.map(value => Math.floor(value * charactersPerSecond + 1e-8));
  if (total > capacities.reduce((a, b) => a + b, 0)) return null;
  const boundaries = [{ position: 0, spoken: 0, natural: true }];
  let spoken = 0, punctuation = false;
  for (let i = 0; i < chars.length; i++) {
    spoken += units[i]!;
    if (units[i]) punctuation = false;
    else if (naturalBoundary.test(chars[i]!)) punctuation = true;
    if (i === chars.length - 1 || spoken > 0 && units[i + 1]! > 0)
      boundaries.push({ position: i + 1, spoken, natural: punctuation });
  }
  const totalDuration = durations.reduce((a, b) => a + b, 0);
  let elapsed = 0, costs = boundaries.map((_boundary, index) => index ? Infinity : 0);
  const parents: number[][] = [];
  for (let window = 0; window < durations.length; window++) {
    elapsed += durations[window]!;
    const target = total * elapsed / totalDuration;
    const nextCosts = boundaries.map(() => Infinity), parent = boundaries.map(() => -1);
    // The boundary cost depends only on end. A monotone deque finds the cheapest
    // admissible predecessor in O(boundaries), avoiding quadratic scans on long dialogue.
    const queue: number[] = []; let head = 0;
    for (let end = 0; end < boundaries.length; end++) {
      while (queue.length > head && costs[queue.at(-1)!]! >= costs[end]!) queue.pop();
      queue.push(end);
      while (head < queue.length && boundaries[end]!.spoken - boundaries[queue[head]!]!.spoken > capacities[window]!) head++;
      if (window === durations.length - 1 && end !== boundaries.length - 1) continue;
      const delta = boundaries[end]!.spoken - target;
      const penalty = window === durations.length - 1 ? 0 : delta ** 2 / Math.max(1, total / durations.length) + (boundaries[end]!.natural ? 0 : 4);
      const start = queue[head];
      if (start !== undefined && Number.isFinite(costs[start])) { nextCosts[end] = costs[start]! + penalty; parent[end] = start; }
    }
    parents.push(parent); costs = nextCosts;
  }
  let cursor = boundaries.length - 1;
  if (!Number.isFinite(costs[cursor])) return null;
  const fragments = durations.map(() => "");
  for (let i = durations.length - 1; i >= 0; i--) {
    const start = parents[i]![cursor]!;
    if (start < 0) return null;
    fragments[i] = chars.slice(boundaries[start]!.position, boundaries[cursor]!.position).join(""); cursor = start;
  }
  return fragments;
}

interface Atom {
  beat: ScriptBeat;
  text: string;
  sourceStart: number;
  sourceEnd: number;
  minimum: number;
  preferred: number;
  continuation: boolean;
  last: boolean;
}

function dialogueAtoms(beat: ScriptBeat, targetTicks: number, cps: number): Atom[] {
  const maxUnits = Math.floor(targetTicks / 10 * cps + 1e-8);
  if (maxUnits < 1 && spokenCount(beat.text)) throw new Error("镜头时长不足以容纳一个口播字符");
  const chunks: { text: string; start: number; end: number }[] = [];
  let fragment = "", start = 0, offset = 0, units = 0;
  for (const character of Array.from(beat.text)) {
    const nextUnits = spokenCharacter(character) ? 1 : 0;
    if (nextUnits && units >= maxUnits && fragment) {
      chunks.push({ text: fragment, start, end: offset }); fragment = ""; start = offset; units = 0;
    }
    fragment += character; offset += character.length; units += nextUnits;
    if (naturalBoundary.test(character) && units > 0) {
      chunks.push({ text: fragment, start, end: offset }); fragment = ""; start = offset; units = 0;
    }
  }
  if (fragment) {
    if (!spokenCount(fragment) && chunks.length) { const last = chunks.at(-1)!; last.text += fragment; last.end = offset; }
    else chunks.push({ text: fragment, start, end: offset });
  }
  if (!chunks.length) chunks.push({ text: "", start: 0, end: 0 });
  return chunks.map((chunk, index) => {
    const count = spokenCount(chunk.text);
    return { beat, text: chunk.text, sourceStart: chunk.start, sourceEnd: chunk.end,
      minimum: Math.max(1, Math.ceil(count / cps * 10 - 1e-8)),
      preferred: Math.max(1, Math.ceil(count / Math.min(cps, 4.3) * 10 - 1e-8)),
      continuation: index > 0, last: index === chunks.length - 1 };
  });
}

function actionAtoms(beat: ScriptBeat, targetTicks: number): Atom[] {
  const seconds = beat.durationSeconds ?? Math.min(4, Math.max(1.2, 1.2 + spokenCount(beat.text) / 10));
  if (!Number.isFinite(seconds) || seconds <= 0 || seconds > 9000) throw new Error("动作时长必须大于零且不超过 9000 秒");
  const totalTicks = Math.max(1, roundTick(seconds)), count = Math.ceil(totalTicks / targetTicks);
  return Array.from({ length: count }, (_value, index) => ({ beat,
    text: index ? "" : beat.text, sourceStart: index ? beat.text.length : 0, sourceEnd: beat.text.length,
    minimum: Math.min(targetTicks, totalTicks - index * targetTicks),
    preferred: Math.min(targetTicks, totalTicks - index * targetTicks), continuation: index > 0, last: index === count - 1 }));
}

function largestRemainders(total: number, weights: number[]): number[] {
  const sum = weights.reduce((a, b) => a + b, 0);
  if (!sum || !total) return weights.map(() => 0);
  const shares = weights.map(weight => total * weight / sum), allocated = shares.map(Math.floor);
  const ranked = shares.map((share, index) => ({ index, fraction: share - allocated[index]! }))
    .sort((a, b) => b.fraction - a.fraction || a.index - b.index);
  const remainder = total - allocated.reduce((a, b) => a + b, 0);
  for (let index = 0; index < remainder; index++) allocated[ranked[index]!.index]!++;
  return allocated;
}

function beatBoundary(a: ScriptBeat, b: ScriptBeat): boolean {
  return normalized(a.sceneName) !== normalized(b.sceneName) || a.episodeId !== b.episodeId ||
    !!(a.characters && b.characters && !sameNames(a.characters, b.characters)) ||
    JSON.stringify(Object.entries(a.characterLooks ?? {}).sort()) !== JSON.stringify(Object.entries(b.characterLooks ?? {}).sort()) ||
    /次日|翌日|第二天|多年后|闪回|转场|换装/u.test(b.kind === "action" ? b.text : "");
}

/** Fixed-duration packing with source ranges and hard scene/cast/look boundaries. */
export function buildStoryboards(beats: ScriptBeat[], options: StoryboardBuildOptions = {}): CreationShot[] {
  const seconds = options.targetDurationSeconds ?? 15, maxSegments = options.maxSegments ?? 8, cps = options.charactersPerSecond ?? 5.5;
  if (!Number.isFinite(seconds) || seconds < 1 || seconds > 30) throw new Error("分镜目标时长应为 1 至 30 秒");
  if (!Number.isInteger(maxSegments) || maxSegments < 1 || maxSegments > 20) throw new Error("镜内时间段数量应为 1 至 20");
  if (!Number.isFinite(cps) || cps <= 0) throw new Error("口播速度必须大于零");
  if (beats.length > 3000 || beats.reduce((sum, beat) => sum + beat.text.length, 0) > 50000) throw new Error("剧本过长，请分集编排");
  if (new Set(beats.map(beat => beat.id)).size !== beats.length) throw new Error("剧本段落编号重复");
  if (beats.some((beat, index) => !beat.id || index > 0 && beat.sourceOrder < beats[index - 1]!.sourceOrder)) throw new Error("剧本段落顺序无效");
  const target = roundTick(seconds), groups: ScriptBeat[][] = [];
  for (const beat of beats) {
    const current = groups.at(-1);
    if (!current || beatBoundary(current.at(-1)!, beat)) groups.push([beat]); else current.push(beat);
  }
  const shots: CreationShot[] = [];
  for (const group of groups) {
    const atoms = group.flatMap(beat => beat.kind === "dialogue" ? dialogueAtoms(beat, target, cps) : actionAtoms(beat, target));
    interface Choice { cards: number; silent: number; cost: number; cuts: number; next: number }
    const dp: (Choice | undefined)[] = Array(atoms.length + 1);
    dp[atoms.length] = { cards: 0, silent: 0, cost: 0, cuts: 0, next: atoms.length };
    const better = (a: Choice, b?: Choice) => !b || a.cards < b.cards || a.cards === b.cards &&
      (a.silent < b.silent || a.silent === b.silent && (a.cost < b.cost || a.cost === b.cost && a.cuts < b.cuts));
    for (let start = atoms.length - 1; start >= 0; start--) {
      let minimum = 0, hasDialogue = false;
      for (let end = start + 1; end <= Math.min(atoms.length, start + maxSegments); end++) {
        minimum += atoms[end - 1]!.minimum;
        if (minimum > target) break;
        hasDialogue ||= atoms[end - 1]!.beat.kind === "dialogue";
        const rest = dp[end]; if (!rest) continue;
        const cut = atoms[end - 1]!.last ? 0 : 1;
        const candidate = { cards: rest.cards + 1, silent: rest.silent + (hasDialogue ? 0 : 1),
          cuts: rest.cuts + cut, cost: rest.cost + (target - minimum) ** 2 + cut * 30 ** 2, next: end };
        if (better(candidate, dp[start])) dp[start] = candidate;
      }
    }
    if (!dp[0]) throw new Error("单个动作或台词无法容纳到目标时长，请调整时长或段数");
    for (let cursor = 0; cursor < atoms.length;) {
      const end = dp[cursor]!.next, pieces = atoms.slice(cursor, end);
      const minimum = pieces.reduce((sum, piece) => sum + piece.minimum, 0);
      const extras = largestRemainders(target - minimum, pieces.map(piece => Math.max(1, piece.preferred - piece.minimum)));
      let tick = 0;
      const timeline: CreationTimelineBeat[] = pieces.map((piece, index) => {
        const startTick = tick; tick += piece.minimum + extras[index]!;
        return { startSeconds: startTick / 10, endSeconds: tick / 10,
          dialogue: piece.beat.kind === "dialogue" ? piece.text : "",
          action: piece.beat.kind === "action" ? piece.continuation ? "延续前段动作的已有进度，不重新开始动作" : piece.text : "",
          speaker: piece.beat.speaker, sourceBeatId: piece.beat.id, sourceStart: piece.sourceStart, sourceEnd: piece.sourceEnd,
          actionContinuation: piece.beat.kind === "action" && piece.continuation };
      });
      const characters = unique(pieces.flatMap(piece => [...(piece.beat.characters ?? []), ...(piece.beat.speaker && !narrator.test(piece.beat.speaker) ? [piece.beat.speaker] : [])]));
      const scene = group[0]!.sceneName, order = shots.length + 1;
      const visual = timeline.map(beat => beat.action).filter(Boolean).join("\n") || `${scene}，${characters.join("、") || "场景"}的连续画面`;
      const previous = shots.at(-1);
      const shot: CreationShot = { id: `shot-${pieces[0]!.beat.id}-${pieces[0]!.sourceStart}-${order}`, order, title: `${scene} · 镜头 ${order}`,
        sceneName: scene, episodeId: group[0]!.episodeId, characters, characterLooks: { ...group[0]!.characterLooks },
        durationSeconds: target / 10, visual, dialogue: timeline.filter(beat => beat.dialogue).map(beat => `${beat.speaker ? beat.speaker + "：" : ""}${beat.dialogue}`).join("\n"),
        timeline, sourceBeatIds: unique(pieces.map(piece => piece.beat.id)), transition: "continue",
        startState: previous?.endState ?? "按本镜画面建立人物与空间位置", endState: "保留本镜动作已完成的状态" };
      if (!previous || !canCarryPreviousTail(previous, shot)) { shot.transition = "rebuild"; shot.startState = "按本镜画面建立人物与空间位置"; }
      shots.push(shot); cursor = end;
      if (shots.length > 300) throw new Error("分镜超过 300 个，请按集拆分；原文未截断");
    }
  }
  // Second pass: reallocate each original utterance against its actual timeline
  // windows using the punctuation-aware duration DP. Keep the legal first-pass
  // spans when a very large utterance exceeds this interactive DP's bounds.
  const dialogueWindows = new Map<string, CreationTimelineBeat[]>();
  for (const shot of shots) for (const beat of shot.timeline) {
    if (!beat.dialogue) continue;
    const list = dialogueWindows.get(beat.sourceBeatId) ?? [];
    list.push(beat); dialogueWindows.set(beat.sourceBeatId, list);
  }
  for (const source of beats.filter(beat => beat.kind === "dialogue")) {
    const windows = dialogueWindows.get(source.id) ?? [];
    if (windows.length < 2 || windows.length > 100 || source.text.length > 10000) continue;
    const fragments = splitDialogueByDuration(source.text, windows.map(beat => beat.endSeconds - beat.startSeconds), cps);
    if (!fragments || fragments.some(fragment => !fragment.length)) continue;
    let sourceOffset = 0;
    for (const [index, window] of windows.entries()) {
      window.dialogue = fragments[index]!; window.sourceStart = sourceOffset;
      sourceOffset += window.dialogue.length; window.sourceEnd = sourceOffset;
    }
  }
  for (const shot of shots) shot.dialogue = shot.timeline.filter(beat => beat.dialogue)
    .map(beat => `${beat.speaker ? beat.speaker + "：" : ""}${beat.dialogue}`).join("\n");
  const validation = validateDialogueCoverage(beats, shots);
  if (!validation.valid) throw new Error(validation.errors.join("；"));
  return shots;
}

/** Validates source spans as well as text so equal repeated phrases cannot hide omissions. */
export function validateDialogueCoverage(beats: ScriptBeat[], shots: CreationShot[]): DialogueValidation {
  const errors: string[] = [], source = new Map(beats.map(beat => [beat.id, beat]));
  const dialogueBeats = beats.filter(beat => beat.kind === "dialogue");
  const seenActions = new Set<string>();
  let expectedIndex = 0, expectedOffset = 0, lastSourceOrder = -Infinity;
  for (const shot of shots) {
    const compiledDialogue = shot.timeline.filter(beat => beat.dialogue)
      .map(beat => `${beat.speaker ? beat.speaker + "：" : ""}${beat.dialogue}`).join("\n");
    if (shot.dialogue !== compiledDialogue) errors.push(`镜头 ${shot.order} 的对白汇总与原文时间轴不一致，请从剧本重新编排`);
    let previousEnd = 0;
    for (const beat of shot.timeline) {
      if (beat.startSeconds !== previousEnd || beat.endSeconds <= beat.startSeconds || beat.endSeconds > shot.durationSeconds)
        errors.push(`镜头 ${shot.order} 的时间段不连续或超出时长`);
      previousEnd = beat.endSeconds;
      const original = source.get(beat.sourceBeatId);
      if (!original) { errors.push(`镜头 ${shot.order} 引用了不存在的剧本段落`); continue; }
      if (original.sourceOrder < lastSourceOrder) errors.push(`镜头 ${shot.order} 的动作或对白顺序与剧本不一致`);
      lastSourceOrder = original.sourceOrder;
      if (original.kind !== "dialogue") {
        if (beat.dialogue) errors.push(`镜头 ${shot.order} 在动作段落中添加了台词`);
        if (!seenActions.has(original.id)) {
          if (beat.sourceStart !== 0 || beat.sourceEnd !== original.text.length || beat.action !== original.text || beat.actionContinuation)
            errors.push(`镜头 ${shot.order} 的原始动作缺失或被改写`);
          seenActions.add(original.id);
        } else if (!beat.actionContinuation || beat.sourceStart !== original.text.length || beat.sourceEnd !== original.text.length)
          errors.push(`镜头 ${shot.order} 重复执行了同一原始动作`);
        continue;
      }
      const expected = dialogueBeats[expectedIndex];
      if (!expected || expected.id !== original.id || beat.sourceStart !== expectedOffset) {
        errors.push(`镜头 ${shot.order} 的对白顺序、覆盖或区间不一致`); continue;
      }
      if (beat.sourceEnd <= beat.sourceStart || beat.sourceEnd > original.text.length ||
        beat.dialogue !== original.text.slice(beat.sourceStart, beat.sourceEnd)) errors.push(`镜头 ${shot.order} 的对白与原文不一致`);
      if (beat.speaker !== original.speaker) errors.push(`镜头 ${shot.order} 的说话人与原文不一致`);
      expectedOffset = beat.sourceEnd;
      if (expectedOffset === original.text.length) { expectedIndex++; expectedOffset = 0; }
    }
    if (shot.timeline.length && previousEnd !== shot.durationSeconds) errors.push(`镜头 ${shot.order} 的时间轴没有覆盖完整时长`);
  }
  if (expectedIndex !== dialogueBeats.length || expectedOffset) errors.push("分镜未完整覆盖原对白");
  if (beats.some(beat => beat.kind === "action" && !seenActions.has(beat.id))) errors.push("分镜未完整覆盖原始动作");
  return { valid: !errors.length, errors: unique(errors) };
}

/** Conservative metadata checks only: this does not claim visual or semantic matching. */
export function canCarryPreviousTail(previous: CreationShot, next: CreationShot): boolean {
  if (next.transition === "rebuild" || !normalized(previous.sceneName) || normalized(previous.sceneName) !== normalized(next.sceneName) || previous.episodeId !== next.episodeId) return false;
  if (!sameNames(previous.characters, next.characters)) return false;
  if (normalized(previous.cameraPosition || "") !== normalized(next.cameraPosition || "")
    || normalized(previous.shotSize || "") !== normalized(next.shotSize || "")) return false;
  const looks = (shot: CreationShot) => Object.entries(shot.characterLooks).map(([name, look]) => [normalized(name), normalized(look)]).sort();
  if (JSON.stringify(looks(previous)) !== JSON.stringify(looks(next))) return false;
  if (/次日|翌日|第二天|多年后|闪回|转场|换场|换装|切换机位|跳切/u.test([next.sceneName, next.visual, next.startState].join("\n"))) return false;
  const day = /白天|清晨|午后|日景/u, night = /夜晚|深夜|夜景|午夜/u;
  const a = `${previous.sceneName}\n${previous.visual}`, b = `${next.sceneName}\n${next.visual}`;
  return !(day.test(a) && night.test(b) || night.test(a) && day.test(b));
}

export function resolveShotAssetDefinitions(shot: CreationShot, assets: CreationAsset[]): CreationAsset[] {
  const excluded = new Set(shot.excludedAssetIds ?? []);
  const characters = assets.filter(asset => asset.kind === "character" && !excluded.has(asset.id));
  const byId = new Map(assets.map(asset => [asset.id, asset]));
  const family = (asset: CreationAsset): string => {
    let current = asset; const seen = new Set<string>();
    while (current.identityId) {
      if (seen.has(current.id)) throw Error(`人物造型依赖形成循环：${asset.name}`);
      seen.add(current.id);
      const parent = byId.get(current.identityId);
      if (!parent || parent.kind !== "character") throw Error(`${asset.name} 的主角色已不存在`);
      current = parent;
    }
    return current.id;
  };
  const chosen: CreationAsset[] = [], families = new Map<string, string>();
  for (const name of unique(shot.characters)) {
    const candidates = characters.filter(asset => asset.id === name || normalized(asset.name) === normalized(name));
    if (candidates.length > 1) throw Error(`出镜人物“${name}”存在同名设定，请先区分名称`);
    let selected = candidates[0];
    const look = Object.entries(shot.characterLooks).find(([character]) => normalized(character) === normalized(name))?.[1];
    if (look) {
      const variants = characters.filter(asset => (asset.id === look || normalized(asset.name) === normalized(look)
        || !!asset.lookStage && normalized(asset.lookStage) === normalized(look)) && (!selected || family(asset) === family(selected)));
      if (variants.length !== 1) throw Error(`“${name}”的当前造型不存在或不唯一，请重新选择`);
      selected = variants[0];
    }
    if (!selected) continue; // The role can still be described in text without an uploaded reference.
    const identity = family(selected), previous = families.get(identity);
    if (previous && previous !== selected.id) throw Error(`同一人物在本镜选择了多个造型，请只保留一个`);
    families.set(identity, selected.id); chosen.push(selected);
  }
  const scenes = assets.filter(asset => asset.kind === "scene" && normalized(asset.name) === normalized(shot.sceneName) && !excluded.has(asset.id));
  if (scenes.length > 1) throw Error(`场景“${shot.sceneName}”存在同名设定，请先区分名称`);
  const actionText = [shot.visual, ...shot.timeline.map(beat => beat.action), shot.startState, shot.endState].join("\n");
  const props = assets.filter(asset => asset.kind === "prop" && !!asset.name.trim() && normalized(actionText).includes(normalized(asset.name)));
  const linked = (shot.linkedAssetIds ?? []).filter(id => !excluded.has(id)).map(id => {
    const asset = byId.get(id);
    if (!asset) throw Error("本镜手动关联的素材已不存在，请重新选择");
    return asset;
  });
  return unique([...chosen, ...scenes, ...props, ...linked]).filter(asset => !excluded.has(asset.id));
}

/** The exact reference list used both for prompt bindings and submitted asset IDs. */
export function resolveShotAssets(shot: CreationShot, assets: CreationAsset[]): ShotAssetBinding[] {
  const grouped = new Map<number, ShotAssetBinding>();
  for (const asset of resolveShotAssetDefinitions(shot, assets)) {
    if (asset.assetId === undefined) continue; // An image URL alone is a preview, not a provider input.
    if (!Number.isSafeInteger(asset.assetId) || asset.assetId <= 0) throw Error(`${asset.name} 的上传素材编号无效`);
    const group = grouped.get(asset.assetId) ?? { assetId: asset.assetId, assets: [], labels: [] };
    group.assets.push(asset);
    const primary = asset.identityId ? assets.find(item => item.id === asset.identityId) : undefined;
    group.labels.push(primary ? `${primary.name} / ${asset.name}` : asset.name);
    grouped.set(asset.assetId, group);
  }
  return [...grouped.values()];
}

/** A separate still-image contract: the image adapter consumes this, not the video prompt. */
export function compileFirstFramePrompt(shot: CreationShot, assets: CreationAsset[], visualStyle = ""): string {
  if (shot.firstFramePrompt !== undefined) {
    if (typeof shot.firstFramePrompt !== "string" || shot.firstFramePrompt.length > 2000) throw new Error("静态首帧提示词不能超过2000字符，不会截断后提交");
    if (shot.firstFramePrompt.trim()) return shot.firstFramePrompt;
  }
  visualStyle = resolveScriptStylePrompt(visualStyle);
  const matching = resolveShotAssetDefinitions(shot, assets);
  const bindings = resolveShotAssets(shot, assets).map(binding => `关联参考素材：${binding.labels.join("、")}`);
  const descriptions = matching.filter(asset => asset.description.trim()).map(asset =>
    `${asset.kind === "character" ? "当前人物设定" : asset.kind === "scene" ? "空间设定" : "道具设定"} ${asset.name}：${asset.description.trim()}`);
  const identities = matching.filter(asset => asset.kind === "character" && asset.identityId).map(asset => {
    const primary = assets.find(item => item.id === asset.identityId);
    return primary ? `主身份 ${primary.name}：${primary.description || "保持同一人物的可延续身份特征"}。仅参考身份特征；服装与妆发以当前造型 ${asset.name}${asset.lookStage ? `（${asset.lookStage}）` : ""} 的设定为准。` : "";
  });
  const parts = ["生成本镜头 0 秒的一张静态首帧。", visualStyle.trim() ? `视觉风格：${visualStyle.trim()}` : "",
    `场景：${shot.sceneName}`, `出镜人物：${shot.characters.join("、") || "无明确出镜人物"}`,
    shot.shotSize?.trim() ? `景别：${shot.shotSize.trim()}` : "",
    shot.cameraPosition?.trim() ? `机位：${shot.cameraPosition.trim()}` : "",
    ...bindings, ...descriptions, ...identities,
    `0 秒起始状态：${shot.startState}`,
    "画面只建立上述起始状态中的人物姿态、持物与空间关系，动作尚未开始。",
    "单一完整画面，不添加对白文字、字幕、水印、拼图、分屏或动作残影。"];
  const result = parts.filter(Boolean).join("\n\n");
  if (result.length > 2000) throw new Error(`镜头 ${shot.order} 的静态首帧提示词超过 2000 字符，请缩短相关素材描述或起始状态`);
  return result;
}

/** Legacy authoring output also identifies existing media and first-frame signatures. */
export function compileShotPrompt(shot: CreationShot, assets: CreationAsset[], visualStyle = "",
  options: { numberedReferences?: boolean } = {}): string {
  if(shot.promptOverride===true){
    if(typeof shot.prompt!=="string"||shot.prompt.length>20000)throw Error("完整分镜提示词须为不超过20000字符的文本");
    return shot.prompt;
  }
  visualStyle = resolveScriptStylePrompt(visualStyle);
  const matching = resolveShotAssetDefinitions(shot, assets);
  const bindings = resolveShotAssets(shot, assets).map((binding, index) =>
    `${options.numberedReferences ? `图${index + 1}` : "关联参考素材"}：${binding.labels.join("、")}`);
  const descriptions = matching.filter(asset => asset.description).map(asset => `${asset.name}：${asset.description}`);
  const voices = matching.filter(asset => asset.kind === "character" && asset.voiceDescription).map(asset => `${asset.name}：${asset.voiceDescription}`);
  const parts = [visualStyle.trim() ? `视觉风格：${visualStyle.trim()}` : "", `场景：${shot.sceneName}`, `时长：${shot.durationSeconds} 秒`,
    shot.shotSize?.trim() ? `景别：${shot.shotSize.trim()}` : "",
    shot.camera?.trim() ? `运镜：${shot.camera.trim()}` : "",
    shot.cameraPosition?.trim() ? `机位：${shot.cameraPosition.trim()}` : "",
    `画面人物：${shot.characters.join("、") || "无明确出镜人物"}`, `画面：${shot.visual}`,
    shot.prompt?.trim() ? `镜头补充要求\n${shot.prompt.trim()}` : "",
    bindings.length ? `参考素材绑定\n${bindings.join("\n")}` : "", descriptions.length ? `资产设定\n${descriptions.join("\n")}` : "",
    voices.length ? `角色声线\n${voices.join("\n")}` : "", `起始状态：${shot.startState}`, `结束状态：${shot.endState}`,
    shot.transition === "continue" ? "延续前镜末尾已发生的状态；不要重复已经完成的动作。" : "按当前场景与全部关联素材建立新的镜头画面。",
    shot.dialogue ? `原句对白（保持原字与说话人，不添加对白）\n${shot.dialogue}` : "本镜没有原文对白，不额外添加人物说话。",
    "人物身份与造型保持对应；参考图不是拼贴画面，不出现参考图边框、分屏或画中画。"];
  const result = parts.filter(Boolean).join("\n\n");
  if (result.length > 20000) throw new Error("分镜提示词超过 20000 字符，请缩短素材描述");
  return result;
}
