import type { CreationShot, StudioFirstFrameDecision } from "./types";

const unknownDirection = new Set(["待细化", "未知", "未指定场景", "未标记场景"]);
const sameKnown = (before?: string, after?: string) => {
  const value = before?.trim();
  return !!value && !unknownDirection.has(value) && value === after?.trim();
};

export function isStudioFirstFrameDecision(value: unknown): value is StudioFirstFrameDecision {
  if (!value || typeof value !== "object" || Array.isArray(value)) return false;
  const decision = value as Record<string, unknown>;
  return Object.keys(decision).length === 2
    && (decision.mode === "DIRECT" || decision.mode === "GENERATE" || decision.mode === "PREVIOUS_TAIL")
    && typeof decision.reason === "string" && !!decision.reason.trim() && decision.reason.length <= 300
    && !/[\u0000-\u001f\u007f-\u009f]/u.test(decision.reason);
}

export function canUseStudioPreviousTail(previous: CreationShot | undefined, shot: CreationShot): boolean {
  if (!previous || shot.transition !== "continue" || !sameKnown(previous.sceneName, shot.sceneName)
    || (previous.episodeId?.trim() ?? "") !== (shot.episodeId?.trim() ?? "")
    || !sameKnown(previous.cameraPosition, shot.cameraPosition) || !sameKnown(previous.shotSize, shot.shotSize)
    || !sameKnown(previous.endState, shot.startState)) return false;
  const beforeCharacters = new Set(previous.characters), afterCharacters = new Set(shot.characters);
  if (beforeCharacters.size !== afterCharacters.size || [...beforeCharacters].some(name => !afterCharacters.has(name))) return false;
  const beforeLooks = Object.entries(previous.characterLooks), afterLooks = shot.characterLooks;
  if (beforeLooks.length !== Object.keys(afterLooks).length || beforeLooks.some(([name, look]) => afterLooks[name] !== look)) return false;
  const before = [previous.sceneName, previous.visual, previous.endState].join(" ");
  const after = [shot.sceneName, shot.visual, shot.startState].join(" ");
  const day = /白天|清晨|午后|日景/u, night = /夜晚|深夜|夜景|午夜/u;
  return !/次日|翌日|第二天|数日后|多年后|数小时后|回忆|闪回|转场|换场|换装|切换机位|跳切/u.test(after)
    && !(day.test(before) && night.test(after) || night.test(before) && day.test(after));
}
