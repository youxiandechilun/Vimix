import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf,settle} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});after(()=>server.close());
const Creator=(await server.ssrLoadModule('/src/components/studio/ScriptCreatorStudio.vue')).default;
const {defaultScriptCreationBrief,readScriptCreationBrief,validatedScriptCreationBrief}=await server.ssrLoadModule('/src/creation/script-creation.ts');
const button=(view,label)=>view.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
const field=(view,label)=>view.nodes().find(node=>node.props['aria-label']===label);
async function input(view,label,value){field(view,label).props.onInput({target:{value}});await settle();}

test('故事、人数、场景、物品及对白作为明确要求提交，不自动跳下一步或创建媒体',async context=>{
 const events=[];let view;
 view=await mountComponent(context,Creator,{modelValue:'',brief:defaultScriptCreationBrief(),
  'onUpdate:brief':brief=>{view.props.value={...view.props.value,brief};},
  onCreate:brief=>events.push(['create',brief]),onNext:()=>events.push(['next']),onUseExisting:()=>events.push(['existing'])});
 assert.equal(field(view,'角色数量').props.value,2);assert.equal(field(view,'场景数量').props.value,2);
 await input(view,'故事想法',' 一位维修师收到无法打开的盒子 ');
 await input(view,'角色数量','3');await input(view,'场景数量','2');await input(view,'剧本目标时长','90');
 await input(view,'人物与关系要求','维修师、送货员与盒子的主人');await input(view,'场景与切换要求','先在修理铺，再切到车站');
 await input(view,'剧本重要物品','一个锁住的木盒');await input(view,'剧本对白要求','对白简洁，保留“别在这里打开”。');
 await click(button(view,'AI 一键创作剧本'));
 assert.equal(events.length,1);assert.equal(events[0][0],'create');
 assert.deepEqual(events[0][1],{...defaultScriptCreationBrief(),idea:'一位维修师收到无法打开的盒子',characterCount:3,sceneCount:2,durationSeconds:90,
  characters:'维修师、送货员与盒子的主人',scenes:'先在修理铺，再切到车站',props:'一个锁住的木盒',dialogueStyle:'对白简洁，保留“别在这里打开”。'});
 assert.equal(button(view,'使用剧本并继续').props.disabled,true);
 assert.equal(view.nodes().some(node=>node.props.role==='dialog'),false);
});

test('空想法或无效数量在页内说明原因，不提交创作请求',async context=>{
 const creates=[];const view=await mountComponent(context,Creator,{modelValue:'',brief:defaultScriptCreationBrief(),onCreate:brief=>creates.push(brief)});
 await click(button(view,'AI 一键创作剧本'));assert.match(textOf(view.host),/先描述你想讲的故事/);assert.deepEqual(creates,[]);
 view.props.value={...view.props.value,brief:{...defaultScriptCreationBrief(),idea:'一个普通的故事',characterCount:0}};await settle();
 await click(button(view,'AI 一键创作剧本'));assert.match(textOf(view.host),/角色数量请填写 1–20 人/);assert.deepEqual(creates,[]);
});

test('只填写想法即可推荐设定，推荐不会自动创作剧本，建议可增删后再生成',async context=>{
 const events=[];let view;
 view=await mountComponent(context,Creator,{modelValue:'',brief:{...defaultScriptCreationBrief(),idea:' 一位陌生人来借一把伞 ',characterCount:0,sceneCount:NaN,durationSeconds:0},
  onRecommend:brief=>events.push(['recommend',brief]),onCreate:brief=>events.push(['create',brief]),
  'onUpdate:brief':brief=>{view.props.value={...view.props.value,brief};}});
 await click(button(view,'推荐人物与场景'));
 assert.equal(events.length,1);assert.equal(events[0][0],'recommend');
 assert.deepEqual(events[0][1],{...defaultScriptCreationBrief(),idea:'一位陌生人来借一把伞'});
 view.props.value={...view.props.value,recommended:true,brief:{...events[0][1],characters:'店主：谨慎\n陌生人：急着回家',scenes:'便利店\n雨中的街角',props:'一把旧伞'}};await settle();
 assert.match(textOf(view.host),/推荐后仍可修改/);assert.ok(button(view,'重新推荐人物与场景'));
 await input(view,'人物与关系要求','店主：热心\n陌生人：急着回家\n邻居：认得伞的主人');
 await input(view,'角色数量','3');await input(view,'场景与切换要求','便利店');await input(view,'场景数量','1');
 await input(view,'剧本重要物品','一把旧伞\n一张照片');
 assert.equal(events.length,1,'编辑建议不能自动提交剧本');
 await click(button(view,'AI 一键创作剧本'));
 assert.equal(events.length,2);assert.equal(events[1][0],'create');assert.equal(events[1][1].characterCount,3);assert.equal(events[1][1].sceneCount,1);
 assert.equal(events[1][1].props,'一把旧伞\n一张照片');
});

test('推荐中冻结建议与创作按钮，空想法不能发起推荐',async context=>{
 const events=[],view=await mountComponent(context,Creator,{modelValue:'',brief:defaultScriptCreationBrief(),onRecommend:brief=>events.push(brief)});
 await click(button(view,'推荐人物与场景'));assert.deepEqual(events,[]);assert.match(textOf(view.host),/先描述你想讲的故事/);
 view.props.value={...view.props.value,brief:{...defaultScriptCreationBrief(),idea:'借伞的故事'},recommending:true};await settle();
 assert.equal(button(view,'正在推荐人物与场景…').props.disabled,true);assert.equal(button(view,'推荐完成后创作剧本').props.disabled,true);
 assert.equal(field(view,'人物与关系要求').props.disabled,true);assert.equal(field(view,'创作剧本文本').props.disabled,true);
 assert.equal(view.nodes().some(node=>node.props.role==='dialog'),false);
});

test('生成结果可编辑并主动采用，忙碌时冻结要求与结果避免覆盖',async context=>{
 const events=[];let view;
 const firstScript='【场景：修理铺】\n维修师：是谁寄来的？';
 view=await mountComponent(context,Creator,{modelValue:firstScript,brief:{...defaultScriptCreationBrief(),idea:'维修师收到木盒'},
  'onUpdate:modelValue':script=>{events.push(['edit',script]);view.props.value={...view.props.value,modelValue:script};},
  onNext:()=>events.push(['next']),onUseExisting:()=>events.push(['existing']),onCreate:()=>events.push(['create'])});
 assert.equal(field(view,'创作剧本文本').props.value,firstScript);
 await input(view,'创作剧本文本',firstScript+'\n送货员：盒子没有署名。');
 await click(button(view,'使用剧本并继续'));assert.deepEqual(events.map(event=>event[0]),['edit','next']);
 await click(button(view,'去输入已有剧本'));assert.equal(events.at(-1)[0],'existing');
 view.props.value={...view.props.value,busy:true,status:'正在创作故事与角色对白'};await settle();
 const count=events.length;await input(view,'创作剧本文本','迟到输入');await input(view,'故事想法','新的故事');
 assert.equal(events.length,count);assert.equal(field(view,'创作剧本文本').props.disabled,true);assert.equal(field(view,'故事想法').props.disabled,true);
 assert.equal(button(view,'正在创作剧本…').props.disabled,true);assert.equal(button(view,'使用剧本并继续').props.disabled,true);
 assert.match(textOf(view.host),/正在创作故事与角色对白/);
});

test('保存草稿允许未填想法，生成校验拒绝不合法数据，完整要求可稳定还原',()=>{
 const empty=defaultScriptCreationBrief();assert.deepEqual(readScriptCreationBrief(empty),empty);
 assert.throws(()=>validatedScriptCreationBrief(empty),/先描述/);
 const brief={...empty,idea:'故事',characters:'甲与乙',scenes:'室内转室外',props:'木盒',dialogueStyle:'日常口语'};
 assert.deepEqual(validatedScriptCreationBrief(JSON.parse(JSON.stringify(brief))),brief);
 for(const patch of [{characterCount:1.5},{sceneCount:21},{durationSeconds:9},{idea:'字'.repeat(4001)},{genre:'字'.repeat(101)},{dialogueStyle:'字'.repeat(2001)}])
  assert.throws(()=>validatedScriptCreationBrief({...brief,...patch}));
 assert.throws(()=>readScriptCreationBrief([]));assert.throws(()=>readScriptCreationBrief(null));
});
