import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, h, ref } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const previousObserver=Object.getOwnPropertyDescriptor(globalThis,'ResizeObserver');
Object.defineProperty(globalThis,'ResizeObserver',{configurable:true,value:class{observe(){}disconnect(){}}});
after(()=>previousObserver?Object.defineProperty(globalThis,'ResizeObserver',previousObserver):delete globalThis.ResizeObserver);
const Studio=(await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const {flatShotEditConflict}=await server.ssrLoadModule("/src/creation/shot-edit-conflict.ts");
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const source="场景：书房\n林夏：我们出发。\n场景：街道\n林夏走向路灯。",parsed=parseScreenplay(source);
const shots=()=>buildStoryboards(parsed.beats,{targetDurationSeconds:6}).map((shot,index)=>({...shot,promptOverride:true,prompt:`用户完整稿 ${index}`,imageUrl:`/image-${index}.png`,videoUrl:`/video-${index}.mp4`,imageCandidateId:10+index,videoCandidateId:20+index}));
const base=()=>({shots:shots(),assets:parsed.assets,script:source,visualStyle:"电影写实",durationSeconds:6,aspectRatio:"16:9",valid:true,validationErrors:[],busy:false,stale:false});
const labelled=(view,label)=>view.nodes().find(node=>node.props["aria-label"]===label),button=(view,label)=>view.nodes().find(node=>node.tag==="button"&&textOf(node).trim()===label);
async function setup(context){const updates=[];let view;view=await mountComponent(context,Studio,{...base(),"onUpdate:shots":value=>{updates.push(value);view.props.value={...view.props.value,shots:value};}});Object.assign(Object.getPrototypeOf(view.host),{pause(){},load(){},removeAttribute(name){delete this.props[name];}});await click(button(view,"高级编辑"));return{view,updates};}
test("原Xu五类结构字段冲突与title例外；prompt和结构混改按INVALID_EDIT拒绝",()=>{
  const shot=shots()[0];for(const update of [{timeline:[{...shot.timeline[0],action:"改动作"}]},{sceneName:"新场景"},{visual:"新画面"},{dialogue:"新对白"},{durationSeconds:5}])assert.equal(flatShotEditConflict(shot,update).code,"MANUAL_PROMPT_CONFLICT");
  assert.equal(flatShotEditConflict(shot,{title:"新标题"}),null);assert.equal(flatShotEditConflict(shot,{prompt:"新完整稿"}),null);assert.equal(flatShotEditConflict(shot,{sceneName:shot.sceneName}),null);assert.equal(flatShotEditConflict(shot,{linkedAssetIds:["素材"]}),null);
  assert.equal(flatShotEditConflict(shot,{sceneName:"新场景",prompt:shot.prompt}).code,"INVALID_EDIT");assert.match(flatShotEditConflict(shot,{sceneName:"新场景",prompt:"另稿"}).message,/请分别编辑完整提示词或结构字段/);
  assert.equal(flatShotEditConflict({...shot,promptOverride:undefined},{sceneName:"新场景"}),null);
});
test("当前LC可达路径只拒绝结构覆盖，保留手写全文、结构与媒体，不虚构确认按钮",async context=>{
  const {view,updates}=await setup(context),before=JSON.stringify(view.props.value.shots);
  for(const[label,value,field]of [["分镜场景","新地点","sceneName"],["分镜画面描述","新动作","visual"],["当前镜头运镜","环绕","camera"],["当前镜头机位","仰拍","cameraPosition"],["当前镜头景别","特写","shotSize"]]){const target={value};labelled(view,label).props.onInput({target});await settle();assert.equal(JSON.stringify(view.props.value.shots),before);assert.equal(target.value,String(view.props.value.shots[0][field]??""));assert.match(textOf(view.host),/完整提示词已有手工修改/);}
  const durationTarget={value:"5"};labelled(view,"当前镜头时长").props.onChange({target:durationTarget});await settle();assert.equal(JSON.stringify(view.props.value.shots),before);assert.equal(durationTarget.value,String(view.props.value.shots[0].durationSeconds));assert.equal(updates.length,0);
  assert.equal(view.nodes().some(node=>node.props.role==="dialog"),false);assert.equal(button(view,"按结构继续编辑"),undefined);
});
test("title可以独立修改，不抹手写全文与媒体；全文仍可以直接修改",async context=>{
  const {view,updates}=await setup(context),original=view.props.value.shots[0];labelled(view,"镜头标题").props.onInput({target:{value:"用户新标题"}});await settle();
  const changed=view.props.value.shots[0];assert.equal(changed.title,"用户新标题");for(const field of ["prompt","promptOverride","imageUrl","videoUrl","imageCandidateId","videoCandidateId"])assert.equal(changed[field],original[field]);
  await click(button(view,"提示词"));labelled(view,"分镜完整提示词").props.onInput({target:{value:"新的手写完整提示词"}});await settle();assert.equal(updates.at(-1)[0].prompt,"新的手写完整提示词");assert.equal(updates.at(-1)[0].promptOverride,true);
});
test("换镜头后的旧结构事件和原prompt变化后的迟到事件均不覆盖后稿",async context=>{
  const {view,updates}=await setup(context),oldInput=labelled(view,"分镜场景").props.onInput;await click(labelled(view,"选择分镜 2"));const afterSwitch=JSON.stringify(view.props.value.shots);oldInput({target:{value:"迟到地点"}});await settle();assert.equal(JSON.stringify(view.props.value.shots),afterSwitch);assert.equal(updates.length,0);
  const stale=labelled(view,"当前镜头运镜").props.onInput;view.props.value={...view.props.value,shots:view.props.value.shots.map((shot,index)=>index===1?{...shot,prompt:"后来的完整手写稿"}:shot)};await settle();const afterPrompt=JSON.stringify(view.props.value.shots);stale({target:{value:"迟到运镜"}});await settle();assert.equal(JSON.stringify(view.props.value.shots),afterPrompt);assert.equal(updates.length,0);assert.match(textOf(view.host),/分镜已变化，请重试编辑/);
});
test("换项目重建组件后旧输入回调失效，即使新项目镜头ID和内容相同",async context=>{
  const scope=ref("7:4"),updates=[],data=ref(base());const Harness=defineComponent({setup(){return()=>h(Studio,{...data.value,key:scope.value,"onUpdate:shots":value=>{updates.push(value);data.value={...data.value,shots:value};}});}});
  const view=await mountComponent(context,Harness,{}),oldInput=labelled(view,"分镜场景").props.onInput;scope.value="7:5";await settle();const before=JSON.stringify(data.value.shots);oldInput({target:{value:"旧项目输入"}});await settle();assert.equal(JSON.stringify(data.value.shots),before);assert.equal(updates.length,0);
});
