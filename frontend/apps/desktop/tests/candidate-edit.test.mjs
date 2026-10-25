import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const Dialog = (await server.ssrLoadModule("/src/components/workbench/CandidateEditDialog.vue")).default;
const { workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const candidate = { id: 51, title: "客厅画面", shotNo: 2, url: "/image.png" };
const model = { id: 9, displayName: "看图模型", priceReady: true, acceptsImages: true };
const quote = { stage: "IMAGES", totalMicro: "1000000", availableMicro: "5000000", blockers: [],
  lines: [{ kind: "IMAGE", modelId: 3, modelName: "图片编辑模型", units: 1, subtotalMicro: "1000000" }] };
const button = (host, text) => host.nodes().find(n => n.tag === "button" && textOf(n).includes(text));
async function setup(context, mode = "modify", extra = {}) {
  context.mock.method(workbenchApi, "imageEditContext", async () => ({ prompt: "原始画面" }));
  let closed = 0, submitted = 0;
  const host = await mountComponent(context, Dialog, { open: true, candidate, mode, ownerId: 7, projectId: 8,
    textModel: model, effort: null, onClose: () => closed++, onSubmitted: () => submitted++, ...extra });
  await settle();
  return { ...host, closed: () => closed, submitted: () => submitted };
}

test("单图修改先报价；重复点击只提交一次，网络失败后保留输入并复用请求标识", async context => {
  context.mock.method(workbenchApi, "imageQuote", async () => quote);
  const calls = []; let release;
  context.mock.method(workbenchApi, "imageRedo", async (...args) => {
    calls.push(args);
    if (calls.length === 1) { await new Promise(resolve => { release = resolve; }); throw new Error("连接中断"); }
    return { id: 1 };
  });
  const host = await setup(context);
  await click(button(host, "查看单张重绘报价"));
  assert.equal(calls.length, 0);
  await click(button(host, "确认重绘这张图片"));
  await click(button(host, "正在提交"));
  assert.equal(calls.length, 1);
  assert.equal(host.closed(), 0);
  release(); await settle();
  assert.ok(host.nodes().some(n => n.tag === "textarea" && n.value === "原始画面"));
  assert.ok(textOf(host.body).includes("连接中断"));
  await click(button(host, "确认重绘这张图片"));
  assert.equal(calls.length, 2);
  assert.deepEqual(calls[0], calls[1]);
  assert.equal(calls[0][0], 51);
  assert.equal(calls[0][4], 3);
  assert.equal(host.submitted(), 1);
  assert.equal(host.closed(), 1);
});

test("切换目标后忽略晚到报价", async context => {
  let release;
  context.mock.method(workbenchApi, "imageQuote", () => new Promise(resolve => { release = resolve; }));
  const host = await setup(context);
  await click(button(host, "查看单张重绘报价"));
  host.props.value = { ...host.props.value, candidate: { ...candidate, id: 52 } };
  await settle(); release(quote); await settle();
  assert.ok(button(host, "查看单张重绘报价"));
  assert.equal(button(host, "确认重绘这张图片"), undefined);
});

test("优化携带指定图片并走原会话，不触发媒体；不会写入主输入框草稿", async context => {
  const calls = []; let media = 0, drafts = 0;
  context.mock.method(workbenchApi, "send", async (...args) => { calls.push(args); return []; });
  context.mock.method(workbenchApi, "imageRedo", async () => { media++; });
  context.mock.method(workbenchApi, "draft", async () => { drafts++; });
  const host = await setup(context, "optimize");
  const textarea = host.nodes().filter(n => n.tag === "textarea")[1];
  textarea.props["onUpdate:modelValue"]("请把背景改得明亮"); await settle();
  await click(button(host, "提交优化"));
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], 8);
  assert.equal(calls[0][1].candidateId, 51);
  assert.equal(calls[0][1].textModelId, 9);
  assert.ok(calls[0][1].text.includes("请把背景改得明亮"));
  assert.equal(media, 0);
  assert.equal(drafts, 0);
  assert.equal(host.submitted(), 1);
});

test("无看图能力明确阻止优化", async context => {
  const host = await setup(context, "optimize", { textModel: { ...model, acceptsImages: false } });
  assert.ok(textOf(host.body).includes("不支持看图"));
  assert.equal(button(host, "提交优化").props.disabled, true);
});

test("报价后修改描述使旧报价失效，必须重新获取单张报价", async context => {
  context.mock.method(workbenchApi, "imageQuote", async () => quote);
  const host = await setup(context);
  await click(button(host, "查看单张重绘报价"));
  const textarea = host.nodes().find(n => n.tag === "textarea");
  textarea.props["onUpdate:modelValue"]("新的画面描述"); await settle();
  assert.ok(button(host, "查看单张重绘报价"));
  assert.equal(button(host, "确认重绘这张图片"), undefined);
});
