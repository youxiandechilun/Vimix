import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const CastStudio = (await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const { assetApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { hasAssetImage, missingAssetGenerationOrder } = await server.ssrLoadModule("/src/creation/asset-workflow.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const classed = (node, name) => String(node?.props.class ?? "").split(" ").includes(name);
const image = view => view.nodes().find(node => classed(node, "reference-frame"))?.children.find(node => node.tag === "img");
const waitFor = async condition => {
  const end = Date.now() + 3000;
  while (!condition() && Date.now() < end) await settle();
  assert.ok(condition(), "expected finished-image state did not arrive");
};
const deferred = () => { let resolve; return { promise: new Promise(done => { resolve = done; }), resolve: value => resolve(value) }; };
const definitions = () => [
  { id: "person", kind: "character", name: "林夏", description: "短发青年", voiceDescription: "沉静", referenceAssetIds: [8], referenceImages: ["/aux.png"] },
  { id: "scene", kind: "scene", name: "咖啡店", description: "临街空间", referenceAssetIds: [8], referenceImages: ["/aux.png"] },
  { id: "prop", kind: "prop", name: "信封", description: "牛皮纸信封", referenceAssetIds: [8], referenceImages: ["/aux.png"] },
];
async function cast(context, extra = {}, overrides = {}) {
  const calls = { generate: [], batches: [], adopt: [], get: [], upload: [], make: 0, resume: 0 };
  const library = [{ id: 31, name: "素材库成品31", assetType: "IMAGE", url: "/library-31.png" },
    { id: 32, name: "素材库成品32", assetType: "IMAGE", url: "/library-32.png" }];
  context.mock.method(assetApi, "list", async () => ({ list: library, total: library.length }));
  context.mock.method(assetApi, "get", async id => { calls.get.push(id); return overrides.get ? overrides.get(id) : { asset: library.find(asset => asset.id === id) }; });
  context.mock.method(assetApi, "upload", async (type, file) => { calls.upload.push([type, file]); return overrides.upload ? overrides.upload(type, file) : { asset: { id: 99, assetType: "IMAGE", url: "/uploaded-finished.png" } }; });
  let view;
  view = await mountComponent(context, CastStudio, { modelValue: definitions(), visualStyle: "电影写实", ...extra,
    "onUpdate:modelValue": value => { view.props.value = { ...view.props.value, modelValue: value }; },
    onGenerate: asset => calls.generate.push(asset), "onGenerate-many": assets => calls.batches.push(assets),
    "onAdopt-result": asset => calls.adopt.push(asset),
    onMake: () => calls.make++, "onPipeline-resume": () => calls.resume++,
  });
  return { view, calls };
}
async function category(view, label) {
  await click(view.nodes().find(node => node.tag === "button" && classed(node.parent, "asset-categories") && textOf(node).startsWith(label)));
}
async function selectFinished(view, number = 31) {
  await click(button(view, "从素材库选择成品图")); await settle();
  assert.ok(view.nodes().some(node => node.props.role === "dialog" && textOf(node).includes("选择设定成品图")));
  await click(button(view, `素材库成品${number}`));
}

test("角色、场景、物品都可从素材库直接选择成品，预览和持久来源正确且不改辅助图或触发生成", async context => {
  for (const [label, id] of [["角色", "person"], ["场景", "scene"], ["物品", "prop"]]) {
    await context.test(label, async child => {
      const { view, calls } = await cast(child); await category(view, label);
      const before = JSON.parse(JSON.stringify(view.props.value.modelValue.find(asset => asset.id === id)));
      await selectFinished(view); await waitFor(() => view.props.value.modelValue.find(asset => asset.id === id)?.imageSource === "LIBRARY");
      const selected = view.props.value.modelValue.find(asset => asset.id === id);
      assert.equal(selected.assetId, 31); assert.equal(selected.imageUrl, "/library-31.png");
      assert.equal(selected.description, before.description); assert.equal(selected.voiceDescription, before.voiceDescription);
      assert.deepEqual(selected.referenceAssetIds, [8]); assert.deepEqual(selected.referenceImages, ["/aux.png"]);
      assert.ok(button(view, "成品图 1")); assert.equal(image(view)?.props.src, "/library-31.png");
      assert.equal(readStudio({ ...emptyStudio(), assets: view.props.value.modelValue }).assets.find(asset => asset.id === id).imageSource, "LIBRARY");
      assert.equal(hasAssetImage(selected), true); assert.equal(missingAssetGenerationOrder(view.props.value.modelValue).some(asset => asset.id === id), false);
      assert.deepEqual(calls.generate, []); assert.deepEqual(calls.batches, []); assert.deepEqual(calls.adopt, []); assert.deepEqual(calls.upload, []);
    });
  }
});

test("三类直接上传成品均即时显示，已有或晚到的AI候选不会盖住用户上传图片", async context => {
  for (const [label, id] of [["角色", "person"], ["场景", "scene"], ["物品", "prop"]]) {
    await context.test(label, async child => {
      const { view, calls } = await cast(child, { generatedImages: { [id]: "/old-ai.png" } }); await category(view, label);
      const file = { type: "image/png", name: `${label}成品.png` };
      await labelled(view, "上传设定成品图").props.onChange({ target: { files: [file], value: "selected" } }); await settle();
      assert.equal(view.props.value.modelValue.find(asset => asset.id === id).imageSource, "UPLOAD");
      assert.equal(image(view)?.props.src, "/uploaded-finished.png"); assert.equal(button(view, "确认并固定设定图"), undefined);
      view.props.value = { ...view.props.value, generatedImages: { [id]: "/late-old-job.png" } }; await settle();
      assert.equal(image(view)?.props.src, "/uploaded-finished.png"); assert.equal(button(view, "确认并固定设定图"), undefined);
      assert.deepEqual(view.props.value.modelValue.find(asset => asset.id === id).referenceAssetIds, [8]);
      assert.deepEqual(calls.upload, [["IMAGE", file]]); assert.deepEqual(calls.generate, []);
    });
  }
});

test("素材库成品压住旧AI结果，明确重新生成后可查看并固定新AI候选，切回设定仍默认显示自己的成品", async context => {
  const { view, calls } = await cast(context, { generatedImages: { person: "/old-ai.png" } });
  await selectFinished(view); await waitFor(() => image(view)?.props.src === "/library-31.png");
  view.props.value = { ...view.props.value, generatedImages: { person: "/late-old-ai.png" } }; await settle();
  assert.equal(image(view)?.props.src, "/library-31.png"); assert.equal(button(view, "确认并固定设定图"), undefined);
  await click(button(view, "查看生成结果")); assert.equal(image(view)?.props.src, "/late-old-ai.png");
  assert.equal(calls.generate.length, 0); assert.ok(button(view, "确认并固定设定图"));
  await click(button(view, "查看当前成品图")); assert.equal(image(view)?.props.src, "/library-31.png");
  assert.equal(calls.generate.length, 0); assert.equal(button(view, "确认并固定设定图"), undefined);
  await click(button(view, "创作设定图")); assert.equal(calls.generate.length, 1);
  view.props.value = { ...view.props.value, generatedImages: {}, generatingIds: ["person"] }; await settle();
  view.props.value = { ...view.props.value, generatedImages: { person: "/new-ai.png" }, generatingIds: [] }; await settle();
  assert.equal(image(view)?.props.src, "/new-ai.png"); await click(button(view, "确认并固定设定图")); assert.equal(calls.adopt[0].id, "person");
  await category(view, "场景"); await category(view, "角色"); await click(button(view, "成品图 1"));
  assert.equal(image(view)?.props.src, "/library-31.png"); assert.equal(button(view, "确认并固定设定图"), undefined);
  await click(button(view, "查看生成结果")); assert.equal(image(view)?.props.src, "/new-ai.png");
  await click(button(view, "查看当前成品图")); assert.equal(image(view)?.props.src, "/library-31.png");
  assert.equal(calls.generate.length, 1); assert.equal(calls.adopt.length, 1);
});

test("切换设定后的迟到素材详情不覆盖原项或新项，也不把错误类型图片写入成品", async context => {
  const gate = deferred(), list = definitions(); list.splice(1, 0, { id: "second", kind: "character", name: "乔安", description: "长发" });
  const { view, calls } = await cast(context, { modelValue: list }, { get: () => gate.promise });
  await selectFinished(view); assert.deepEqual(calls.get, [31]);
  labelled(view, "当前素材设定").props["onUpdate:modelValue"]("second"); await settle();
  gate.resolve({ asset: { id: 31, assetType: "IMAGE", url: "/late.png" } }); await settle(); await settle();
  assert.equal(view.props.value.modelValue.some(asset => asset.assetId === 31), false);
  assert.equal(view.props.value.modelValue.some(asset => asset.imageSource), false);
  assert.equal(button(view, "成品图 0")?.props["aria-selected"], false);
});

test("素材库非图片或无有效预览被拒绝，原成品及辅助参考保持不变", async context => {
  for (const invalid of [{ id: 31, assetType: "VIDEO", url: "/video.mp4" }, { id: 31, assetType: "IMAGE", url: "" }, { id: 32, assetType: "IMAGE", url: "/wrong.png" }]) {
    await context.test(JSON.stringify(invalid), async child => {
      const original = { ...definitions()[0], assetId: 9, imageUrl: "/current.png", imageSource: "LIBRARY" };
      const { view } = await cast(child, { modelValue: [original] }, { get: async () => ({ asset: invalid }) });
      await selectFinished(view); await waitFor(() => view.nodes().some(node => node.props.role === "alert" && textOf(node).includes("请选择可用的图片素材")));
      assert.deepEqual(view.props.value.modelValue[0], original); assert.match(textOf(view.host), /请选择可用的图片素材/);
    });
  }
});

test("选择成品期间修改描述后不把旧选择套用到新设定", async context => {
  const gate = deferred(), { view } = await cast(context, {}, { get: () => gate.promise });
  await selectFinished(view);
  labelled(view, "设定描述").props.onInput({ target: { value: "用户刚改成银色长发" } }); await settle();
  gate.resolve({ asset: { id: 31, assetType: "IMAGE", url: "/old-selection.png" } });
  await waitFor(() => textOf(view.host).includes("选择期间设定已变化"));
  assert.equal(view.props.value.modelValue[0].description, "用户刚改成银色长发");
  assert.equal(view.props.value.modelValue[0].assetId, undefined); assert.equal(view.props.value.modelValue[0].imageSource, undefined);
  assert.deepEqual(view.props.value.modelValue[0].referenceAssetIds, [8]);
});

test("旧主参考仍只作为参考，新显式主参考入口不会冒充素材库成品", async context => {
  const original = { ...definitions()[0], assetId: 9, imageUrl: "/legacy-ref.png" };
  const { view, calls } = await cast(context, { modelValue: [original] });
  await click(button(view, "成品图 0")); assert.equal(image(view), undefined);
  await click(button(view, "参考图")); assert.equal(image(view)?.props.src, "/legacy-ref.png");
  await click(button(view, "选择主参考图")); await settle(); await click(button(view, "素材库成品32"));
  await waitFor(() => view.props.value.modelValue[0].mainReferenceAssetId === 32);
  assert.equal(view.props.value.modelValue[0].assetId,9);
  assert.equal(view.props.value.modelValue[0].imageSource, undefined); assert.ok(button(view, "成品图 0"));
  assert.equal(image(view)?.props.src, "/library-32.png"); assert.deepEqual(view.props.value.modelValue[0].referenceAssetIds, [8]);
  assert.deepEqual(calls.generate, []);
});

test("LIBRARY来源支持持久校验，未知来源被拒绝，固定后的成品不能直接替换", async context => {
  const original = { ...definitions()[0], assetId: 9, imageUrl: "/finished.png", imageSource: "LIBRARY", identityLocked: true };
  assert.equal(readStudio({ ...emptyStudio(), assets: [original] }).assets[0].imageSource, "LIBRARY");
  assert.throws(() => readStudio({ ...emptyStudio(), assets: [{ ...original, imageSource: "UNTRUSTED" }] }), /设定|数据|素材/);
  const { view, calls } = await cast(context, { modelValue: [original] });
  assert.equal(button(view, "上传成品图").props.disabled, true); assert.equal(button(view, "从素材库选择成品图").props.disabled, true);
  assert.equal(await click(button(view, "从素材库选择成品图")), false); assert.deepEqual(calls.get, []);
});

test("自动回填后该项详情和列表同步更新，分类保持图标",async context=>{
 const {view,calls}=await cast(context,{autoFill:true,generatedImages:{person:"/generated-person.png"}});
 await settle();assert.equal(image(view)?.props.src,"/generated-person.png");assert.equal(button(view,"确认并固定设定图"),undefined);
 view.props.value={...view.props.value,modelValue:view.props.value.modelValue.map(asset=>asset.id==="person"?{...asset,assetId:88,imageUrl:"/project-person.png",imageSource:"GENERATED"}:asset),generatedImages:{}};await settle();await settle();
 assert.equal(image(view)?.props.src,"/project-person.png");
 const listImage=view.nodes().find(node=>classed(node,"asset-select")).children.find(node=>node.tag==="img");
 assert.equal(listImage.props.src,"/project-person.png");
 assert.equal(view.nodes().filter(node=>classed(node,"category-icon")).length,3);
 assert.equal(view.nodes().some(node=>node.tag==="img"&&classed(node.parent?.parent,"asset-categories")),false);
 assert.equal(calls.generate.length,0);assert.equal(calls.adopt.length,0);
});

test("三类无图设定不能固定，保护操作在标题下解释缺图且保留创作入口", async context => {
  for (const [label, id] of [["角色", "person"], ["场景", "scene"], ["物品", "prop"]]) {
    await context.test(label, async child => {
      const { view, calls } = await cast(child, { autoFill: true }); await category(view, label);
      const protect = button(view, "保护设定（可选）");
      assert.match(protect.props.title, /先创作设定图/);
      assert.equal(await click(protect), true);
      const alert = view.nodes().find(node => node.props.role === "alert");
      assert.match(textOf(alert), /还没有可保护的设定图/);
      assert.match(textOf(alert), /创作、上传或从素材库选择成品图/);
      const detail = view.nodes().find(node => classed(node, "asset-detail"));
      const grid = detail.children.findIndex(node => classed(node, "detail-grid"));
      assert.ok(detail.children.indexOf(alert) >= 0 && detail.children.indexOf(alert) < grid, "错误须位于详情表单前，不藏到页面末尾");
      assert.equal(protect.props["aria-describedby"], "cast-setting-error");
      assert.equal(view.props.value.modelValue.find(asset => asset.id === id).identityLocked, undefined);
      assert.equal(button(view, "创作设定图").props.disabled, false);
      assert.deepEqual(calls.generate, []); assert.deepEqual(calls.adopt, []); assert.deepEqual(calls.upload, []);
    });
  }
});

test("三类关联真实成品后均可保护并通过原解锁确认修改，清除旧缺图错误", async context => {
  for (const [label, id] of [["角色", "person"], ["场景", "scene"], ["物品", "prop"]]) {
    await context.test(label, async child => {
      const { view, calls } = await cast(child, { autoFill: true }); await category(view, label);
      await click(button(view, "保护设定（可选）"));
      await selectFinished(view); await waitFor(() => view.props.value.modelValue.find(asset => asset.id === id)?.imageSource === "LIBRARY");
      await click(button(view, "保护设定（可选）"));
      assert.equal(view.props.value.modelValue.find(asset => asset.id === id).identityLocked, true);
      assert.equal(view.nodes().some(node => node.props.role === "alert"), false);
      assert.equal(labelled(view, "设定描述").props.disabled, true);
      await click(button(view, "修改设定"));
      assert.equal(view.props.value.modelValue.find(asset => asset.id === id).identityLocked, true);
      const dialog = view.nodes().find(node => node.props.role === "dialog" && textOf(node).includes("解锁设定"));
      assert.ok(dialog);
      await click(button(view, "解锁设定"));
      assert.equal(view.props.value.modelValue.find(asset => asset.id === id).identityLocked, false);
      assert.equal(labelled(view, "设定描述").props.disabled, false);
      assert.deepEqual(calls.generate, []); assert.deepEqual(calls.adopt, []);
    });
  }
});

test("暂停队列提供继续原制作，调用恢复事件而不新建制作，运行后恢复入口收起", async context => {
  const { view, calls } = await cast(context, { autoFill: true, pipelinePending: true, pipelineStatus: "等待处理" });
  assert.equal(button(view, "一键生成制作"), undefined);
  assert.equal(await click(button(view, "继续原制作")), true);
  assert.equal(calls.resume, 1); assert.equal(calls.make, 0);
  assert.deepEqual(calls.generate, []); assert.deepEqual(calls.batches, []);
  view.props.value = { ...view.props.value, pipelineRunning: true }; await settle();
  assert.equal(button(view, "继续原制作"), undefined);
  assert.ok(button(view, "停止制作"));
  view.props.value = { ...view.props.value, pipelineRunning: false, pipelinePending: false }; await settle();
  assert.equal(button(view, "继续原制作"), undefined);
  assert.ok(button(view, "一键生成制作"));
});


const assetStatus=(view,name)=>{
 const row=view.nodes().find(node=>classed(node,'asset-row')&&node.children.some(child=>classed(child,'asset-select')&&child.children.some(detail=>detail.children?.some(label=>label.tag==='strong'&&textOf(label)===name))));
 const status=row?.children.find(node=>classed(node,'asset-select'))?.children.find(node=>node.tag==='div')?.children.find(node=>classed(node,'asset-status'));
 assert.ok(status,`missing status for ${name}`);return textOf(status);
};
const generatingCover=view=>view.nodes().find(node=>classed(node,'asset-generating'));
const previewFrame=view=>view.nodes().find(node=>classed(node,'reference-frame'));

test('资料未齐的空白项不沿用任务忙态或候选，可查看旧已绑定图片且批量补图跳过空白',async context=>{
 const assets=[
  {id:'draft',kind:'character',name:'未命名人物',description:''},
  {id:'old',kind:'character',name:'未命名人物 2',description:'',assetId:133,imageUrl:'/old-blank.png',imageSource:'GENERATED',identityLocked:true},
  {id:'ready',kind:'character',name:'陆星',description:'',imagePrompt:'舞台灯下的歌手'},
 ];
 const {view,calls}=await cast(context,{modelValue:assets,autoFill:true,generatingIds:['draft','old'],generatedImages:{draft:'/late-draft.png'}});
 assert.equal(assetStatus(view,'未命名人物'),'资料待完善');assert.equal(assetStatus(view,'未命名人物 2'),'资料待完善');
 assert.equal(previewFrame(view).props['aria-busy'],false);assert.equal(generatingCover(view),undefined);
 assert.equal(image(view),undefined);assert.ok(!view.nodes().some(node=>node.tag==='img'&&node.props.src==='/late-draft.png'));
 assert.equal(await click(button(view,'创作设定图')),false);assert.match(textOf(view.host),/名称/);
 assert.equal(button(view,'上传成品图').props.disabled,false);

 await click(button(view,'全部未生成'));
 assert.deepEqual(calls.batches.map(batch=>batch.map(asset=>asset.id)),[['ready']]);
 labelled(view,'当前素材设定').props['onUpdate:modelValue']('old');await settle();await settle();
 assert.equal(image(view)?.props.src,'/old-blank.png');assert.equal(generatingCover(view),undefined);
 assert.equal(button(view,'放大查看').props.disabled,false);assert.equal(button(view,'创作设定图').props.disabled,true);
 assert.deepEqual(calls.generate,[]);assert.deepEqual(calls.adopt,[]);
});

test('七项同批仍在核实时已采用的小满和灯牌显示真实成品与固定状态，不被整批busy遮住',async context=>{
 const assets=[
  {id:'lu',kind:'character',name:'陆星',description:'歌手'},
  {id:'xiao',kind:'character',name:'小满',description:'观众',assetId:201,imageUrl:'/owned-xiaoman.png',imageSource:'GENERATED',identityLocked:true},
  {id:'passage',kind:'scene',name:'演唱会散场通道',description:'散场通道'},
  {id:'stage',kind:'scene',name:'空荡舞台',description:'空舞台'},
  {id:'pass',kind:'prop',name:'工作证',description:'工作证'},
  {id:'sign',kind:'prop',name:'应援灯牌',description:'手持灯牌',assetId:202,imageUrl:'/owned-light-sign.png',imageSource:'GENERATED',identityLocked:true},
  {id:'after',kind:'prop',name:'签名后',description:'签名物件'},
 ];
 const{view,calls}=await cast(context,{modelValue:assets,autoFill:true,generatingIds:assets.map(asset=>asset.id),generatedImages:{xiao:'/candidate-xiaoman.png',sign:'/candidate-light-sign.png'},pipelineRunning:true,pipelineStatus:'已完成 2 / 7'});
 assert.equal(assetStatus(view,'陆星'),'任务处理中');assert.equal(assetStatus(view,'小满'),'设定已固定');assert.ok(generatingCover(view));
 labelled(view,'当前素材设定').props['onUpdate:modelValue']('xiao');await settle();await settle();
 assert.equal(image(view)?.props.src,'/owned-xiaoman.png');assert.equal(generatingCover(view),undefined);assert.equal(previewFrame(view).props['aria-busy'],false);
 assert.match(textOf(view.host),/已自动固定/);assert.match(textOf(view.host),/已完成 2 \/ 7/);assert.equal(button(view,'放大查看').props.disabled,false);
 await category(view,'物品');labelled(view,'当前素材设定').props['onUpdate:modelValue']('sign');await settle();await settle();
 assert.equal(assetStatus(view,'应援灯牌'),'设定已固定');assert.equal(assetStatus(view,'工作证'),'任务处理中');assert.equal(image(view)?.props.src,'/owned-light-sign.png');assert.equal(generatingCover(view),undefined);
 assert.deepEqual(calls.generate,[]);assert.deepEqual(calls.batches,[]);assert.deepEqual(calls.adopt,[]);assert.deepEqual(calls.upload,[]);
});

test('新成品自动采用后从生成预览切回受控图片，其他项运行和候选地址晚到不改变当前成品',async context=>{
 const{view,calls}=await cast(context,{autoFill:true});await click(button(view,'创作设定图'));assert.equal(calls.generate.length,1);
 view.props.value={...view.props.value,generatingIds:['person','scene'],pipelineRunning:true};await settle();assert.ok(generatingCover(view));
 view.props.value={...view.props.value,generatedImages:{person:'/provider-candidate.png'},modelValue:view.props.value.modelValue.map(asset=>asset.id==='person'?{...asset,assetId:88,imageUrl:'/adopted-controlled.png',imageSource:'GENERATED'}:asset)};await settle();await settle();
 assert.equal(image(view)?.props.src,'/adopted-controlled.png');assert.equal(generatingCover(view),undefined);assert.equal(assetStatus(view,'林夏'),'已生成并回填');
 view.props.value={...view.props.value,generatedImages:{person:'/late-provider-url.png'}};await settle();assert.equal(image(view)?.props.src,'/adopted-controlled.png');
 await click(button(view,'查看生成结果'));assert.equal(image(view)?.props.src,'/late-provider-url.png');assert.equal(generatingCover(view),undefined);
 await click(button(view,'查看当前成品图'));assert.equal(image(view)?.props.src,'/adopted-controlled.png');assert.equal(calls.generate.length,1);assert.equal(calls.adopt.length,0);
});

test('已有上传成品的重新生成等待保留可查看原图，没有成品的当前设定才显示制作遮层',async context=>{
 const assets=definitions();Object.assign(assets[0],{assetId:9,imageUrl:'/kept-upload.png',imageSource:'UPLOAD'});
 const{view}=await cast(context,{modelValue:assets,generatingIds:['person','scene'],pipelineRunning:true});
 assert.equal(assetStatus(view,'林夏'),'已上传成品图');assert.equal(image(view)?.props.src,'/kept-upload.png');assert.equal(generatingCover(view),undefined);
 await category(view,'场景');assert.equal(assetStatus(view,'咖啡店'),'任务处理中');assert.ok(generatingCover(view));assert.equal(previewFrame(view).props['aria-busy'],true);
});

test('旧项目上传晚到不会覆盖已重新挂载的新项目同ID成品或恢复旧spinner',async context=>{
 const gate=deferred();let old,uploading;
 await context.test('离开旧项目',async child=>{
  old=await cast(child,{modelValue:[definitions()[0]],generatingIds:['person']},{upload:()=>gate.promise});
  uploading=labelled(old.view,'上传设定成品图').props.onChange({target:{files:[{type:'image/png',name:'old-project.png'}],value:'old-project.png'}});
  await settle();assert.equal(old.calls.upload.length,1);
 });
 const fresh={...definitions()[0],assetId:300,imageUrl:'/new-project-owned.png',imageSource:'GENERATED',identityLocked:true};
 const current=await cast(context,{modelValue:[fresh],autoFill:true});
 gate.resolve({asset:{id:299,assetType:'IMAGE',url:'/late-old-project.png'}});await uploading;await settle();
 assert.equal(image(current.view)?.props.src,'/new-project-owned.png');assert.equal(generatingCover(current.view),undefined);assert.equal(old.view.props.value.modelValue[0].assetId,undefined);
 assert.equal(current.view.props.value.modelValue[0].assetId,300);assert.deepEqual(current.calls.generate,[]);assert.deepEqual(current.calls.adopt,[]);
});
