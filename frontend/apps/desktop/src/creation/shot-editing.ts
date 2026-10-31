import { splitDialogueByDuration } from "./algorithms";
import type { CreationShot, CreationTimelineBeat } from "./types";

const tenth = (value: number) => Math.round(value * 10) / 10;
const subtract = (value: number, offset: number) => Number((value - offset).toFixed(9));
function nonemptyDialogueSplit(text: string, durations: [number, number]): string[] | null {
  const preferred = splitDialogueByDuration(text, durations);
  if (preferred?.every(fragment => fragment && /[\p{L}\p{N}]/u.test(fragment))) return preferred;
  const characters = Array.from(text), total = characters.filter(character => /[\p{L}\p{N}]/u.test(character)).length;
  const capacity = durations.map(duration => Math.floor(duration * 5.5 + 1e-8));
  let offset = 0, spoken = 0; const options: { offset: number; cost: number }[] = [];
  for (const character of characters.slice(0, -1)) {
    offset += character.length; if (/[\p{L}\p{N}]/u.test(character)) spoken++;
    if (spoken < 1 || total - spoken < 1 || spoken > capacity[0]! || total - spoken > capacity[1]!) continue;
    options.push({ offset, cost: Math.abs(spoken - total * durations[0] / (durations[0] + durations[1]))
      + (/[，。！？；：,.!?;:\n]/u.test(character) ? 0 : .2) });
  }
  const selected = options.sort((a, b) => a.cost - b.cost || a.offset - b.offset)[0];
  return selected ? [text.slice(0, selected.offset), text.slice(selected.offset)] : null;
}

/** Retiming changes only playback timing, never the original text or its source offsets. */
export function resizeCreationShot(shot: CreationShot, durationSeconds: number, maxDurationSeconds = 60): CreationShot {
  if (!Number.isFinite(durationSeconds) || durationSeconds < 1 || durationSeconds > Math.min(60, maxDurationSeconds))
    throw Error(`镜头时长须在 1–${Math.min(60, maxDurationSeconds)} 秒之间`);
  if (!Number.isFinite(shot.durationSeconds) || shot.durationSeconds <= 0) throw Error("原镜头时长无效");
  if (durationSeconds === shot.durationSeconds) return shot;
  const ratio = durationSeconds / shot.durationSeconds;
  // Retain full precision: rounding many short source beats can collapse a beat to zero.
  const timeline = shot.timeline.map((beat, index) => ({ ...beat,
    startSeconds: index === 0 ? 0 : beat.startSeconds * ratio,
    endSeconds: index === shot.timeline.length - 1 ? durationSeconds : beat.endSeconds * ratio,
  }));
  return { ...shot, durationSeconds, timeline, imageUrl: undefined, videoUrl: undefined,
    imageAssetId: undefined, videoAssetId: undefined, imageCandidateId: undefined, videoCandidateId: undefined, firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined,
    firstFrameSource: undefined, firstFrameSourceCandidateId: undefined };
}

/** Split source ranges, never duplicate dialogue or invent source beats. Total duration is unchanged. */
export function splitCreationShot(shot: CreationShot, splitAtSeconds?: number): [CreationShot, CreationShot] {
  if (shot.durationSeconds < 2 || !shot.timeline.length) throw Error("当前镜头不足 2 秒或没有原文时间轴，无法拆分。请调整编排目标镜长后重新编排。");
  const boundaries = shot.timeline.map(beat => beat.endSeconds).filter(end => end >= 1 && end <= shot.durationSeconds - 1);
  const middle = shot.durationSeconds / 2;
  if (splitAtSeconds !== undefined && (!Number.isFinite(splitAtSeconds) || splitAtSeconds < 1 || splitAtSeconds > shot.durationSeconds - 1))
    throw Error("拆分点必须为两侧镜头各保留至少1秒");
  const split = splitAtSeconds ?? boundaries.sort((a, b) => Math.abs(a - middle) - Math.abs(b - middle))[0] ?? tenth(middle);
  const left: CreationTimelineBeat[] = [], right: CreationTimelineBeat[] = [];
  for (const beat of shot.timeline) {
    if (beat.endSeconds <= split) left.push({ ...beat });
    else if (beat.startSeconds >= split) right.push({ ...beat, startSeconds: subtract(beat.startSeconds, split), endSeconds: subtract(beat.endSeconds, split) });
    else {
      const firstDuration = subtract(split, beat.startSeconds), secondDuration = subtract(beat.endSeconds, split);
      if (beat.dialogue) {
        const fragments = nonemptyDialogueSplit(beat.dialogue, [firstDuration, secondDuration]);
        if (!fragments || fragments.some(fragment => !fragment)) throw Error("当前对白无法在保留原句与口播时长的条件下继续拆分，请选择其他镜头。");
        const offset = beat.sourceStart + fragments[0]!.length;
        left.push({ ...beat, endSeconds: split, dialogue: fragments[0]!, sourceEnd: offset });
        right.push({ ...beat, startSeconds: 0, endSeconds: secondDuration, dialogue: fragments[1]!, sourceStart: offset });
      } else {
        left.push({ ...beat, endSeconds: split });
        right.push({ ...beat, startSeconds: 0, endSeconds: secondDuration, sourceStart: beat.sourceEnd,
          sourceEnd: beat.sourceEnd, actionContinuation: true });
      }
    }
  }
  if (!left.length || !right.length) throw Error("当前镜头没有可拆分的连续原文片段。");
  const make = (timeline: CreationTimelineBeat[], durationSeconds: number, second: boolean): CreationShot => ({
    ...shot, id: second ? crypto.randomUUID() : shot.id, order: shot.order + Number(second),
    title: second ? `${shot.title} · 后半段` : shot.title, durationSeconds, timeline,
    sourceBeatIds: [...new Set(timeline.map(beat => beat.sourceBeatId))],
    dialogue: timeline.filter(beat => beat.dialogue).map(beat => `${beat.speaker ? beat.speaker + "：" : ""}${beat.dialogue}`).join("\n"),
    visual: timeline.map(beat => beat.dialogue ? `${beat.speaker ? beat.speaker + "：" : ""}${beat.dialogue}` : `${beat.actionContinuation ? "动作延续：" : ""}${beat.action}`).join("\n"),
    transition: second ? "continue" : shot.transition,
    startState: second ? "承接前镜末尾的人物、持物与空间状态，动作连续，不重复执行" : shot.startState,
    ...(second ? { firstFramePrompt: undefined } : {}),
    endState: second ? shot.endState : "保持当前动作的连续状态，交由下一镜继续",
    imageUrl: undefined, videoUrl: undefined, imageAssetId: undefined, videoAssetId: undefined, imageCandidateId: undefined, videoCandidateId: undefined,
    firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined,
    firstFrameSource: undefined, firstFrameSourceCandidateId: undefined,
  });
  return [make(left, split, false), make(right, subtract(shot.durationSeconds, split), true)];
}
