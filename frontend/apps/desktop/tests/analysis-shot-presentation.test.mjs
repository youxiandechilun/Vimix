import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { analysisShotRows, findingEvidenceTime, shotTranscript, hasShotDescription } =
  await server.ssrLoadModule("/src/pages/references/analysis-presentation.ts");
const { default: AnalysisShots } = await server.ssrLoadModule("/src/pages/references/AnalysisShots.vue");
const shot = (startSec, endSec, extra = {}) => ({ startSec, endSec, framing: null, subject: null, action: null,
  scene: null, subtitle: null, transition: null, evidenceFrame: null, ...extra });
const report = extra => ({ coverage: "", shots: [], transcript: [], findings: [], structure: null, template: null,
  uncertainties: [], ...extra });
const frame = () => ({ url: null, status: "empty", retryDisabled: false, loaded() {}, failed() {}, retry() {} });

test("旧报告的抽样帧编号不会冒充镜头序号；只有明确时间才可定位证据", () => {
  const legacy = report({ shots: Array.from({ length: 80 }, (_, i) => shot(i * 5, i * 5 + 5)) });
  assert.equal(findingEvidenceTime(legacy, "frame-12"), null);
  assert.equal(findingEvidenceTime(legacy, "frame-12；05:14.25"), 314.25);
  assert.equal(findingEvidenceTime(legacy, "01:02:03"), 3723);
  assert.equal(findingEvidenceTime(legacy, "00:99"), null);
});

test("证据使用服务端帧时刻；新取的浏览预览与分析证据分开", () => {
  const data = report({ shots: [shot(0, 3), shot(3, 7), shot(7, 12)], visualCoverage: {
    totalShots: 3, sampledShots: 1, describedShots: 1, complete: false,
    frames: [{ label: "frame-12", shotIndex: 2, atSec: 5.6 }],
  } });
  const rows = analysisShotRows(data);
  assert.equal(findingEvidenceTime(data, "依据 FRAME-12"), 5.6);
  assert.equal(rows[0].previewAt, 1.5);
  assert.equal(rows[0].evidenceAt, null);
  assert.equal(rows[1].previewAt, 5.6);
  assert.equal(rows[1].evidenceAt, 5.6);
  assert.equal(rows[2].previewAt, 9.5);
});

test("纯时间轴、字幕和占位文案不算画面已描述", () => {
  assert.equal(hasShotDescription(shot(0, 3, { subtitle: "手机里多了消息" })), false);
  assert.equal(hasShotDescription(shot(0, 3, { framing: "—", subject: "未描述", action: "未知" })), false);
  assert.equal(hasShotDescription(shot(0, 3, { subject: "手中拿着红绳" })), true);
  assert.equal(analysisShotRows(report({ shots: [shot(null, null)] }))[0].previewAt, null);
});

test("镜头口播按真实时间交集匹配，缺时间戳及相邻边界的口播不猜配", () => {
  const data = report({ transcript: [
    { startSec: 0, endSec: 3, text: "开场口播", source: "ASR" },
    { startSec: 3, endSec: 5, text: "下一镜口播", source: "ASR" },
    { startSec: 4, endSec: null, text: "带起始时间", source: "ASR" },
    { startSec: null, endSec: null, text: "没有时间戳", source: "ASR" },
  ] });
  assert.equal(shotTranscript(data, shot(0, 3)), "开场口播");
  assert.equal(shotTranscript(data, shot(3, 7)), "下一镜口播 带起始时间");
  assert.equal(shotTranscript(data, shot(7, 12)), "");
  assert.equal(shotTranscript(data, shot(null, null)), "");
});

test("旧版稀疏报告显示缺失范围及对应口播，保留文字来源的不确定性", async context => {
  const data = report({ shots: [shot(0, 3, { subject: "中心标题" }), shot(3, 7, { subtitle: "手机里多了很多消息" })],
    transcript: [{ startSec: 3, endSec: 7, text: "你和他谈恋爱以后", source: "ASR" }] });
  const view = await mountComponent(context, AnalysisShots, { report: data, preview: frame, playable: false });
  const content = textOf(view.host);
  assert.match(content, /已描述 1 \/ 2/);
  assert.match(content, /旧版未记录逐镜取证范围/);
  assert.match(content, /1 个镜头尚无画面描述/);
  assert.match(content, /对应口播 · 语音转写/);
  assert.match(content, /你和他谈恋爱以后/);
  assert.match(content, /原报告文字（来源未标注）/);
  assert.match(content, /本版仅记录了镜头时间/);
  assert.equal(view.nodes().filter(node => node.tag === "article").length, 2);
  assert.equal(view.nodes().some(node => textOf(node) === "分析证据帧"), false);
});

test("已取证镜头显示实际画面与声音，定位只响应可播放的真实镜头时间", async context => {
  const calls = [];
  const data = report({ shots: [shot(3, 7, { framing: "中景", subject: "坐在桌边的人", action: "把红绳放到桌上", subtitle: "图个平安" })],
    visualCoverage: { totalShots: 1, sampledShots: 1, describedShots: 1, complete: true,
      frames: [{ label: "frame-1", shotIndex: 1, atSec: 5 }] } });
  const view = await mountComponent(context, AnalysisShots, { report: data, preview: frame, playable: true, onSeek: sec => calls.push(sec) });
  const content = textOf(view.host);
  assert.match(content, /画面取证 1 \/ 1/);
  assert.match(content, /把红绳放到桌上/);
  assert.match(content, /画面字幕/);
  assert.match(content, /分析证据帧/);
  await click(view.nodes().find(node => node.props["aria-label"] === "定位到镜头 1"));
  assert.deepEqual(calls, [3]);
});
