import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer,mountComponent,click,textOf,settle} from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const Storyboard=(await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const source="场景：客厅\n林夏：我们现在出发。\n场景：车站\n林夏：我已经到站了。",parsed=parseScreenplay(source);
const button=(host,label)=>host.nodes().find(node=>node.tag==="button"&&textOf(node).trim()===label);
const labelled=(host,label)=>host.nodes().find(node=>node.props["aria-label"]===label);
async function setup(context,extra={}) {
  const shots=buildStoryboards(parsed.beats,{targetDurationSeconds:15}).map((shot,index)=>({...shot,imageUrl:`/image-${index}.png`,videoUrl:`/video-${index}.mp4`,imageCandidateId:100+index,videoCandidateId:200+index}));
  const calls={updates:[],build:0,ai:[],refine:[]};let host;
  host=await mountComponent(context,Storyboard,{shots,assets:parsed.assets,visualStyle:"电影写实",script:source,durationSeconds:15,aspectRatio:"16:9",valid:true,validationErrors:[],busy:false,stale:false,originalWorkflowOnly:true,aiEnabled:true,
    "onUpdate:shots":rows=>{calls.updates.push(rows);host.props.value={...host.props.value,shots:rows};},onBuild:()=>calls.build++,"onAi-build":()=>calls.ai.push("STORYBOARD"),"onAi-split":()=>calls.ai.push("STORYBOARD_SPLIT"),"onAi-detail":()=>calls.ai.push("STORYBOARD_DETAIL"),"onAi-regenerate":()=>calls.ai.push("STORYBOARD_REGENERATE"),"onAi-refine":ids=>calls.refine.push(ids),...extra});
  await click(button(host,"高级编辑"));
  return{host,calls,shots};
}

test("实际模式恢复本地编排与全部AI入口，所选/本镜优化传真实ID范围",async context=>{
  const {host,calls,shots}=await setup(context);assert.ok(button(host,"本地重新编排"));await click(button(host,"本地重新编排"));assert.equal(calls.build,1);
  for(const label of ["AI 编排分镜","AI 拆镜","AI 细化分镜","AI 重新编排"])assert.equal(await click(button(host,label)),true);
  assert.deepEqual(calls.ai,["STORYBOARD","STORYBOARD_SPLIT","STORYBOARD_DETAIL","STORYBOARD_REGENERATE"]);
  labelled(host,"批量选择分镜 2").props.onChange({});await settle();await click(button(host,"AI 优化所选"));assert.deepEqual(calls.refine[0],[shots[1].id]);
  await click(button(host,"AI 优化本镜"));assert.deepEqual(calls.refine[1],[shots[0].id]);assert.equal(calls.updates.length,0);
});

test("原生快照移动/新增/删除只调用Page回调，居中确认前不删除，不flat-only写坏指纹",async context=>{
  const native=[],{host,calls,shots}=await setup(context,{nativePatch(){throw Error("本测试不修改结构字段");},nativeMove:(...args)=>native.push(["move",...args]),nativeSplit:id=>{native.push(["split",id]);return id;},nativeDelete:id=>{native.push(["delete",id]);return id;}});
  const before=JSON.stringify(host.props.value.shots);await click(labelled(host,"下移分镜 1"));assert.deepEqual(native,[["move",shots[0].id,1]]);assert.equal(JSON.stringify(host.props.value.shots),before);
  await click(labelled(host,"删除分镜 1"));assert.equal(native.length,1);const dialog=host.nodes().find(node=>node.props.role==="dialog");assert.ok(dialog);await click(button(host,"删除分镜"));assert.deepEqual(native.at(-1),["delete",shots[0].id]);
  await click(button(host,"新增分镜"));assert.deepEqual(native.at(-1),["split",shots[0].id]);assert.equal(calls.updates.length,0);assert.equal(JSON.stringify(host.props.value.shots),before);
});

test("Page原生回调拒绝或缺失时保留快照，不以flat emit绕过错误",async context=>{
  const {host,calls}=await setup(context,{nativePatch(){},nativeMove(){throw Error("任务正在执行，请保留原镜头");}}),before=JSON.stringify(host.props.value.shots);
  await click(labelled(host,"下移分镜 1"));assert.match(textOf(host.host),/任务正在执行/);await click(button(host,"新增分镜"));assert.match(textOf(host.host),/快照尚未载入/);
  await click(labelled(host,"删除分镜 1"));await click(button(host,"删除分镜"));assert.match(textOf(host.host),/快照尚未载入/);assert.equal(calls.updates.length,0);assert.equal(JSON.stringify(host.props.value.shots),before);
});

test("兼容flat稿的移动/拆分/删除恢复可用，保持拆分总时长和原文且移动不清媒体",async context=>{
  const {host,shots}=await setup(context);await click(labelled(host,"下移分镜 1"));assert.equal(host.props.value.shots[1].id,shots[0].id);
  for(const shot of host.props.value.shots){const old=shots.find(item=>item.id===shot.id);assert.equal(shot.imageCandidateId,old.imageCandidateId);assert.equal(shot.videoCandidateId,old.videoCandidateId);}
  const duration=host.props.value.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),text=host.props.value.shots.flatMap(shot=>shot.timeline.map(beat=>beat.dialogue)).join("");
  await click(button(host,"新增分镜"));assert.equal(host.props.value.shots.length,shots.length+1);assert.equal(host.props.value.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),duration);assert.equal(host.props.value.shots.flatMap(shot=>shot.timeline.map(beat=>beat.dialogue)).join(""),text);
  await click(labelled(host,"删除分镜 1"));await click(button(host,"删除分镜"));assert.equal(host.props.value.shots.length,shots.length);assert.deepEqual(host.props.value.shots.map(shot=>shot.order),host.props.value.shots.map((_,index)=>index+1));
});

test("忙态不会触发本地或AI回调，手写完整提示词不能被拆分结构覆盖",async context=>{
  const {host,calls}=await setup(context),manual={...host.props.value.shots[0],promptOverride:true,prompt:"用户手写全文逐字保留"};host.props.value={...host.props.value,shots:[manual,...host.props.value.shots.slice(1)]};await settle();
  const before=JSON.stringify(host.props.value.shots);await click(button(host,"新增分镜"));assert.match(textOf(host.host),/手工修改|手写内容/);assert.equal(JSON.stringify(host.props.value.shots),before);assert.equal(calls.updates.length,0);
  host.props.value={...host.props.value,busy:true};await settle();assert.equal(await click(button(host,"本地重新编排")),false);assert.equal(await click(button(host,"新增分镜")),false);assert.equal(await click(labelled(host,"下移分镜 1")),false);assert.equal(await click(button(host,"AI 编排分镜")),false);assert.equal(calls.build,0);assert.deepEqual(calls.ai,[]);
});

test("兼容时长上限由父级能力传入，真原native默认仍可保留300秒作者时长",async context=>{
  const {host}=await setup(context,{nativePatch(){},nativeResize(){},nativeDurationLimit:6});assert.equal(Number(labelled(host,"当前镜头时长").props.max),6);
  host.props.value={...host.props.value,nativeDurationLimit:undefined};await settle();assert.equal(Number(labelled(host,"当前镜头时长").props.max),300);
});
