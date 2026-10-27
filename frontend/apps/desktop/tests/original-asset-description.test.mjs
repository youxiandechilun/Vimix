import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {readFile} from "node:fs/promises";
import {componentServer} from "./helpers/component-host.mjs";
import {hasOriginalAssetArtifacts,originalAssetPureHost} from "./helpers/laoma-original-assets-host.mjs";
import * as engine from "../src/creation/laoma-asset-description-engine.js";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const api=await server.ssrLoadModule("/src/creation/original-asset-description.ts");
const available=await hasOriginalAssetArtifacts(false),original=available?await originalAssetPureHost("laoma-asset-description.manifest.json"):null;
const clone=value=>JSON.parse(JSON.stringify(value));
const asset=(id,name)=>({id,name,description:`${name}原有静态设计`,voiceDescription:"原固定声线",imageUrl:"/final.png",referenceImages:["/ref.png"],identityLocked:true});
const project=extra=>({id:"p1",scriptText:"林夏拿出手机。\n\n陈舟走进客厅。",visualStyle:{presetId:"anime-3d"},characters:[asset("c1","林夏"),asset("c2","陈舟")],scenes:[asset("s1","客厅")],props:[asset("p1","手机")],...extra});
const target=(p,kind)=>({...p[kind][0],kind});
const reply=(kind,name,description)=>({characters:[],scenes:[],props:[],[kind]:[{name,description}]});
const result=callback=>{try{return{value:clone(callback())};}catch(error){return{error:{message:error.message,...(error.code?{code:error.code}:{}),...(error.correctionHint?{correctionHint:error.correctionHint}:{})}};}};
function originalDecode(p,t,raw){const value=original.parseModelJson(raw),description=original.parseAssetDescriptionValue(value,t.kind,t.name),warnings=original.assetDescriptionWarnings(value,p.visualStyle);if(warnings.length)throw Error(warnings[0]);return{description,original:t.description,name:t.name};}

test("原描述闭包只含8主声明和20共享声明，不带transport或UI",async()=>{
  const manifest=JSON.parse(await readFile(new URL("../src/creation/laoma-asset-description.manifest.json",import.meta.url),"utf8"));
  assert.deepEqual(manifest.mainApi,{buildAssetDescriptionPrompt:"VE",parseAssetDescriptionValue:"jE"});assert.equal(manifest.mainBindings.length,8);assert.equal(manifest.sharedBindings.length,20);
  for(const file of["laoma-asset-description-engine.js","laoma-asset-description-kernel.js"]){const text=await readFile(new URL(`../src/creation/${file}`,import.meta.url),"utf8");assert.doesNotMatch(text,/\b(?:fetch\(|window\.|localStorage\.|XMLHttpRequest|Authorization|apiKey)\b/u);}
});
test("请求是单目标原VE，sourceRows按空行分段，三类上下文只name/description，图片声音不进文字消息",()=>{
  const p=project(),before=clone(p),t=target(p,"characters"),request=api.buildOriginalAssetDescriptionRequest(p,t.kind,t),content=JSON.parse(request.content);
  assert.equal(request.mode,"original-asset-description-v1");assert.equal(request.maxOutputTokens,8192);assert.match(request.system,/你是短剧资产描述编辑/);assert.match(request.system,/只优化 refinementTarget 指定的一项 description/);
  assert.deepEqual(content.refinementTarget,{kind:"characters",name:"林夏",description:t.description});assert.deepEqual(content.sourceRows,[{id:1,text:"林夏拿出手机。"},{id:2,text:"陈舟走进客厅。"}]);
  assert.deepEqual(content.existingAssets.characters,[{name:"林夏",description:p.characters[0].description},{name:"陈舟",description:p.characters[1].description}]);assert.doesNotMatch(request.content,/voiceDescription|referenceImages|imageUrl|identityLocked|\/final\.png/);
  assert.deepEqual(request.outputContract,{kind:"asset-description",assetKind:"characters",assetName:"林夏",visualStyle:p.visualStyle});request.outputContract.visualStyle.presetId="changed";assert.deepEqual(p,before);
});
test("全部素材类型和原风格system/content逐字对照VE，未换模型或加私有sentinel",{skip:!available},()=>{
  for(const presetId of["modern-realistic","anime-3d","fantasy-2-5d","republic-film","period-realistic","xianxia","kids-animation","romance-anime","japanese-anime","chinese-mystery","daily-vlog","crime-film","western-city","chibi","american-comic","custom"])
    for(const kind of["characters","scenes","props"]){const p=project({visualStyle:{presetId,customPrompt:"  保留墨线\n用户风格  "}}),t=target(p,kind),expected=original.buildAssetDescriptionPrompt(p,kind,t),actual=api.buildOriginalAssetDescriptionRequest(p,kind,t);assert.equal(actual.system,expected.system);assert.equal(actual.content,expected.content);}
});
test("原ct→jE→pl单次解析保留原描述，trim输出且不改输入",{skip:!available},()=>{
  for(const kind of["characters","scenes","props"]){const p=project(),before=clone(p),t=target(p,kind),raw=`结果\n\`\`\`json\n${JSON.stringify(reply(kind,t.name,"  一套完整的静态外观  "))}\n\`\`\``;assert.deepEqual(api.decodeOriginalAssetDescriptionResponse(p,t,raw),clone(originalDecode(p,t,raw)));assert.deepEqual(p,before);}
});
test("原jE精确同名/三类数组长度/非空/原长2000边界，与原函数同输入同错误",{skip:!available},()=>{
  const p=project(),t=target(p,"props"),valid=reply(t.kind,t.name,"改好描述");
  const cases=[null,[],{}, {...valid,characters:[{name:"多余角色",description:"不能新建"}]},{...valid,props:[]},{...valid,props:[...valid.props,...valid.props]},reply(t.kind,"手机 ","改好描述"),reply(t.kind,t.name," "),reply(t.kind,t.name,12),reply(t.kind,t.name,"x".repeat(2001)),reply(t.kind,t.name," "+"x".repeat(1999)+" "),reply(t.kind,t.name,"x".repeat(2000))];
  for(const value of cases)assert.deepEqual(result(()=>engine.parseAssetDescriptionValue(value,t.kind,t.name)),result(()=>original.parseAssetDescriptionValue(value,t.kind,t.name)));
});
test("原prompt要求only字段，实际jE不拒未知字段；不伪造额外清理规则",{skip:!available},()=>{
  const p=project(),t=target(p,"props"),value={...reply(t.kind,t.name,"新的手机外形"),extra:"额外字段被原parser忽略"};value.props[0].voiceDescription="原parser不会应用它";
  assert.deepEqual(result(()=>api.decodeOriginalAssetDescriptionResponse(p,t,JSON.stringify(value))),result(()=>originalDecode(p,t,JSON.stringify(value))));assert.equal(api.decodeOriginalAssetDescriptionResponse(p,t,JSON.stringify(value)).description,"新的手机外形");assert.equal(p.props[0].voiceDescription,"原固定声线");
});
test("原modern pl只按对应类别验证人物细节、空场景格式和白底道具，不套gl或自行补字",{skip:!available},()=>{
  const p=project({visualStyle:{presetId:"modern-realistic"}}),descriptions={characters:["年轻女性","自然站姿的年轻女性，脸型清晰，眉眼有辨识度，黑色短发梳理自然，穿蓝色棉布衬衫和深灰长裤，搭配平底鞋。柔和均匀光线，自然肤质和真实衣料，清楚呈现五官与完整服饰。"],scenes:["无人客厅","视觉画面：(空镜头), (无人物)。宽敞客厅有沙发和木桌。画面中空无一人，只有静止的景物。"],props:["白色背景，黑色手机","主体完整的黑色手机，圆角矩形边框、细密金属轮廓，屏幕完好，白色背景，柔和均匀光线。"]};
  for(const kind of["characters","scenes","props"]){const t=target(p,kind);for(const description of descriptions[kind]){const raw=JSON.stringify(reply(kind,t.name,description));assert.deepEqual(result(()=>api.decodeOriginalAssetDescriptionResponse(p,t,raw)),result(()=>originalDecode(p,t,raw)));}assert.throws(()=>api.decodeOriginalAssetDescriptionResponse(p,t,JSON.stringify(reply(kind,t.name,descriptions[kind][0]))));}
  const animated=project();assert.doesNotThrow(()=>api.decodeOriginalAssetDescriptionResponse(animated,target(animated,"props"),JSON.stringify(reply("props","手机","短描述也按原非真人规则保留"))));
});
test("坏JSON保留原ct诊断，不本地补标点、不自动修正、不请求第二轮",{skip:!available},()=>{
  const p=project(),t=target(p,"props");for(const raw of["没有JSON",'{"props":[',JSON.stringify(reply("props","手机","包含}和\\\"转义文字"))])assert.deepEqual(result(()=>api.decodeOriginalAssetDescriptionResponse(p,t,raw)),result(()=>originalDecode(p,t,raw)));
});
