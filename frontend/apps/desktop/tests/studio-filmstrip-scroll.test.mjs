import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,settle} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});
after(()=>server.close());
const Studio=(await server.ssrLoadModule('/src/components/studio/StoryboardStudio.vue')).default;
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const script='【场景：书店】\n林夏：这本书还在。';
const parsed=parseScreenplay(script),template=buildStoryboards(parsed.beats,{targetDurationSeconds:6})[0];
const shots=Array.from({length:28},(_,index)=>({...template,id:`strip-${index+1}`,order:index+1,title:`镜头 ${index+1}`}));
const props={shots,assets:parsed.assets,script,visualStyle:'电影写实',durationSeconds:6,aspectRatio:'9:16',valid:true,validationErrors:[],busy:false,stale:false};

async function setup(context){
 const observer=Object.getOwnPropertyDescriptor(globalThis,'ResizeObserver');
 Object.defineProperty(globalThis,'ResizeObserver',{configurable:true,value:class{observe(){}disconnect(){}}});
 context.after(()=>observer?Object.defineProperty(globalThis,'ResizeObserver',observer):delete globalThis.ResizeObserver);
 const view=await mountComponent(context,Studio,props);
 const track=view.nodes().find(node=>node.props['aria-label']==='分镜缩略列表');
 assert.ok(track,'底部分镜需要独立的横向滚动区域');
 Object.assign(track,{scrollWidth:28*120,clientWidth:600,scrollLeft:0,scrollTop:31});
 track.bounds={left:100,right:700,top:620,bottom:700,width:600,height:80};
 track.scrollTo=({left})=>{track.scrollLeft=left;};
 const captured=new Set(),captureCalls={set:[],release:[]};
 track.setPointerCapture=id=>{captured.add(id);captureCalls.set.push(id);};
 track.hasPointerCapture=id=>captured.has(id);
 track.releasePointerCapture=id=>{captured.delete(id);captureCalls.release.push(id);};
 for(let index=0;index<28;index++){
  const item=view.nodes().find(node=>node.props['aria-label']===`缩略分镜 ${index+1}`);
  item.getBoundingClientRect=()=>({left:100+index*120-track.scrollLeft,right:220+index*120-track.scrollLeft,top:625,bottom:695,width:120,height:70});
 }
 function wheel(values={}){
  let prevented=0;
  const event={currentTarget:track,target:track,deltaX:0,deltaY:0,deltaMode:0,ctrlKey:false,shiftKey:false,preventDefault(){prevented++;},...values};
  const handler=track.props.onWheel;
  assert.equal(typeof handler,'function','普通鼠标滚轮需要转换为该缩略区域的横向滚动');
  handler(event);return prevented;
 }
 function pointer(type,values={}){
  let prevented=0;
  const event={currentTarget:track,target:track,pointerType:'mouse',pointerId:7,button:0,buttons:1,clientX:300,
   preventDefault(){prevented++;},...values};
  if(type==='lostpointercapture')captured.delete(event.pointerId);
  const handler=track.props[`on${type[0].toUpperCase()}${type.slice(1)}`];
  assert.equal(typeof handler,'function',`缩略条需要处理 ${type}`);
  handler(event);return prevented;
 }
 async function thumbnailClick(no,detail=1){
  const item=view.nodes().find(node=>node.props['aria-label']===`缩略分镜 ${no}`);
  let prevented=0,stopped=0;
  const event={target:item,currentTarget:track,detail,preventDefault(){prevented++;},stopPropagation(){stopped++;}};
  assert.equal(typeof track.props.onClickCapture,'function','拖动后的点击需要在捕获阶段拦截');
  track.props.onClickCapture(event);
  if(!stopped){event.currentTarget=item;const handlers=Array.isArray(item.props.onClick)?item.props.onClick:[item.props.onClick];for(const handler of handlers)handler?.(event);}
  await settle();return{prevented,stopped};
 }
 const selected=()=>view.nodes().find(node=>node.props['aria-current']==='true')?.props['data-shot-id'];
 return {...view,track,wheel,pointer,thumbnailClick,selected,captureCalls,captured};
}

test('28镜缩略条支持普通滚轮双向横移，滚动只作用于该区域',async context=>{
 const view=await setup(context),other=view.nodes().find(node=>String(node.props.class??'').includes('shot-list'));
 other.scrollTop=173;
 assert.equal(view.wheel({deltaY:96}),1);assert.equal(view.track.scrollLeft,96);
 assert.equal(view.wheel({deltaY:-32}),1);assert.equal(view.track.scrollLeft,64);
 assert.equal(view.track.scrollTop,31);assert.equal(other.scrollTop,173);
});

test('滚轮按行和按页模式使用实际横向距离，不只支持像素设备',async context=>{
 const view=await setup(context);
 assert.equal(view.wheel({deltaY:3,deltaMode:1}),1);assert.equal(view.track.scrollLeft,48);
 assert.equal(view.wheel({deltaY:1,deltaMode:2}),1);assert.equal(view.track.scrollLeft,648);
});

test('保留触控板原生横向手势和Ctrl缩放，不重复移动或拦截',async context=>{
 const view=await setup(context);view.track.scrollLeft=100;
 assert.equal(view.wheel({deltaX:80,deltaY:20}),0);assert.equal(view.track.scrollLeft,100);
 assert.equal(view.wheel({deltaY:80,ctrlKey:true}),0);assert.equal(view.track.scrollLeft,100);
 assert.equal(view.wheel({deltaX:100,deltaY:0}),0);assert.equal(view.track.scrollLeft,100);
});

test('缩略条到边界或没有溢出时不吞掉滚轮，位移始终限制在有效范围',async context=>{
 const view=await setup(context),max=view.track.scrollWidth-view.track.clientWidth;
 assert.equal(view.wheel({deltaY:-96}),0);assert.equal(view.track.scrollLeft,0);
 view.track.scrollLeft=max-10;assert.equal(view.wheel({deltaY:96}),1);assert.equal(view.track.scrollLeft,max);
 assert.equal(view.wheel({deltaY:96}),0);assert.equal(view.track.scrollLeft,max);
 view.track.scrollWidth=400;view.track.scrollLeft=0;
 assert.equal(view.wheel({deltaY:96}),0);assert.equal(view.track.scrollLeft,0);
});

test('从镜头列表选第28镜时只横移到可见范围，返回首镜也不带动页面纵向滚动',async context=>{
 const view=await setup(context);
 const choose=no=>view.nodes().find(node=>node.props['aria-label']===`选择分镜 ${no}`);
 await click(choose(28));await settle();
 const last=view.nodes().find(node=>node.props['aria-label']==='缩略分镜 28').getBoundingClientRect();
 assert.ok(view.track.scrollLeft>0);assert.ok(last.left>=view.track.bounds.left&&last.right<=view.track.bounds.right);
 assert.equal(view.track.scrollTop,31);
 await click(choose(1));await settle();assert.equal(view.track.scrollLeft,0);assert.equal(view.track.scrollTop,31);
});

test('鼠标轻按未超过拖动阈值不滚动或捕获，普通缩略图点击仍能选择镜头',async context=>{
 const view=await setup(context);view.track.scrollLeft=120;
 assert.equal(view.pointer('pointerdown'),0);
 assert.equal(view.pointer('pointermove',{clientX:296}),0);
 assert.equal(view.track.scrollLeft,120);assert.deepEqual(view.captureCalls.set,[]);
 await settle();assert.doesNotMatch(String(view.track.props.class),/\bdragging\b/);
 view.pointer('pointerup',{buttons:0,clientX:296});
 assert.deepEqual(await view.thumbnailClick(2),{prevented:0,stopped:0});
 assert.equal(view.selected(),'strip-2');
});

test('鼠标按住缩略条可按画布缩放双向拖动，越界夹紧且不带动其他区域',async context=>{
 const view=await setup(context),other=view.nodes().find(node=>String(node.props.class??'').includes('shot-list'));
 other.scrollTop=173;view.track.scrollLeft=400;view.track.bounds.width=1200;
 assert.equal(view.pointer('pointerdown',{clientX:500}),0);
 assert.deepEqual(view.captureCalls.set,[]);
 assert.equal(view.pointer('pointermove',{clientX:300}),1);assert.equal(view.track.scrollLeft,500);
 assert.deepEqual(view.captureCalls.set,[7]);assert.equal(view.captured.has(7),true);
 await settle();assert.match(String(view.track.props.class),/\bdragging\b/);
 assert.equal(view.pointer('pointermove',{clientX:700}),1);assert.equal(view.track.scrollLeft,300);
 assert.equal(view.pointer('pointermove',{pointerId:99,clientX:900}),0);assert.equal(view.track.scrollLeft,300);
 view.pointer('pointermove',{clientX:3000});assert.equal(view.track.scrollLeft,0);
 view.pointer('pointermove',{clientX:-10000});assert.equal(view.track.scrollLeft,view.track.scrollWidth-view.track.clientWidth);
 assert.equal(view.track.scrollTop,31);assert.equal(other.scrollTop,173);
 view.pointer('pointerup',{buttons:0,clientX:-10000});await settle();
 assert.deepEqual(view.captureCalls.release,[7]);assert.equal(view.captured.size,0);
 assert.doesNotMatch(String(view.track.props.class),/\bdragging\b/);
 const before=view.track.scrollLeft;assert.equal(view.pointer('pointermove',{clientX:500}),0);assert.equal(view.track.scrollLeft,before);
});

test('拖动结束后的指针点击不误选镜头，下一次正常点击和键盘点击仍可操作',async context=>{
 const view=await setup(context);
 view.pointer('pointerdown');view.pointer('pointermove',{clientX:200});view.pointer('pointerup',{buttons:0,clientX:200});
 assert.deepEqual(await view.thumbnailClick(3),{prevented:1,stopped:1});assert.equal(view.selected(),'strip-1');
 assert.deepEqual(await view.thumbnailClick(2),{prevented:0,stopped:0});assert.equal(view.selected(),'strip-2');
 view.pointer('pointerdown');view.pointer('pointermove',{clientX:200});view.pointer('pointerup',{buttons:0,clientX:200});
 assert.deepEqual(await view.thumbnailClick(3,0),{prevented:0,stopped:0});assert.equal(view.selected(),'strip-3');
 view.pointer('pointerdown');view.pointer('pointerup',{buttons:0});
 assert.deepEqual(await view.thumbnailClick(4),{prevented:0,stopped:0});assert.equal(view.selected(),'strip-4');
});

test('取消拖动或失去指针捕获后释放状态，迟到移动不再滚动',async context=>{
 const view=await setup(context);
 for(const type of ['pointercancel','lostpointercapture']){
  view.track.scrollLeft=200;
  view.pointer('pointerdown');view.pointer('pointermove',{clientX:240});await settle();
  assert.match(String(view.track.props.class),/\bdragging\b/);
  view.pointer(type,{pointerId:99});assert.equal(view.captured.has(7),true);
  view.pointer(type);await settle();assert.equal(view.captured.size,0);
  assert.doesNotMatch(String(view.track.props.class),/\bdragging\b/);
  const before=view.track.scrollLeft;assert.equal(view.pointer('pointermove',{clientX:100}),0);assert.equal(view.track.scrollLeft,before);
  view.pointer('pointerdown');view.pointer('pointerup',{buttons:0});
  assert.deepEqual(await view.thumbnailClick(2),{prevented:0,stopped:0});
 }
 assert.deepEqual(view.captureCalls.set,[7,7]);assert.deepEqual(view.captureCalls.release,[7]);
});

test('轻按后离开缩略条会结束待定拖动，重新按下可开始且捕获中的拖动不被离开打断',async context=>{
 const view=await setup(context);view.track.scrollLeft=100;
 view.pointer('pointerdown');view.pointer('pointermove',{clientX:298});view.pointer('pointerleave');
 assert.equal(view.pointer('pointermove',{clientX:200}),0);assert.equal(view.track.scrollLeft,100);
 view.pointer('pointerdown',{pointerId:8});assert.equal(view.pointer('pointermove',{pointerId:8,clientX:240}),1);
 assert.equal(view.track.scrollLeft,160);assert.deepEqual(view.captureCalls.set,[8]);
 view.pointer('pointerleave',{pointerId:8});assert.equal(view.captured.has(8),true);
 assert.equal(view.pointer('pointermove',{pointerId:8,clientX:200}),1);assert.equal(view.track.scrollLeft,200);
 view.pointer('pointerup',{pointerId:8,buttons:0,clientX:200});assert.equal(view.captured.size,0);
});

test('触屏原生横滑、鼠标右键和无溢出列表不进入鼠标拖动状态',async context=>{
 const view=await setup(context);view.track.scrollLeft=100;
 for(const values of [{pointerType:'touch'},{pointerType:'pen'},{button:2,buttons:2}]){
  assert.equal(view.pointer('pointerdown',values),0);
  assert.equal(view.pointer('pointermove',{...values,clientX:100}),0);
  view.pointer('pointerup',{...values,buttons:0});assert.equal(view.track.scrollLeft,100);
 }
 view.track.scrollWidth=400;view.track.scrollLeft=0;
 assert.equal(view.pointer('pointerdown'),0);assert.equal(view.pointer('pointermove',{clientX:100}),0);
 assert.deepEqual(view.captureCalls.set,[]);assert.equal(view.track.scrollLeft,0);
 await settle();assert.doesNotMatch(String(view.track.props.class),/\bdragging\b/);
});
