import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { readFile } from "node:fs/promises";
import { componentServer } from "./helpers/component-host.mjs";
import { hasOriginalAssetArtifacts,originalAssetPureHost } from "./helpers/laoma-original-assets-host.mjs";
import * as engine from "../src/creation/laoma-asset-coverage-engine.js";

const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {buildOriginalAssetCoverageRequest,decodeOriginalAssetCoverageResponse}=await server.ssrLoadModule("/src/creation/original-asset-coverage.ts");
const available=await hasOriginalAssetArtifacts(false),original=available?await originalAssetPureHost("laoma-asset-coverage.manifest.json"):null;
const clone=value=>JSON.parse(JSON.stringify(value)),ids=()=>{let n=0;return()=>`new-${++n}`;};
const item=(id,name,extra={})=>({id,name,description:`${name}既有静态设定`,imageUrl:"",referenceImages:[],voiceDescription:"用户固定声线",layoutStyle:"无",imagePrompt:"原生图提示词",...extra});
const project=extra=>({id:"p1",scriptText:"林夏拿出手机，递给陈舟。\n\n陈舟打开手机屏幕，显示出裂纹。",visualStyle:{presetId:"anime-3d"},characters:[item("c1","林夏"),item("c2","陈舟")],scenes:[],props:[item("p1","手机",{description:"黑色手机，屏幕完好。"})],storyboards:[],...extra});
const patch=()=>({propChecks:[{name:"手机",uses:[{sourceId:1,state:"林夏持有，屏幕完好"},{sourceId:2,state:"陈舟持有，屏幕出现裂纹"}],fitsAllUses:false,changeNames:["手机","手机-碎屏"]}],coverage:[{sourceId:1,assets:[{kind:"characters",name:"林夏"},{kind:"characters",name:"陈舟"},{kind:"props",name:"手机"}]},{sourceId:2,assets:[{kind:"characters",name:"陈舟"},{kind:"props",name:"手机-碎屏"}]}],additions:[{kind:"props",name:"手机-碎屏",description:"黑色手机，屏幕已出现裂纹，白色背景。",sourceQuote:"陈舟打开手机屏幕，显示出裂纹。"}],corrections:[{kind:"props",name:"手机",description:"黑色手机，首次出场屏幕完好，白色背景。",sourceQuote:"林夏拿出手机，递给陈舟。"}]});
const parse=(p,raw,candidate=p)=>engine.parseAssetCoveragePatch(typeof raw==="string"?raw:JSON.stringify(raw),p,candidate);
const decode=(p,raw,options={})=>decodeOriginalAssetCoverageResponse(p,typeof raw==="string"?raw:JSON.stringify(raw),{idFactory:ids(),...options});
const result=callback=>{try{return{value:clone(callback())};}catch(error){return{error:{message:error.message,...(error.code?{code:error.code}:{}),...(error.correctionHint?{correctionHint:error.correctionHint}:{})}};}};
function originalDecode(source,raw,current=source,candidate=source){const p=original.parseAssetCoveragePatch(raw,source,candidate),preview=original.previewAssetCoverage(source,p),warnings=[...original.assetStyleWarnings(preview,source.visualStyle),...original.assetDescriptionWarnings(preview,source.visualStyle)];if(warnings.length)throw Error(warnings[0]);const applied=original.applyAssetCoveragePatch(current,source,p,ids());return{patch:p,preview,project:applied.project,skipped:applied.skipped};}
function sameParse(p,cases){for(const value of cases){const raw=typeof value==="string"?value:JSON.stringify(value);assert.deepEqual(result(()=>engine.parseAssetCoveragePatch(raw,p,p)),result(()=>original.parseAssetCoveragePatch(raw,p,p)));}}

test("核对闭包锁定原发行11主声明与33共享声明，不带transport/bootstrap",async()=>{
  const m=JSON.parse(await readFile(new URL("../src/creation/laoma-asset-coverage.manifest.json",import.meta.url),"utf8"));assert.equal(m.version,"0.1.219");assert.equal(m.mainBindings.length,11);assert.equal(m.sharedBindings.length,33);assert.deepEqual(Object.values(m.mainApi),["_E","zE","LE","BE"]);
  const source=await readFile(new URL("../src/creation/laoma-asset-coverage-engine.js",import.meta.url),"utf8");assert.doesNotMatch(source,/\b(?:fetch\(|localStorage\.|window\.|XMLHttpRequest|apiKey|Authorization)\b/u);
});

test("完整性核对发真实连续性system和name/description候选，不混入声音、图片或身份字段",()=>{
  const p=project(),before=clone(p),request=buildOriginalAssetCoverageRequest(p),content=JSON.parse(request.content);
  assert.match(request.system,/你是短剧资产连续性审校员/);assert.match(request.system,/propChecks/);assert.match(request.system,/现有协议不支持新增人物造型关联/);assert.match(request.system,/禁止 voiceDescription、identityName、lookStage、lookEvidence/);
  assert.deepEqual(content.sourceRows,[{id:1,text:"林夏拿出手机，递给陈舟。"},{id:2,text:"陈舟打开手机屏幕，显示出裂纹。"}]);assert.deepEqual(content.candidate.props,[{name:"手机",description:"黑色手机，屏幕完好。"}]);assert.equal(request.maxOutputTokens,8192);assert.deepEqual(request.outputContract,{kind:"asset-coverage",visualStyle:p.visualStyle});assert.equal("mode"in request,false);assert.deepEqual(p,before);
  request.outputContract.visualStyle.presetId="custom";assert.equal(p.visualStyle.presetId,"anime-3d");
});

test("完整核对请求各项目风格与原_E逐字一致，candidate独立且不删改剧本",{skip:!available},()=>{
  for(const presetId of ["modern-realistic","anime-3d","fantasy-2-5d","republic-film","period-realistic","xianxia","kids-animation","romance-anime","japanese-anime","chinese-mystery","daily-vlog","crime-film","western-city","chibi","american-comic","custom"]){const p=project({visualStyle:{presetId,customPrompt:"  用户风格资料\n不改原文  "}}),candidate=clone(p);candidate.props.push(item("p2","信封"));const request=buildOriginalAssetCoverageRequest(p,candidate),expected=original.buildAssetCoveragePrompt(p,candidate);assert.equal(request.system,expected.system);assert.equal(request.content,expected.content);assert.equal(JSON.parse(request.content).candidate.props.length,2);}
});

test("逐段coverage和道具状态拆分按原patch预览/合并，不自动制造额外实例",{skip:!available},()=>{
  const p=project(),before=clone(p),raw=JSON.stringify(patch()),actual=decode(p,raw);assert.deepEqual(clone(actual),clone(originalDecode(p,raw)));assert.deepEqual(p,before);
  assert.equal(actual.project.props.length,2);assert.equal(actual.project.props[0].description,patch().corrections[0].description);assert.equal(actual.project.props[1].name,"手机-碎屏");assert.equal(actual.project.props[1].layoutStyle,"多宫格");assert.equal(actual.project.props[1].imageUrl,"");assert.deepEqual(actual.project.characters,p.characters);
});

test("corrections只改未生图未固定且未改写的原id/name，保留后来用户操作并返回skipped",{skip:!available},()=>{
  const source=project(),parsed=parse(source,patch());
  for(const mutate of [p=>{p.props[0].imageUrl="/uploads/product.png";},p=>{p.props[0].referenceImages=["/library/ref.png"];},p=>{p.props[0].identityLocked=true;},p=>{p.props[0].description="等待期间用户重写";},p=>{p.props[0].id="later-replaced-id";}]){
    const current=clone(source);mutate(current);current.props.push(item("later","用户后来新增物品"));const before=clone(current),actual=decode(source,patch(),{mergeProject:current});assert.deepEqual(clone(actual),clone(originalDecode(source,JSON.stringify(patch()),current)));assert.deepEqual(actual.project.props[0],before.props[0]);assert.deepEqual(actual.project.props[1],before.props[1]);assert.deepEqual(actual.skipped,["手机"]);assert.equal(actual.project.props[2].name,"手机-碎屏");assert.deepEqual(current,before);
  }
  const renamed=clone(source);renamed.props[0].name="用户后来改名";const applied=engine.applyAssetCoveragePatch(renamed,source,parsed,ids());assert.deepEqual(applied.skipped,[]);assert.equal(applied.project.props[0].name,"用户后来改名");
});

test("BE按原仅guard项目和剧本，迟到换项目/改文拒绝，风格变化本身不增加伪造guard",{skip:!available},()=>{
  const p=project(),parsed=parse(p,patch());for(const change of [{id:"p2"},{scriptText:p.scriptText+"新稿"}]){const current={...clone(p),...change};assert.deepEqual(result(()=>engine.applyAssetCoveragePatch(current,p,parsed,ids())),result(()=>original.applyAssetCoveragePatch(current,p,parsed,ids())));assert.throws(()=>engine.applyAssetCoveragePatch(current,p,parsed),/项目或剧本已变化/);}
  const current={...clone(p),visualStyle:{presetId:"custom",customPrompt:"后来修改风格"}};assert.equal(engine.applyAssetCoveragePatch(current,p,parsed,ids()).project.visualStyle.customPrompt,"后来修改风格");
});

test("顶层与修改项不接受未知字段或声线/身份注入，原文引文/目标范围/重复严格检查",{skip:!available},()=>{
  const p=project(),cases=[];for(const mutate of [x=>{x.voiceDescription="偷偷改声线";},x=>{x.additions[0].identityName="林夏";},x=>{x.corrections[0].voiceDescription="新声线";},x=>{x.additions[0].kind="prop";},x=>{x.additions[0].sourceQuote="伪造引文不在正文";},x=>{x.additions[0].sourceQuote="林夏";},x=>{x.additions[0].name="手机";},x=>{x.corrections[0].name="不存在";},x=>{x.corrections.push(clone(x.corrections[0]));},x=>{x.additions.push({...clone(x.additions[0]),name:"手机-碎屏"});},x=>{x.additions[0].description="字".repeat(2001);}]){const value=patch();mutate(value);cases.push(value);assert.throws(()=>parse(p,value),/素材补漏结果无效/);}
  sameParse(p,cases);
  const intro=project({scriptText:"人物介绍：资料只有这句话\n\n林夏拿出手机，递给陈舟。\n\n陈舟打开手机屏幕，显示出裂纹。"}),value=patch();value.additions[0].sourceQuote="人物介绍：资料只有这句话";assert.throws(()=>parse(intro,value),/正文依据不正确/);
});

test("原协议不支持变体或新增声线字段，现有声线与身份保持不变",()=>{
  const p=project();p.characters[0].identityLocked=true;p.characters[0].identityId="master";p.characters[0].lookStage="原造型";p.characters[0].lookEvidence="原依据";const value=patch();value.corrections.push({kind:"characters",name:"林夏",description:"拟修改外观",sourceQuote:"林夏拿出手机，递给陈舟。"});const output=decode(p,value);assert.deepEqual(output.project.characters[0],p.characters[0]);assert.ok(output.skipped.includes("林夏"));
  for(const field of ["voiceDescription","identityName","lookStage","lookEvidence"]){const invalid=patch();invalid.additions[0][field]="不能在本道协议传入";assert.throws(()=>parse(p,invalid),/未支持字段/);}
});

test("propChecks必须覆盖原props顺序，状态定位真实段落且false须关联真实道具修改",{skip:!available},()=>{
  const p=project(),cases=[];for(const mutate of [x=>{x.propChecks=[];},x=>{x.propChecks[0].name="手机-碎屏";},x=>{x.propChecks[0].uses[0].sourceId=3;},x=>{x.propChecks[0].uses[0].state="";},x=>{x.propChecks[0].uses=Array.from({length:7},()=>({sourceId:1,state:"状态"}));},x=>{x.propChecks[0].changeNames=[];},x=>{x.propChecks[0].changeNames=["林夏"];},x=>{x.propChecks[0].fitsAllUses="true";}]){const value=patch();mutate(value);cases.push(value);assert.throws(()=>parse(p,value),/素材补漏结果无效/);}sameParse(p,cases);
  const two=project();two.props.push(item("p2","信封"));const value=patch();value.propChecks.push({name:"信封",uses:[],fitsAllUses:true,changeNames:[]});assert.equal(parse(two,value).propChecks[1].uses.length,0);value.propChecks.reverse();assert.throws(()=>parse(two,value),/错序/);
});

test("coverage完整逐段按原id顺序且每项精确对应候选或新增资产",{skip:!available},()=>{
  const p=project(),cases=[];for(const mutate of [x=>{x.coverage.pop();},x=>{x.coverage.reverse();},x=>{x.coverage[0].sourceId=8;},x=>{x.coverage[0].assets[0].name="未存在角色";},x=>{x.coverage[1].assets[1].kind="prop";},x=>{x.coverage[0].assets=Array.from({length:101},()=>({kind:"props",name:"手机"}));}]){const value=patch();mutate(value);cases.push(value);assert.throws(()=>parse(p,value),/素材补漏结果无效/);}sameParse(p,cases);
  const unchanged=patch();unchanged.additions=[];unchanged.corrections=[];unchanged.propChecks[0].fitsAllUses=true;unchanged.propChecks[0].changeNames=[];unchanged.coverage[1].assets[1].name="手机";const next=decode(p,unchanged);assert.deepEqual(next.project,p);assert.deepEqual(next.skipped,[]);
});

test("按原丢弃允许位置的多余诊断键，不把prompt建议误升级为额外parser限制",{skip:!available},()=>{
  const p=project(),value=patch();value.propChecks[0].extra="ignored";value.propChecks[0].uses[0].extra=true;value.coverage[0].extra=true;value.coverage[0].assets[0].extra=true;value.propChecks[0].fitsAllUses=true;
  sameParse(p,[value]);const parsed=parse(p,value);assert.equal("extra"in parsed.propChecks[0],false);assert.equal("extra"in parsed.coverage[0],false);assert.equal(parsed.propChecks[0].changeNames.length,2,"true usually has no changes, but the original parser does not forbid changes");
});

test("style/描述校验使用LE完整预览，首个警告阻止整次应用，不偷偷修正或重试",{skip:!available},()=>{
  for(const extra of [{visualStyle:{presetId:"modern-realistic"}},{visualStyle:{presetId:"period-realistic"}}]){const p=project(extra),before=clone(p),raw=JSON.stringify(patch()),actual=result(()=>decode(p,raw));assert.deepEqual(actual,result(()=>originalDecode(p,raw)));assert.ok(actual.error);assert.deepEqual(p,before);}
  const p=project({visualStyle:{presetId:"modern-realistic"}});p.characters[0].description="古装宫殿青年人物";assert.equal(result(()=>decode(p,patch())).error.message,"古装");
});

test("候选与当前素材每类100限制分别校验，失败原子保留",{skip:!available},()=>{
  const p=project(),value=patch();p.props=Array.from({length:100},(_,n)=>item(`p${n}`,n?`道具${n}`:"手机"));value.propChecks=p.props.map(prop=>({name:prop.name,uses:[],fitsAllUses:true,changeNames:[]}));sameParse(p,[value]);assert.throws(()=>parse(p,value),/数量上限/);
  const source=project(),current=clone(source);current.props.push(...Array.from({length:99},(_,n)=>item(`later${n}`,`后来道具${n}`)));const before=clone(current);assert.deepEqual(result(()=>decode(source,patch(),{mergeProject:current})),result(()=>originalDecode(source,JSON.stringify(patch()),current)));assert.throws(()=>decode(source,patch(),{mergeProject:current}),/超过 100/);assert.deepEqual(current,before);
});

test("坏JSON保留原结构诊断，不增加本地修补或隐式第二次模型调用",{skip:!available},()=>{
  const p=project();sameParse(p,['没有JSON','{"propChecks":[],"coverage":[],"additions":[],"corrections":[}',`文本\n${JSON.stringify(patch())}\n结束`]);assert.equal(result(()=>parse(p,'{"a":')).error.code,"INVALID_MODEL_JSON");
});
