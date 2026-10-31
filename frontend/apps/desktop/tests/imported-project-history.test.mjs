import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf,settle} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));
after(()=>server.close());
const {default:History}=await server.ssrLoadModule('/src/components/workbench/ImportedProjectHistory.vue');
const {workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
const {ApiError,setToken}=await server.ssrLoadModule('/src/api/http.ts');
const example=(sourceProjectId=7)=>({sourceProjectId,sourceUserId:1,importedAt:'2026-10-29T12:00:00Z',tasks:[
  {id:80,taskType:'GENERATE',status:'PARTIAL',progressDone:5,progressTotal:5,errorMessage:'原片段内容验收未通过',createdAt:'2026-10-29T11:00:00Z',
    qualityReviews:[{stepId:81,state:'REWORK',summary:'动作不匹配',checks:[{name:'ACTION',result:'FAIL',detail:'物品未实际交接'}]}],
    candidates:[{sourceCandidateId:9,assetId:20,workId:null,kind:'VIDEO',title:'镜头视频',status:'AVAILABLE',url:'/signed/owned-video',unavailableReason:null},
      {sourceCandidateId:10,assetId:null,workId:null,kind:'IMAGE',title:'过期结果',status:'EXPIRED',url:null,unavailableReason:'原文件已过期'}]},
]});
const toggle=view=>view.nodes().find(n=>n.tag==='button'&&n.props.class==='history-toggle');

test('普通与新草稿项目不出现迁移历史区域，也不启动任何业务操作',async context=>{
  const ids=[];context.mock.method(workbenchApi,'importHistory',async id=>{ids.push(id);return null;});
  const view=await mountComponent(context,History,{projectId:null,ownerId:2});
  assert.deepEqual(ids,[]);assert.equal(toggle(view),undefined);
  view.props.value={projectId:12,ownerId:2};await settle();
  assert.deepEqual(ids,[12]);assert.equal(toggle(view),undefined);assert.equal(textOf(view.host),'');
});

test('只读展示原任务的失败与真实视频，展开收起不提交、接受验收或复制可执行任务',async context=>{
  const ids=[];context.mock.method(workbenchApi,'importHistory',async id=>{ids.push(id);return example();});
  const view=await mountComponent(context,History,{projectId:20,ownerId:2});
  assert.equal(toggle(view).props['aria-expanded'],false);assert.equal(view.nodes().some(n=>n.tag==='video'),false);
  await click(toggle(view));const text=textOf(view.host);
  for(const value of ['来源任务 #80','部分完成','原片段内容验收未通过','需返工','物品未实际交接','原文件已过期'])assert.ok(text.includes(value),value);
  const video=view.nodes().find(n=>n.tag==='video');assert.equal(video.props.src,'/signed/owned-video');assert.equal(video.props.preload,'none');
  assert.equal(view.nodes().some(n=>n.props.role==='dialog'),false);
  assert.deepEqual(view.nodes().filter(n=>n.tag==='button').map(textOf),['▾导入前的生成记录1 项']);
  await click(toggle(view));await click(toggle(view));assert.deepEqual(ids,[20]);
});

test('项目切换及账号退出立即清空历史并忽略旧响应',async context=>{
  let finish;context.mock.method(workbenchApi,'importHistory',async id=>id===20?new Promise(yes=>{finish=yes;}):example(8));
  const view=await mountComponent(context,History,{projectId:20,ownerId:2});
  view.props.value={projectId:21,ownerId:2};await settle();await click(toggle(view));assert.match(textOf(view.host),/原项目 #8/);
  finish(example(7));await settle();assert.doesNotMatch(textOf(view.host),/原项目 #7/);
  view.props.value={projectId:21,ownerId:null};await settle();assert.equal(textOf(view.host),'');
});

test('同一账号换登录令牌后丢弃旧请求，避免显示上一会话结果',async context=>{
  let finish;setToken('history-old-session');context.after(()=>setToken(null));
  context.mock.method(workbenchApi,'importHistory',()=>new Promise(yes=>{finish=yes;}));
  const view=await mountComponent(context,History,{projectId:20,ownerId:2});setToken('history-new-session');
  finish(example());await settle();assert.equal(textOf(view.host),'');
});

test('读取失败可原地重试，404不假造历史或暴露源账号内容',async context=>{
  let attempts=0;context.mock.method(workbenchApi,'importHistory',async()=>{if(++attempts===1)throw Error('读取失败');return example();});
  const view=await mountComponent(context,History,{projectId:20,ownerId:2});assert.match(textOf(view.host),/读取失败/);
  await click(view.nodes().find(n=>n.tag==='button'));assert.equal(attempts,2);assert.ok(toggle(view));
  context.mock.method(workbenchApi,'importHistory',async()=>{throw new ApiError('NOT_FOUND','不可访问',404,null,'');});
  view.props.value={projectId:21,ownerId:2};await settle();assert.equal(textOf(view.host),'');
});

test('媒体地址拒绝脚本协议和跨协议相对地址，文字保持文本渲染',async context=>{
  const data=example();data.tasks[0].errorMessage='<img src=x onerror=alert(1)>';
  data.tasks[0].candidates[0].url='javascript:alert(1)';data.tasks[0].candidates[1].url='//untrusted.test/image';
  context.mock.method(workbenchApi,'importHistory',async()=>data);
  const view=await mountComponent(context,History,{projectId:20,ownerId:2});await click(toggle(view));
  assert.match(textOf(view.host),/<img src=x onerror=alert\(1\)>/);
  assert.equal(view.nodes().some(n=>['video','audio','img'].includes(n.tag)),false);
});
