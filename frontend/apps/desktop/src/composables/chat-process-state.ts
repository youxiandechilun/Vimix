import type { ChatProcess, ChatProcessShot } from "@/types/chat-process";

const record = (value: unknown): value is Record<string, unknown> => value !== null && typeof value === "object" && !Array.isArray(value);
const number = (value: unknown, min: number, max: number): value is number => typeof value === "number" && Number.isFinite(value) && value >= min && value <= max;
const integer = (value: unknown, min: number, max: number): value is number => number(value, min, max) && Number.isInteger(value);
const text = (value: unknown, max: number): value is string => typeof value === "string" && value.length <= max;

/** Bounds match the server's public process projection; old streams may omit it entirely. */
export function isChatProcess(value: unknown): value is ChatProcess {
  if (!record(value) || !Array.isArray(value.activities) || value.activities.length > 64) return false;
  const activityIds = new Set<string>();
  for (const activity of value.activities) {
    if (!record(activity) || !text(activity.id, 100) || !activity.id || activityIds.has(activity.id)
      || !text(activity.label, 160) || !activity.label || typeof activity.status !== "string" || !["RUNNING", "DONE", "FAILED"].includes(activity.status)
      || !integer(activity.elapsedMs, 0, 86_400_000)) return false;
    activityIds.add(activity.id);
  }
  const draft = value.draft;
  if (draft === null) return true;
  if (!record(draft) || !(draft.title === null || text(draft.title, 100))
    || !(draft.targetDurationSec === null || number(draft.targetDurationSec, 1, 7200))
    || !integer(draft.savedShots, 0, 120) || !number(draft.durationSec, 0, 7200)
    || typeof draft.complete !== "boolean" || !Array.isArray(draft.shots) || draft.shots.length > 120) return false;
  const shotNumbers = new Set<number>();
  for (const shot of draft.shots) {
    if (!record(shot) || !integer(shot.shotNo, 1, 120) || shotNumbers.has(shot.shotNo)
      || !(shot.durationSec === null || number(shot.durationSec, 1, 60))
      || !text(shot.visual, 1000) || !text(shot.action, 1000) || !text(shot.copy, 1000)
      || !text(shot.subtitle, 500) || !text(shot.audioNote, 500) || typeof shot.state !== "string" || !["WRITING", "SAVED"].includes(shot.state)) return false;
    shotNumbers.add(shot.shotNo);
  }
  return true;
}

function sameShot(left: ChatProcessShot, right: ChatProcessShot): boolean {
  return left.shotNo === right.shotNo && left.durationSec === right.durationSec && left.state === right.state
    && left.visual === right.visual && left.action === right.action && left.copy === right.copy
    && left.subtitle === right.subtitle && left.audioNote === right.audioNote;
}

/** Reuse unchanged rows, so a prose delta or an activity clock does not redraw a whole storyboard. */
export function shareChatProcess(previous: ChatProcess | null | undefined, next: ChatProcess | null | undefined): ChatProcess | undefined {
  if (!next) return previous ?? undefined;
  if (!previous) return next;
  const activitiesUnchanged = previous.activities.length === next.activities.length && next.activities.every((activity, index) => {
    const before = previous.activities[index];
    return before?.id === activity.id && before.label === activity.label && before.status === activity.status && before.elapsedMs === activity.elapsedMs;
  });
  const activities = activitiesUnchanged ? previous.activities : next.activities;
  let draft = next.draft;
  if (draft && previous.draft) {
    const before = previous.draft;
    const byNumber = new Map(before.shots.map(shot => [shot.shotNo, shot]));
    const shots = draft.shots.map(shot => { const old = byNumber.get(shot.shotNo); return old && sameShot(old, shot) ? old : shot; });
    const sameShots = shots.length === before.shots.length && shots.every((shot, index) => shot === before.shots[index]);
    draft = sameShots && before.title === draft.title && before.targetDurationSec === draft.targetDurationSec
      && before.savedShots === draft.savedShots && before.durationSec === draft.durationSec && before.complete === draft.complete
      ? before : { ...draft, shots: sameShots ? before.shots : shots };
  }
  return activities === previous.activities && draft === previous.draft ? previous : { activities, draft };
}

/** While running, a reconnect or a delayed frame cannot turn confirmed saved shots back into writing. */
export function advanceChatProcess(known: ChatProcess | null | undefined, incoming: ChatProcess | null | undefined): ChatProcess | undefined {
  if (!incoming) return known ?? undefined;
  if (!known) return incoming;
  const draft = known.draft && (!incoming.draft || known.draft.complete || known.draft.savedShots > incoming.draft.savedShots)
    ? known.draft : incoming.draft;
  return shareChatProcess(known, { activities: incoming.activities.length ? incoming.activities : known.activities, draft });
}
