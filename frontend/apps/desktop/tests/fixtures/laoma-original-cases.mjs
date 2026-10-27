export const project = { id: "parity-project", scriptText: "林夏：你好。", visualStyle: "真人写实",
  characters: [{ id: "c1", name: "林夏", description: "年轻女性", voiceDescription: "清晰自然女声" }],
  scenes: [{ id: "s1", name: "客厅", description: "客厅" }], props: [] };
export const input = template => ({ project, chunk: project.scriptText, duration: 15, template, modelId: "text-model",
  singleRequestKey: "30d65913-9d34-4a83-8e3f-e905a5f336b1", previous: [], precedingScript: "", precedingSource: "",
  requireContinuity: true, requireSourceActions: true });
export const director15Response = JSON.stringify({ format: "d15c2", v: [["C1", "清晰自然女声"]], shots: [
  { t: "问候", s: "S1", c: ["C1"], p: [], l: [["C1", "L1"]], a: [], st: "林夏坐在客厅。",
    b: [[15, "中景", "固定", "林夏平静地问候。", ["D1"], { w: "d", a: 0, q: 0, e: "林夏仍坐在客厅。", p: "自然平静。" }]] },
] });
export const legacyResponse = JSON.stringify({ shots: [{ title: "问候", sceneName: "客厅", timeline: [
  { startSeconds: 0, endSeconds: 15, shotSize: "中景", camera: "固定", action: "林夏平静地问候。", speaker: "林夏", dialogueIds: [1], actionIds: [],
    continuityState: { start: "林夏在客厅，姿态未知", end: "林夏在客厅，姿态未知", domain: "客厅|现实|D1", changeAt: "none", evidence: "" } },
], structuredPrompt: { characters: ["林夏"], scenes: ["客厅"], props: [], voiceBindings: [{ character: "林夏", voice: "清晰自然女声" }],
  sceneState: "林夏在客厅，姿态未知", performance: "自然平静", continuity: "林夏在客厅，姿态未知", visualStyle: "真人写实" } }] });
export function rawShot(text = "你好。", overrides = {}) {
  return { title: "问候", sceneName: "客厅", durationSeconds: 15, visual: "林夏说话。", dialogue: text, prompt: "",
    timeline: [{ startSeconds: 0, endSeconds: 15, shotSize: "中景", camera: "固定", action: "林夏说话。", dialogue: text, speaker: "林夏",
      continuityState: { start: "林夏坐在沙发。", end: "林夏坐在沙发。", domain: "客厅|现实|D1", changeAt: "none", evidence: "" } }],
    structuredPrompt: { characters: ["林夏"], scenes: ["客厅"], props: [], voiceBindings: [{ character: "林夏", voice: "清晰自然女声" }],
      sceneState: "林夏坐在沙发。", performance: "自然平静", continuity: "林夏坐在沙发。", visualStyle: "真人写实", globalRules: "" }, ...overrides };
}
