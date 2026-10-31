import assert from "node:assert/strict";
import type { ServerResponse } from "node:http";
import { test } from "node:test";
import { handleDevSimulator } from "../dev-simulator.js";

type Message = { role: string; content?: string; tool_calls?: { function: { name: string } }[] };
async function call(messages: Message[]) {
  let output = "";
  const response = { writeHead() {}, write(value: string) { output += value; }, end() {} } as unknown as ServerResponse;
  await handleDevSimulator(response, { model: "dev-fixture", messages,
    tools: ["vimix_media_evidence", "vimix_analysis_save", "vimix_analysis_get", "vimix_profile_save"]
      .map(name => ({ type: "function", function: { name } })) });
  for (const line of output.split("\n")) {
    if (!line.startsWith("data: {")) continue;
    const frame = JSON.parse(line.slice(6)) as { choices: { delta?: { tool_calls?: { function: { name: string; arguments: string } }[] } }[] };
    const result = frame.choices[0]?.delta?.tool_calls?.[0]?.function;
    if (result) return { name: result.name, args: JSON.parse(result.arguments) as Record<string, unknown> };
  }
  throw new Error("Expected simulated tool call");
}

test("单视频开发提炼保留提交名称与样本，creatorId为空且置信度初步", async () => {
  const messages: Message[] = [
    { role: "system", content: "单元用途：DISTILL\n参考视频ID：1280\n规则名称：关系反差\n分析ID：4" },
    { role: "user", content: "提炼独立视频规则" },
  ];
  const get = await call(messages);
  assert.equal(get.name, "vimix_analysis_get");
  messages.push({ role: "assistant", tool_calls: [{ function: { name: get.name } }] }, { role: "tool", content: "{}" });
  const save = await call(messages);
  assert.equal(save.name, "vimix_profile_save");
  assert.equal(save.args.creatorId, null);
  assert.equal(save.args.seriesName, "关系反差");
  assert.deepEqual(save.args.analysisIds, [4]);
  assert.equal(save.args.confidence, "PRELIMINARY");
});

test("博主多样本开发提炼继续使用原博主和系列", async () => {
  const save = await call([
    { role: "system", content: "单元用途：DISTILL\n博主ID：9\n系列：测评\n分析ID：1,2,3" },
    { role: "user", content: "提炼" },
    { role: "assistant", tool_calls: [{ function: { name: "vimix_analysis_get" } }] }, { role: "tool", content: "{}" },
  ]);
  assert.equal(save.args.creatorId, 9);
  assert.equal(save.args.seriesName, "测评");
  assert.equal(save.args.confidence, "STABLE");
});

test("80镜头开发分析连续请求全部页面并保存完整时间轴，失败帧不借用相邻标签", async () => {
  const cuts = Array.from({ length: 80 }, (_, i) => ({ startSec: i * 4, endSec: (i + 1) * 4 }));
  const messages: Message[] = [
    { role: "system", content: "单元用途：ANALYSIS\n参考视频ID：1280" }, { role: "user", content: "分析" },
  ];
  for (const start of [1, 25, 49, 73]) {
    const next = await call(messages);
    assert.equal(next.name, "vimix_media_evidence");
    assert.equal(next.args.startShot, start);
    assert.equal(next.args.maxFrames, 24);
    const end = Math.min(start + 23, cuts.length);
    const evidence = { shots: cuts, frames: Array.from({ length: end - start + 1 }, (_, i) => start + i)
      .filter(i => i !== 31).map(shotIndex => ({ label: `frame-${shotIndex}`, shotIndex, atSec: shotIndex * 4 - 2 })),
      page: { hasMore: end < cuts.length, nextStartShot: end < cuts.length ? end + 1 : null } };
    messages.push({ role: "assistant", tool_calls: [{ function: { name: next.name } }] },
      { role: "tool", content: JSON.stringify(evidence) + "\nframe-label：真实取帧时刻" });
  }
  const result = await call(messages);
  assert.equal(result.name, "vimix_analysis_save");
  const shots = result.args.shots as { startSec: number; endSec: number; evidenceFrame: string | null; action: string | null }[];
  assert.equal(shots.length, 80);
  assert.equal(shots[79]?.evidenceFrame, "frame-80");
  assert.equal(shots[30]?.evidenceFrame, null);
  assert.equal(shots[30]?.action, null);
  assert.equal(shots[31]?.evidenceFrame, "frame-32");
  assert.deepEqual(shots.map(s => [s.startSec, s.endSec]), cuts.map(s => [s.startSec, s.endSec]));
});
