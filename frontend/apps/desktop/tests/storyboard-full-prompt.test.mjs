import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const Studio=(await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const {compileShotPrompt,parseScreenplay,buildStoryboards}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const source="场景：书房\n林夏：我们出发。\n场景：街道\n林夏走向路灯。",parsed=parseScreenplay(source),shots=()=>buildStoryboards(parsed.beats,{targetDurationSeconds:6});
const labelled=(view,label)=>view.nodes().find(node=>node.props["aria-label"]===label),button=(view,label)=>view.nodes().find(node=>node.tag==="button"&&textOf(node).trim()===label);
async function setup(context,extra={}){const updates=[];let view;view=await mountComponent(context,Studio,{shots:shots(),assets:parsed.assets,script:source,visualStyle:"电影写实",durationSeconds:6,aspectRatio:"16:9",valid:true,validationErrors:[],busy:false,stale:false,...extra,
  "onUpdate:shots":value=>{updates.push(value);view.props.value={...view.props.value,shots:value};}});await click(button(view,"高级编辑"));return{view,updates};}
test("静态首帧编辑区显示完整长文并保存原字节，超过2000字拒绝而不截断",async context=>{
 const exact=" 静态构图：左侧人物，右侧窗户，侧逆光。\n"+"背景细节".repeat(200),initial=shots();initial[0].firstFramePrompt=exact;
 const {view,updates}=await setup(context,{shots:initial}),input=labelled(view,"静态首帧提示词");
 assert.equal(input.props.value,exact);assert.equal(input.props.maxlength,"2000");
 const changed=exact+" 保留尾部 ";input.props.onInput({target:{value:changed}});await settle();assert.equal(updates.at(-1)[0].firstFramePrompt,changed);
 labelled(view,"静态首帧提示词").props.onInput({target:{value:"字".repeat(2001)}});await settle();assert.equal(updates.at(-1)[0].firstFramePrompt,changed);assert.match(textOf(view.host),/静态首帧提示词不能超过2000/);
});
test("完整prompt覆盖精确保留空白/标点，不追加风格、图片编号、素材、对白或后缀",()=>{
  const value="  用户的完整指令\n不要改写任何字。 \n";assert.equal(compileShotPrompt({...shots()[0],prompt:value,promptOverride:true},[],"另一种风格",{numberedReferences:true}),value);
  assert.equal(compileShotPrompt({...shots()[0],prompt:"",promptOverride:true},[],"风格"),"");assert.throws(()=>compileShotPrompt({...shots()[0],prompt:"长".repeat(20001),promptOverride:true},[]),/20000/);
  assert.match(compileShotPrompt({...shots()[0],prompt:"缓慢推近"},parsed.assets,"电影写实"),/镜头补充要求\n缓慢推近/);
});
test("草稿校验manual标记类型、完整文本及20k边界，历史补充草稿保持原语义",()=>{
  const base={...emptyStudio(),script:source,analysedScript:source,storyboardSourceScript:source,beats:parsed.beats,assets:parsed.assets,shots:shots()};
  const value={...base,shots:[{...base.shots[0],promptOverride:true,prompt:"字".repeat(20000)},...base.shots.slice(1)]};assert.equal(readStudio(value).shots[0].prompt.length,20000);
  for(const update of [{promptOverride:"true"},{promptOverride:1},{promptOverride:true,prompt:undefined},{promptOverride:true,prompt:"字".repeat(20001)}])assert.throws(()=>readStudio({...base,shots:[{...base.shots[0],...update},...base.shots.slice(1)]}),/无效/);
  assert.equal(readStudio({...base,shots:[{...base.shots[0],prompt:"旧补充"},...base.shots.slice(1)]}).shots[0].promptOverride,undefined);
});
test("提示词页首次展示编译后的全文，编辑整体保存，不再显示2000字补充输入",async context=>{
  const {view,updates}=await setup(context);await click(button(view,"提示词"));const input=labelled(view,"分镜完整提示词");assert.equal(input.props.readonly,undefined);assert.equal(input.props.maxlength,"20000");assert.equal(input.props.value,compileShotPrompt(view.props.value.shots[0],parsed.assets,"电影写实"));assert.equal(labelled(view,"镜头补充要求"),undefined);
  const exact="  手工完整提示词\n原样提交！ ";input.props.onInput({target:{value:exact}});await settle();assert.equal(updates.at(-1)[0].promptOverride,true);assert.equal(updates.at(-1)[0].prompt,exact);assert.equal(labelled(view,"分镜完整提示词").props.value,exact);
  input.props.onInput({target:{value:"字".repeat(20001)}});await settle();assert.equal(updates.at(-1)[0].prompt,exact);assert.match(textOf(view.host),/不能超过20000/);
});
test("复制使用编辑后的精确全文，页面缩放和拖宽不发文档写入事件",async context=>{
  const prior=Object.getOwnPropertyDescriptor(globalThis,"navigator"),copied=[];Object.defineProperty(globalThis,"navigator",{configurable:true,value:{clipboard:{writeText:async value=>copied.push(value)}}});context.after(()=>{if(prior)Object.defineProperty(globalThis,"navigator",prior);else delete globalThis.navigator;});
  const first=shots()[0],exact=" 完整prompt\n ";const {view,updates}=await setup(context,{shots:[{...first,prompt:exact,promptOverride:true}]});await click(button(view,"提示词"));await click(button(view,"复制提示词"));assert.deepEqual(copied,[exact]);
  await click(labelled(view,"缩小画布"));await click(labelled(view,"放大画布"));await click(labelled(view,"复位画布"));const divider=labelled(view,"调整分镜编辑区宽度");divider.props.onKeydown({key:"ArrowRight",preventDefault(){}});await settle();assert.equal(updates.length,0);assert.equal(view.nodes().filter(node=>node.props.role==="separator").length,2);
});
test("上下移按原交换记录并保留已有媒体，复制死分支不新造可见按钮",async context=>{
  const initial=shots().map((shot,index)=>({...shot,imageUrl:`/image-${index}.png`,videoUrl:`/video-${index}.mp4`,imageCandidateId:index+10,videoCandidateId:index+20,transition:"continue"}));const {view}=await setup(context,{shots:initial});await click(labelled(view,"下移分镜 1"));
  assert.equal(view.props.value.shots[1].id,initial[0].id);for(const shot of view.props.value.shots){const before=initial.find(item=>item.id===shot.id);for(const field of ["imageUrl","videoUrl","imageCandidateId","videoCandidateId","transition"])assert.equal(shot[field],before[field]);}assert.equal(button(view,"复制分镜"),undefined);
});
