/** User-authored screenplay requirements, independent from the generated script. */
export interface ScriptCreationBrief {
  idea: string;
  characterCount: number;
  sceneCount: number;
  durationSeconds: number;
  genre: string;
  characters: string;
  scenes: string;
  props: string;
  dialogueStyle: string;
}

export function defaultScriptCreationBrief(): ScriptCreationBrief {
  return { idea: "", characterCount: 2, sceneCount: 2, durationSeconds: 60, genre: "", characters: "", scenes: "", props: "", dialogueStyle: "" };
}

export function readScriptCreationBrief(value: unknown, requireIdea = false): ScriptCreationBrief {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw Error("剧本创作要求无效，请重新填写。");
  const source = value as Record<string, unknown>;
  if (typeof source.idea !== "string" || requireIdea && !source.idea.trim()) throw Error("先描述你想讲的故事。");
  if (source.idea.length > 4000) throw Error("故事想法最多 4000 字符。");
  const number = (key: string, min: number, max: number, message: string): number => {
    const item = source[key];
    if (typeof item !== "number" || !Number.isInteger(item) || item < min || item > max) throw Error(message);
    return item;
  };
  const string = (key: string, max: number, label: string): string => {
    const item = source[key] ?? "";
    if (typeof item !== "string" || item.length > max) throw Error(`${label}最多 ${max} 字符。`);
    return item;
  };
  return {
    idea: source.idea.trim(),
    characterCount: number("characterCount", 1, 20, "角色数量请填写 1–20 人。"),
    sceneCount: number("sceneCount", 1, 20, "场景数量请填写 1–20 个。"),
    durationSeconds: number("durationSeconds", 10, 3600, "目标时长请填写 10–3600 秒。"),
    genre: string("genre", 100, "题材与氛围"),
    characters: string("characters", 2000, "人物与关系"),
    scenes: string("scenes", 2000, "场景与切换"),
    props: string("props", 2000, "重要物品"),
    dialogueStyle: string("dialogueStyle", 2000, "对白要求"),
  };
}

export function validatedScriptCreationBrief(value: unknown): ScriptCreationBrief {
  return readScriptCreationBrief(value, true);
}

/** Recommendations start from an idea; counts and optional requirements are editable suggestions. */
export function scriptRecommendationBriefError(brief: ScriptCreationBrief): string {
  if (typeof brief.idea !== "string" || !brief.idea.trim()) return "先描述你想讲的故事。";
  if (brief.idea.length > 4000) return "故事想法最多 4000 字符。";
  return "";
}

export function validatedScriptRecommendationBrief(brief: ScriptCreationBrief): ScriptCreationBrief {
  const error = scriptRecommendationBriefError(brief);
  if (error) throw Error(error);
  const defaults = defaultScriptCreationBrief();
  const valid = (value: number, min: number, max: number) => Number.isInteger(value) && value >= min && value <= max;
  return validatedScriptCreationBrief({
    ...brief,
    characterCount: valid(brief.characterCount, 1, 20) ? brief.characterCount : defaults.characterCount,
    sceneCount: valid(brief.sceneCount, 1, 20) ? brief.sceneCount : defaults.sceneCount,
    durationSeconds: valid(brief.durationSeconds, 10, 3600) ? brief.durationSeconds : defaults.durationSeconds,
  });
}

export function scriptCreationBriefError(brief: ScriptCreationBrief): string {
  try { validatedScriptCreationBrief(brief); return ""; }
  catch (cause) { return cause instanceof Error ? cause.message : "剧本创作要求无效，请重新填写。"; }
}
