import assert from "node:assert/strict";
import { after, test } from "node:test";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {useStoryboardViewport,normalizeStoryboardPanels,storyboardPanelLayout,nextStoryboardZoom,STORYBOARD_PANEL_KEY}=await server.ssrLoadModule("/src/composables/use-storyboard-viewport.ts");
const golden=JSON.parse(await readFile(new URL("./fixtures/laoma-storyboard-viewport-golden.json",import.meta.url),"utf8"));
test("原Uy/_y 48组golden：窄宽画布、偏好截断、折叠边界与列宽逐值相同",()=>{
  assert.equal(golden.sourceSha256,"188a9d2d3ac0ee2367e20b63e51b84c6c6d4a07d0c558c315b41e29bd8a510a0");assert.equal(golden.cases.length,48);
  for(const item of golden.cases){assert.deepEqual(normalizeStoryboardPanels(item.settings),item.preferences);assert.deepEqual(storyboardPanelLayout(item.width,item.preferences,item.collapsed),item.layout);}
  assert.deepEqual(normalizeStoryboardPanels({left:NaN,right:Infinity}),{left:0.46,right:300});
});
test("缩放按原session默认和0.55..1.25边界，不创建本机zoom偏好",()=>{
  let zoom=1;for(let i=0;i<10;i++)zoom=nextStoryboardZoom(zoom,-1);assert.equal(zoom,0.55);for(let i=0;i<20;i++)zoom=nextStoryboardZoom(zoom,1);assert.equal(zoom,1.25);assert.equal(nextStoryboardZoom(0.72,-1),0.6);
});
function setup(context,{innerWidth=1280,saved=null,collapsed}={}){
  const prior=new Map(),listeners=new Map(),storage=new Map(saved?[[STORYBOARD_PANEL_KEY,JSON.stringify(saved)]]:[]),writes=[],body={style:{cursor:"auto",userSelect:"text"}};
  for(const[key,value]of Object.entries({window:{innerWidth,addEventListener:(event,callback)=>{if(!listeners.has(event))listeners.set(event,new Set());listeners.get(event).add(callback);},removeEventListener:(event,callback)=>listeners.get(event)?.delete(callback)},document:{body},localStorage:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>{writes.push([key,value]);storage.set(key,value);}}})){prior.set(key,Object.getOwnPropertyDescriptor(globalThis,key));Object.defineProperty(globalThis,key,{configurable:true,value});}
  const host=mountComposableHost(context,()=>useStoryboardViewport(collapsed));context.after(()=>{for(const[key,descriptor]of prior){if(descriptor)Object.defineProperty(globalThis,key,descriptor);else delete globalThis[key];}});
  host.state.panels.value={clientWidth:1200,getBoundingClientRect:()=>({width:600})};
  const dispatch=(event,value)=>{for(const callback of [...listeners.get(event)??[]])callback(value);};return{...host.state,host,listeners,writes,storage,body,dispatch};
}
test("缩放状态仅本次挂载，窄屏默认72%；宽度使用原本机偏好与16px键步",context=>{
  const s=setup(context,{innerWidth:700,saved:{left:0.4,right:400}});assert.equal(s.zoom.value,0.72);assert.equal(s.preferences.value.right,400);s.zoomOut();s.zoomIn();s.resetZoom();assert.equal(s.zoom.value,1);assert.equal(s.writes.length,0);
  const before=s.layout.value.left;s.key({key:"ArrowRight",preventDefault(){}},"left");assert.equal(s.layout.value.left,before+16);assert.equal(s.writes.at(-1)[0],STORYBOARD_PANEL_KEY);
  s.key({key:"ArrowRight",preventDefault(){}},"right");assert.equal(s.preferences.value.right,384);s.key({key:"Home",preventDefault(){}},"left");assert.deepEqual(s.preferences.value,{left:0.46,right:300});
});
test("拖宽按当前CSS缩放反算，释放/失焦后保存并移除监听、恢复body样式",context=>{
  const s=setup(context),before=s.layout.value.left;s.start({button:0,clientX:100,preventDefault(){}},"left");assert.equal(s.body.style.cursor,"col-resize");assert.equal(s.body.style.userSelect,"none");
  s.dispatch("pointermove",{clientX:125});assert.equal(s.layout.value.left,before+50);assert.equal(s.writes.length,0);
  s.dispatch("blur");assert.equal(s.writes.length,1);assert.equal(s.body.style.cursor,"auto");assert.equal(s.body.style.userSelect,"text");for(const event of ["pointermove","pointerup","pointercancel","blur"])assert.equal(s.listeners.get(event)?.size,0);
  s.start({button:0,clientX:100,preventDefault(){}},"right");s.dispatch("pointermove",{clientX:-10000});s.dispatch("pointercancel");assert.equal(s.preferences.value.right,480);
});
test("卸载途中结束拖宽并清理监听；右键不启动，越界请求被精确夹住",context=>{
  const s=setup(context);s.start({button:2,clientX:100,preventDefault(){throw Error("right button must not start");}},"left");assert.equal(s.listeners.get("pointermove"),undefined);
  s.start({button:0,clientX:100,preventDefault(){}},"left");s.dispatch("pointermove",{clientX:-100000});assert.equal(s.layout.value.left,s.layout.value.leftMin);s.host.unmount();assert.equal(s.listeners.get("pointermove").size,0);assert.equal(s.body.style.userSelect,"text");
});
