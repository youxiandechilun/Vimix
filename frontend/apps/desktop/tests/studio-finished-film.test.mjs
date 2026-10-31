import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {effectScope,ref} from 'vue';
import {componentServer,settle} from './helpers/component-host.mjs';
const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
const {useStudioFinishedFilm}=await server.ssrLoadModule('/src/composables/use-studio-finished-film.ts');
const imported={tasks:[{taskType:'COMPOSE',status:'SUCCEEDED',candidates:[{sourceCandidateId:9,kind:'VIDEO',url:'/owned-film.mp4',title:'完整视频',workId:60}]}]};
function setup(context){const id=ref(43),owner=ref(2),scope=effectScope();let film;scope.run(()=>film=useStudioFinishedFilm(id,owner));context.after(()=>scope.stop());return {id,owner,film,scope};}
test('迁移项目只取真实成功成片，不需展示来源任务记录',async context=>{
 context.mock.method(workbenchApi,'studioMessages',async()=>[]);context.mock.method(workbenchApi,'importHistory',async()=>imported);
 const {film}=setup(context);await settle();assert.deepEqual({...film.result.value},{url:'/owned-film.mp4',title:'完整视频',workId:60});
});
test('优先本项目新成片，排除失败、开发模拟和未合成镜头',async context=>{
 context.mock.method(workbenchApi,'studioMessages',async()=>[{task:{taskType:'COMPOSE',status:'SUCCEEDED',candidates:[
  {id:20,kind:'VIDEO',status:'AVAILABLE',isDev:false,url:'/new.mp4',title:'新成片'},
  {id:21,kind:'VIDEO',status:'AVAILABLE',isDev:true,url:'/fake.mp4'},
  {id:22,kind:'VIDEO',status:'AVAILABLE',isDev:false,shotNo:1,url:'/shot.mp4'}]}}]);
 context.mock.method(workbenchApi,'importHistory',async()=>imported);const {film}=setup(context);await settle();assert.equal(film.result.value.url,'/new.mp4');
});
test('账号切换清除成片，迟到读取不能显示旧账号视频',async context=>{
 let finish;context.mock.method(workbenchApi,'studioMessages',()=>new Promise(resolve=>finish=resolve));context.mock.method(workbenchApi,'importHistory',async()=>imported);
 const {film,owner}=setup(context);owner.value=null;finish([]);await settle();assert.equal(film.result.value,null);
});

test('返回客户端后读取后台新合成的正片，并移除焦点监听',async context=>{
 const oldWindow=Object.getOwnPropertyDescriptor(globalThis,'window'),events=new EventTarget();
 Object.defineProperty(globalThis,'window',{configurable:true,value:events});
 context.after(()=>{if(oldWindow)Object.defineProperty(globalThis,'window',oldWindow);else delete globalThis.window;});
 let completed=false,reads=0;
 context.mock.method(workbenchApi,'studioMessages',async()=>{reads++;return completed?[{task:{taskType:'COMPOSE',status:'SUCCEEDED',candidates:[{id:152,kind:'VIDEO',status:'AVAILABLE',isDev:false,url:'/whole-28.mp4',title:'完整正片'}]}}]:[];});
 context.mock.method(workbenchApi,'importHistory',async()=>({tasks:[]}));
 const {film,scope}=setup(context);await settle();assert.equal(film.result.value,null);
 completed=true;events.dispatchEvent(new Event('focus'));await settle();assert.equal(film.result.value.url,'/whole-28.mp4');
 scope.stop();const before=reads;events.dispatchEvent(new Event('focus'));await settle();assert.equal(reads,before);
});

test('同项目刷新时保留播放器，确认成片已不存在后清除',async context=>{
 let finish;context.mock.method(workbenchApi,'studioMessages',async()=>[]);context.mock.method(workbenchApi,'importHistory',async()=>imported);
 const {film}=setup(context);await settle();assert.equal(film.result.value.url,'/owned-film.mp4');
 context.mock.method(workbenchApi,'studioMessages',()=>new Promise(resolve=>finish=resolve));
 context.mock.method(workbenchApi,'importHistory',async()=>({tasks:[]}));
 const operation=film.refresh();assert.equal(film.result.value.url,'/owned-film.mp4');finish([]);await operation;assert.equal(film.result.value,null);
});
