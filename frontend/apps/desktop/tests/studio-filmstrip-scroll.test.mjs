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
 return {...view,track,wheel};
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
