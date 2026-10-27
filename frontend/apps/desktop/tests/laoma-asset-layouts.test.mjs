import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { readFile } from "node:fs/promises";
import { createHash } from "node:crypto";
import ts from "typescript";
import { componentServer,mountComponent,settle,textOf,click } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const design=await server.ssrLoadModule("/src/creation/asset-design.ts");
const CastStudio=(await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const {ORIGINAL_SHARED}=await server.ssrLoadModule("/src/creation/laoma-kernel.js");
const asset=(kind,extra={})=>({id:kind,kind,name:"原设定",description:"保持原有外观和状态",...extra});
test("原ul布局下拉的顺序、默认值与实际画幅一致，旧场景正方形草稿继续保持",()=>{
  assert.deepEqual(design.assetLayoutOptions(asset("character")).map(value=>value.value),["无","单图","三视图","人物四视图","人物概念图","特写三视图"]);
  assert.deepEqual(design.assetLayoutOptions(asset("scene")).map(value=>value.value),["无","单图","单一场景视图","场景四视图横版","场景资产图板","场景概念图"]);
  assert.deepEqual(design.assetLayoutOptions(asset("prop")).map(value=>value.value),["无","单图","多宫格"]);
  assert.equal(design.assetDesignAspectRatio(asset("character")),"2:1");assert.equal(design.assetDesignAspectRatio(asset("scene")),"16:9");
  assert.equal(design.assetDesignAspectRatio(asset("character",{layoutStyle:"人物四视图"})),"3:4");
  assert.equal(design.assetDesignAspectRatio(asset("scene",{layoutStyle:"场景四视图"})),"1:1");
});
test("全部布局选项与原ul/na/fl逐项差分，资产prompt三函数源码散列保持原提取字节",async()=>{
  for(const [kind,label] of [["character","角色"],["scene","场景"],["prop","物品"]]) {
    const options=design.assetLayoutOptions(asset(kind));assert.deepEqual(options.map(({value,label})=>({value,label})),ORIGINAL_SHARED.ul(label));
    for(const option of options) {
      const current=asset(kind,{layoutStyle:option.value});
      assert.equal(design.assetDesignAspectRatio(current),ORIGINAL_SHARED.na(option.value,label,"1:1"));
      assert.equal(design.assetImageLayout(current).includeMainImage,ORIGINAL_SHARED.fl(option.value,label));
    }
  }
  const enginePath=resolve(import.meta.dirname,"../src/creation/laoma-asset-prompt-engine.js");
  const source=ts.createSourceFile(enginePath,await readFile(enginePath,"utf8"),ts.ScriptTarget.Latest,true,ts.ScriptKind.JS);
  const manifest=JSON.parse(await readFile(enginePath.replace(/\.js$/,".manifest.json"),"utf8"));
  for(const [name,expected] of Object.entries(manifest.functionSourceSha256)) {
    const node=source.statements.find(item=>ts.isFunctionDeclaration(item)&&item.name?.text===name);assert.ok(node);
    assert.equal(createHash("sha256").update(node.getText(source)).digest("hex"),expected);
  }
});
test("原fl参考规则：无/单图不偷偷加入成品；多视图加入主图，身份参考始终放第一张",()=>{
  const main=asset("character",{id:"main",assetId:1,imageUrl:"/main.png"});
  const look=asset("character",{id:"look",identityId:"main",assetId:2,imageUrl:"/own.png",referenceAssetIds:[3],referenceImages:["/aux.png"]});
  assert.deepEqual(design.resolveAssetReferenceIds(look,[main,look]),[1,2,3]);
  assert.deepEqual(design.resolveAssetReferenceIds({...look,layoutStyle:"单图"},[main,look]),[1,3]);
  assert.equal(design.assetDesignAspectRatio({...look,layoutStyle:"单图",imageAspectRatio:"4:3"}),"4:3");
});
test("原布局提示词按当前选项真实改变，物品板保留五区标题而单图不混入多宫格规则",()=>{
  const prop=asset("prop");const board=design.compileAssetDesignPrompt(prop,[prop],"");
  assert.match(board,/必须完整保留五个分区/);assert.match(board,/尺寸比例/);assert.match(board,/材质配色/);
  const single=design.compileAssetDesignPrompt({...prop,layoutStyle:"单图"},[prop],"");
  assert.match(single,/单张完整主体视图/);assert.doesNotMatch(single,/五个分区|尺寸比例区/);
  const scene=design.compileAssetDesignPrompt(asset("scene"),[],"");assert.match(scene,/16:9横向长方形/);assert.match(scene,/同一连续空间/);
});
test("布局控件改变真实设定并进入生成事件，固定布局锁比例，无/单图可手动调比例",async context=>{
  let view;const sent=[];
  view=await mountComponent(context,CastStudio,{modelValue:[asset("character")],visualStyle:"",onGenerate:value=>sent.push(value),
    "onUpdate:modelValue":value=>{view.props.value={...view.props.value,modelValue:value};}});
  const field=label=>view.nodes().find(node=>node.props["aria-label"]===label);
  assert.equal(field("设定图画面比例").props.disabled,true);
  field("设定图布局").props.onChange({target:{value:"人物四视图"}});await settle();
  assert.equal(view.props.value.modelValue[0].layoutStyle,"人物四视图");assert.equal(field("设定图画面比例").props.value,"3:4");
  await click(view.nodes().find(node=>node.tag==="button"&&textOf(node).trim()==="创作设定图"));assert.equal(sent[0].layoutStyle,"人物四视图");
  field("设定图布局").props.onChange({target:{value:"单图"}});await settle();assert.equal(field("设定图画面比例").props.disabled,false);
  field("设定图画面比例").props.onChange({target:{value:"4:3"}});await settle();assert.equal(view.props.value.modelValue[0].imageAspectRatio,"4:3");
});
