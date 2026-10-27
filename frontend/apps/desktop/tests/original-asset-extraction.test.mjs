import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { readFile } from "node:fs/promises";
import { componentServer } from "./helpers/component-host.mjs";
import { hasOriginalAssetArtifacts,originalAssetPureHost } from "./helpers/laoma-original-assets-host.mjs";
import * as engine from "../src/creation/laoma-asset-extraction-engine.js";

const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {buildOriginalAssetRequest,decodeOriginalAssetResponse}=await server.ssrLoadModule("/src/creation/original-asset-extraction.ts");
const available=await hasOriginalAssetArtifacts(),original=available?await originalAssetPureHost():null;
const plain=value=>JSON.parse(JSON.stringify(value));
const ids=()=>{let n=0;return()=>`asset-${++n}`;};
const item=(id,name,extra={})=>({id,name,description:`${name}既有描述`,imageUrl:`/assets/${id}.png`,referenceImages:[`/refs/${id}.png`],layoutStyle:"无",imagePrompt:"保留原提示词",...extra});
const project=extra=>({id:"p1",scriptText:"林夏走进客厅。\n林夏：你好。\n陈舟抬头看向林夏。\n陈舟：请坐。",visualStyle:{presetId:"modern-realistic"},characters:[],scenes:[],props:[],storyboards:[],...extra});
const assets=extra=>({characters:[{name:"林夏",description:"年轻女性，黑色短发，穿着白色衬衫。",voiceDescription:"清晰自然的青年女声"}],scenes:[{name:"客厅",description:"空镜头，现代公寓客厅。"}],props:[],...extra});
const decode=(p,a)=>decodeOriginalAssetResponse(p,typeof a==="string"?a:JSON.stringify(a),{idFactory:ids()});
const result=callback=>{try{return{value:plain(callback())};}catch(error){return{error:{message:error.message,...(error.code?{code:error.code}:{}),...(error.correctionHint?{correctionHint:error.correctionHint}:{})}};}};
function originalDecode(p,raw,mergeProject=p){
  const visualStyle=original.validateOriginalAssetStyle(p.visualStyle),normalized=original.normalizeExtractedAssets(p,original.parseAssetResponse(raw)),a=normalized.assets;
  if(!a.characters.length&&!a.scenes.length&&!a.props.length){const pending=normalized.pendingLooks.map(({item,reason})=>`“${item.name}”：${reason}`).join("；");throw Error(`识别结果已保留，${pending||"没有可应用的素材"}；再次点击仅恢复原结果，不会重复调用模型。`);}
  const dry=original.mergeExtractedAssets(p,a,ids());if(dry.error)throw Error(`${dry.error}；未自动重试，原素材保留`);
  const merged=original.mergeExtractedAssets(mergeProject,a,ids());if(merged.error)throw Error(`${merged.error}；未自动重试，原素材保留`);
  return{project:merged.project,assets:a,pendingLooks:normalized.pendingLooks,warnings:[...original.assetStyleWarnings(a,visualStyle),...original.assetDescriptionWarnings(a,visualStyle),...original.missingVisualCastWarnings(p,a)]};
}

test("原识别闭包清单锁定发行源和声明，不包含网络或应用bootstrap",async()=>{
  const manifest=JSON.parse(await readFile(new URL("../src/creation/laoma-asset-extraction.manifest.json",import.meta.url),"utf8"));
  assert.equal(manifest.version,"0.1.219");assert.equal(manifest.mainBindings.length,14);assert.equal(manifest.sharedBindings.length,50);
  assert.deepEqual(Object.values(manifest.mainApi),["gp","pp","mC","qE"]);
  const source=await readFile(new URL("../src/creation/laoma-asset-extraction-engine.js",import.meta.url),"utf8");assert.doesNotMatch(source,/\b(?:fetch\(|localStorage\.|window\.|XMLHttpRequest|apiKey|Authorization)\b/u);
});

test("通用识别包含原文分段及说话人证据，fast分支保留完整system且只改content",()=>{
  const p=project({characters:[item("c1","林夏",{voiceDescription:"用户声线"})]}),general=buildOriginalAssetRequest(p,"other"),fast=buildOriginalAssetRequest(p,"deepseek-official-v4-pro");
  assert.equal(general.mode,"asset-extraction-single");assert.equal(general.maxOutputTokens,8192);assert.equal(fast.mode,"asset-extraction-fast");assert.equal(fast.maxOutputTokens,32768);
  assert.equal(general.system,fast.system);assert.match(general.system,/identityName/);assert.match(general.system,/voiceDescription/);assert.match(general.system,/仅返回一个完整合法 JSON 对象/);
  const g=JSON.parse(general.content),f=JSON.parse(fast.content);assert.ok(g.sourceRows.length);assert.ok(g.sourceCastEvidence.length);assert.equal("sourceRows"in f,false);assert.equal("sourceCastEvidence"in f,false);
  assert.deepEqual(f.existingAssets.characters,[{name:"林夏",description:"林夏既有描述",voiceDescription:"用户声线"}]);assert.equal(f.script,p.scriptText);assert.equal("id"in f.existingAssets.characters[0],false);
});

test("五项原模型白名单、token规则和所有风格请求与原发行纯函数逐字一致",{skip:!available},()=>{
  const models=["","other","deepseek-official-v4-pro","deepseek-official-flash","kuaizi-deepseek-v4-pro","kuaipao-gpt-6.1-sol","dashscope-qwen3.8-flash","Deepseek-official-v4-pro"];
  for(const presetId of ["modern-realistic","anime-3d","fantasy-2-5d","republic-film","period-realistic","xianxia","kids-animation","romance-anime","japanese-anime","chinese-mystery","daily-vlog","crime-film","western-city","chibi","american-comic","custom"]){const p=project({visualStyle:{presetId,customPrompt:"  墨线与纸张质感\n留白  "},characters:[item("c1","林夏",{voiceDescription:"原声线"})],props:[item("p1","信封")]});
    for(const model of models){const fast=original.isOriginalAssetFastModel(model),mode=fast?"asset-extraction-fast":"asset-extraction-single",prompt=(fast?original.buildFastAssetPrompt:original.buildGeneralAssetPrompt)(p);
      assert.deepEqual(plain(buildOriginalAssetRequest(p,model)),{version:1,mode,modelKey:model,...plain(prompt),maxOutputTokens:original.originalAssetOutputTokens(model,mode)});
    }
  }
});

test("原style schema和空剧本前置约束不改写用户原文",()=>{
  assert.throws(()=>buildOriginalAssetRequest(project({scriptText:" \n "})),/请先输入剧本/);
  for(const visualStyle of ["modern-realistic",{presetId:"missing"},{presetId:"modern-realistic",extra:1},{presetId:"custom",customPrompt:"x".repeat(1001)}])assert.throws(()=>buildOriginalAssetRequest(project({visualStyle})),/请先选择画面风格/);
  const p=project({scriptText:" \n林夏：原稿。\n ",visualStyle:{presetId:"custom",customPrompt:"  保留空白  "}}),before=structuredClone(p);buildOriginalAssetRequest(p);assert.deepEqual(p,before);
});

test("JSON读取只截取完整对象，格式错误留诊断且不本地修补",{skip:!available},()=>{
  const raws=[`说明\n\`\`\`json\n${JSON.stringify(assets())}\n\`\`\``,JSON.stringify(assets({characters:[{name:" 林夏 ",description:"长".repeat(2001),voiceDescription:""}]})),JSON.stringify(assets({characters:[{name:"林夏",description:"",voiceDescription:3}]})),JSON.stringify(assets({characters:[{name:"林夏",description:"",voiceDescription:"声".repeat(301)}]})),JSON.stringify({characters:[],scenes:[],props:[]}),'{"characters":[{"name":"林夏"}],"scenes":[],"props":[}',"没有JSON"];
  for(const raw of raws)assert.deepEqual(result(()=>engine.parseAssetResponse(raw)),result(()=>original.parseAssetResponse(raw)));
  assert.equal(engine.parseAssetResponse(raws[0]).characters[0].name,"林夏");assert.equal(engine.parseAssetResponse(raws[1]).characters[0].description.length,2000);
  assert.equal(result(()=>engine.parseAssetResponse(raws[5])).error.code,"INVALID_MODEL_JSON");
});

test("合并保留已有成品图、参考图、描述、固定身份及非空声线，仅安全补空",()=>{
  const p=project({characters:[item("c1","林夏",{voiceDescription:"用户固定声线",identityLocked:true}),item("c2","陈舟",{voiceDescription:""})],scenes:[item("s1","客厅")]});const before=structuredClone(p);
  const next=decode(p,assets({characters:[{name:"林夏",description:"模型试图改写",voiceDescription:"模型新声线"},{name:"陈舟",description:"模型试图改写",voiceDescription:"稳重中年男声"},{name:"新人物",description:"新人物",voiceDescription:""}]}));
  assert.deepEqual(p,before);assert.deepEqual(next.project.characters[0],p.characters[0]);assert.equal(next.project.characters[1].voiceDescription,"稳重中年男声");assert.equal(next.project.characters[1].description,p.characters[1].description);assert.equal(next.project.characters[2].layoutStyle,"三视图");assert.equal(next.project.characters[2].imageUrl,"");assert.deepEqual(next.project.characters[2].referenceImages,[]);assert.deepEqual(next.project.scenes[0],p.scenes[0]);
});

test("识别冻结源用于换装规范化，实际合并使用后来上传/固定/新增素材的当前稿",{skip:!available},()=>{
  const source=project({characters:[item("c1","林夏",{imageUrl:"",referenceImages:[],voiceDescription:""})]}),current=structuredClone(source);
  Object.assign(current.characters[0],{description:"等待期间用户改写的设定",imageUrl:"/uploaded/new.png",referenceImages:["/library/ref.png"],voiceDescription:"用户后来固定声线",identityLocked:true});current.props.push(item("user-new","用户新增物品"));
  const raw=JSON.stringify(assets({characters:[{name:"林夏",description:"模型旧描述",voiceDescription:"模型声线"},{name:"陈舟",description:"新增陈舟",voiceDescription:"男声"}],props:[{name:"信封",description:"白色背景信封"}]})),before=structuredClone(current);
  const actual=decodeOriginalAssetResponse(source,raw,{idFactory:ids(),mergeProject:current});assert.deepEqual(plain(actual),plain(originalDecode(source,raw,current)));
  assert.deepEqual(actual.project.characters[0],before.characters[0]);assert.deepEqual(actual.project.props[0],before.props[0]);assert.equal(actual.project.characters[1].name,"陈舟");assert.equal(actual.project.props[1].name,"信封");assert.deepEqual(current,before);assert.equal(source.characters[0].imageUrl,"");
});

test("源稿dry-check与当前稿实际合并均保留原100项原子上限",{skip:!available},()=>{
  const full=project({characters:Array.from({length:100},(_,n)=>item(`c${n}`,`人物${n}`))}),less=structuredClone(full);less.characters.pop();
  const raw=JSON.stringify(assets({characters:[{name:"新人物",description:"新增"}],scenes:[]}));
  for(const[source,current]of [[full,less],[less,full]]){
    const before=structuredClone(current);assert.deepEqual(result(()=>decodeOriginalAssetResponse(source,raw,{mergeProject:current,idFactory:ids()})),result(()=>originalDecode(source,raw,current)));assert.match(result(()=>decodeOriginalAssetResponse(source,raw,{mergeProject:current})).error.message,/超过 100/);assert.deepEqual(current,before);
  }
});

test("有依据换装绑定真实主角色并继承同龄声线，跨年龄保留候选声线",()=>{
  const p=project({scriptText:"林夏换上红色礼服，走进大厅。\n多年以前，八岁的林夏站在校门口。",characters:[item("c1","林夏",{description:"二十五岁女性，黑色短发。",voiceDescription:"原固定成年女声"})]});
  const output=decode(p,assets({characters:[{name:"林夏-礼服",description:"二十五岁女性，红色礼服。",voiceDescription:"模型另一声线",identityName:" @林夏 ",lookStage:"换上礼服",lookEvidence:"林夏换上红色礼服，走进大厅。"},{name:"林夏-童年",description:"八岁女孩，校服。",voiceDescription:"清脆童声",identityName:"林夏",lookStage:"八岁童年",lookEvidence:"多年以前，八岁的林夏站在校门口。"}],scenes:[]}));
  assert.equal(output.pendingLooks.length,0);assert.equal(output.project.characters[1].identityId,"c1");assert.equal(output.project.characters[1].voiceDescription,"原固定成年女声");assert.equal(output.project.characters[2].identityId,"c1");assert.equal(output.project.characters[2].voiceDescription,"清脆童声");
});

test("不明确的身份、阶段或原文依据进入pending，不自动捏造或覆盖主项",()=>{
  const p=project({characters:[item("c1","林夏")]}),a=assets({characters:[{name:"林夏-换装",description:"新外观",identityName:"林夏",lookStage:"礼服",lookEvidence:"原文未发生的换装"},{name:"陌生人-换装",description:"新外观",identityName:"陌生人",lookStage:"礼服",lookEvidence:"林夏走进客厅。"},{name:"林夏-无阶段",description:"新外观",identityName:"林夏",lookStage:"",lookEvidence:"林夏走进客厅。"}]});const output=decode(p,a);
  assert.equal(output.pendingLooks.length,3);assert.equal(output.project.characters.length,1);assert.deepEqual(output.project.characters[0],p.characters[0]);assert.match(output.pendingLooks[0].reason,/原文/);assert.match(output.pendingLooks[1].reason,/唯一/);assert.match(output.pendingLooks[2].reason,/阶段/);
  assert.throws(()=>decode(p,{...a,scenes:[]}),/识别结果已保留/);
});

test("连续证据按原NFKC和唯一位置恢复原文，拼接证据只保留最早连续片段",{skip:!available},()=>{
  const p=project({scriptText:"林夏换上　红色礼服，站在镜前。\n陈舟递来一把雨伞。",characters:[item("c1","林夏")]}),base={name:"林夏-礼服",description:"礼服",identityName:"林夏",lookStage:"换上礼服"};
  for(const lookEvidence of ["林夏换上红色礼服，站在镜前。","陈舟递来一把雨伞。；林夏换上　红色礼服，站在镜前。","换装不存在"]){const a=assets({characters:[{...base,lookEvidence}],scenes:[]});assert.deepEqual(plain(engine.normalizeExtractedAssets(p,a)),plain(original.normalizeExtractedAssets(p,a)));}
  assert.equal(engine.normalizeExtractedAssets(p,assets({characters:[{...base,lookEvidence:"林夏换上红色礼服，站在镜前。"}]})).assets.characters[0].lookEvidence,"林夏换上　红色礼服，站在镜前。");
});

test("购物点赞组件不入实体道具，已存在素材及原文实体红心按原规则保留",{skip:!available},()=>{
  for(const [scriptText,existing]of [["林夏：点个红心，点击链接。",[]],["林夏拿起一枚红心，递向镜头。",[]],["林夏：点击链接。",[item("p1","链接")]]]){
    const p=project({scriptText,props:existing}),a=assets({props:[{name:"链接",description:"购买链接"},{name:"点赞按钮",description:"按钮"},{name:"红心",description:"红心点赞图标"},{name:"信封",description:"白色背景，信封"}]});
    const normalized=engine.normalizeExtractedAssets(p,a);assert.deepEqual(plain(normalized),plain(original.normalizeExtractedAssets(p,a)));assert.ok(normalized.assets.props.some(item=>item.name==="信封"));assert.equal(normalized.assets.props.some(item=>item.name==="点赞按钮"),false);
    assert.equal(normalized.assets.props.some(item=>item.name==="红心"),scriptText.includes("拿起"));assert.equal(normalized.assets.props.some(item=>item.name==="链接"),!!existing.length);
  }
});

test("100项上限原子拒绝，大小写重名去重且手工排除或冲突绑定不补回",()=>{
  const p=project({characters:Array.from({length:100},(_,n)=>item(`c${n}`,`人物${n}`))}),before=structuredClone(p);assert.throws(()=>decode(p,assets({characters:[{name:"新人物",description:"新增"}]})),/超过 100/);assert.deepEqual(p,before);
  const newAssets=assets({characters:[{name:"Alice",description:"A"},{name:" alice ",description:"重复"}],scenes:[],props:[{name:"信封",description:"白色背景信封"}]}),base=project({storyboards:[{id:"shot1",sceneName:"",visual:"",structuredPrompt:{characters:["Alice"],scenes:[],props:["信封"]},linkedAssetIds:[],excludedAssetIds:["asset-2"]},{id:"shot2",sceneName:"",visual:"",structuredPrompt:{characters:["Alice"],scenes:[],props:[]},linkedAssetIds:["missing-id"]}]});
  const output=decode(base,newAssets);assert.equal(output.project.characters.length,1);assert.deepEqual(output.project.storyboards[0].automaticAssetIds,["asset-1"]);assert.equal(output.project.storyboards[1].automaticAssetIds,undefined);
});

test("完整回包到pending/合并/风格诊断/漏人物告警与原VM逐项差分",{skip:!available},()=>{
  const cases=[
    [project(),assets()],
    [project({characters:[item("c1","林夏",{voiceDescription:"用户声线"})]}),assets({characters:[{name:"林夏",description:"古装宫殿五官衣服",voiceDescription:"不同声线"}],props:[{name:"信封",description:"白色背景"}]})],
    [project({characters:[item("c1","林夏")]}),assets({characters:[{name:"林夏-雨衣",description:"雨衣",identityName:"林夏",lookStage:"雨衣",lookEvidence:"未发生的换衣"}]})],
    [project(),assets({characters:[{name:"主角".repeat(50),description:"描".repeat(2001),voiceDescription:""}],props:[]})],
    [project({characters:Array.from({length:100},(_,n)=>item(`c${n}`,`人物${n}`))}),assets({characters:[{name:"新角色",description:"新增"}]})],
  ];
  for(const[p,a]of cases){const before=structuredClone(p),raw=JSON.stringify(a);assert.deepEqual(result(()=>decode(p,raw)),result(()=>originalDecode(p,raw)));assert.deepEqual(p,before);}
  const missing=decode(project({scriptText:"陈舟（站在门口）：请坐。"}),assets({characters:[],props:[]})).warnings;assert.ok(missing.some(message=>/正文实际出场人物/.test(message)));
});
