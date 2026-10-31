import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const bridge=await server.ssrLoadModule("/src/creation/studio-original-description.ts"),pure=await server.ssrLoadModule("/src/creation/original-asset-description.ts");
const {originalAssetProject}=await server.ssrLoadModule("/src/creation/studio-original-assets.ts"),{emptyStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts"),{SCRIPT_STYLE_PRESETS}=await server.ssrLoadModule("/src/creation/visual-presets.ts");
const clone=value=>JSON.parse(JSON.stringify(value)),reverse=value=>Array.isArray(value)?value.map(reverse):value&&typeof value==="object"?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reverse(item)])):value;
function fixture(){const doc=emptyStudio();doc.script="林夏拿起手机。";doc.settings.visualStyle="国风3D动漫";doc.assets=[{id:"char",kind:"character",name:"林夏",description:"年轻女性，蓝色外套。",voiceDescription:"用户固定声线",identityId:"main",lookStage:"初始"},
  {id:"phone",kind:"prop",name:"手机",description:"黑色手机，屏幕完好。",identityLocked:true,assetId:11,imageUrl:"/already-final.png",referenceImages:["/ref.png"],referenceAssetIds:[12],imagePrompt:"用户生图提示词",layoutStyle:"多宫格",imageSource:"UPLOAD"},
  {id:"room",kind:"scene",name:"客厅",description:"旧木桌和沙发。"}];return doc;}
const raw=(description="  黑色手机，圆角边框、完整屏幕，白色背景。  ")=>JSON.stringify({characters:[],scenes:[],props:[{name:"手机",description}]});
const freeze=(doc=fixture())=>bridge.freezeOriginalDescriptionRequest(doc,8,3,"description_request_001","phone");
test("桥冻结选中目标及全部来源证据，逐风格调用原VE，模型不回退",()=>{
  for(const preset of SCRIPT_STYLE_PRESETS.filter(item=>item.key!=="custom")){const doc=fixture();doc.settings.visualStyle=preset.value;const before=clone(doc),request=freeze(doc),p=originalAssetProject(doc,8),expected=pure.buildOriginalAssetDescriptionRequest(p,"props",p.props[0]);assert.equal(request.system,expected.system);assert.equal(request.content,expected.content);assert.equal(request.modelId,"3");assert.equal(request.maxOutputTokens,8192);assert.deepEqual(request.input.target,{id:"phone",kind:"props",name:"手机",description:before.assets[1].description});doc.assets[1].description="后改";doc.settings.visualStyle="新风格";assert.deepEqual(request.sourceAssets,before.assets);assert.deepEqual(request.sourceSettings,before.settings);}
  const doc=fixture();doc.settings.visualStyle="  纸张墨线\n保留留白  ";assert.deepEqual(freeze(doc).input.project.visualStyle,{presetId:"custom",customPrompt:doc.settings.visualStyle});
});
test("admission绑定project/model/key/target及来源；拒改消息、contract、预算、伪第二轮",()=>{
  const request=freeze();bridge.validateFrozenOriginalDescriptionRequest(request,{projectId:8,modelId:3,requestKey:request.singleRequestKey,sourceScript:request.sourceScript,targetAssetId:"phone"});
  for(const expected of[{projectId:9},{modelId:4},{requestKey:"other_request"},{sourceScript:"新稿"},{targetAssetId:"room"}])assert.throws(()=>bridge.validateFrozenOriginalDescriptionRequest(request,expected));
  for(const mutate of[r=>{r.version=1.1;},r=>{r.mode="other";},r=>{r.system+="改";},r=>{r.content+=" ";},r=>{r.maxOutputTokens=4096;},r=>{r.outputContract.assetName="别名";},r=>{r.outputContract.assetKind="scenes";},r=>{r.outputContract.visualStyle.presetId="custom";},r=>{r.sourceAssets[1].imageUrl="/fake.png";},r=>{r.sourceScript+="新稿";},r=>{r.sourceSettings.visualStyle="新风格";},r=>{r.input.target.id="room";},r=>{r.input.target.name="手机 ";},r=>{r.input.target.description="新说明";},r=>{r.input.project.characters.reverse();r.input.project.characters.push(r.input.project.characters[0]);},r=>{r.attempt=2;},r=>{r.parentTaskId=123;},r=>{r.priorResponses=[];}]){const value=clone(request);mutate(value);assert.throws(()=>bridge.validateFrozenOriginalDescriptionRequest(value));}
  assert.doesNotThrow(()=>bridge.validateFrozenOriginalDescriptionRequest(reverse(request)));
});
test("冻结缺失、重复、空名称或无效模型目标不创建请求",()=>{
  assert.throws(()=>bridge.freezeOriginalDescriptionRequest(fixture(),8,3,"description_request_001","missing"));const duplicate=fixture();duplicate.assets.push(clone(duplicate.assets[1]));assert.throws(()=>freeze(duplicate));const blank=fixture();blank.assets[1].name="  ";assert.throws(()=>freeze(blank));assert.throws(()=>bridge.freezeOriginalDescriptionRequest(fixture(),8,0,"description_request_001","phone"));
});
test("成功只生成预览/建议，无隐式写入；应用只改目标description保留声线、媒体和锁",()=>{
  const doc=fixture(),before=clone(doc),request=freeze(doc),preview=bridge.decodeOriginalDescriptionResponse(request,raw());assert.deepEqual(preview,{description:"黑色手机，圆角边框、完整屏幕，白色背景。",original:before.assets[1].description,name:"手机"});assert.deepEqual(doc,before);
  const result=bridge.applyOriginalDescriptionResponse(doc,request,raw());assert.equal(result.updatedAssets,1);assert.equal(result.addedAssets,0);assert.deepEqual(result.warnings,[]);assert.deepEqual(result.assetDescription,{id:"phone",kind:"prop",name:"手机",description:preview.description});assert.deepEqual(result.assets[1],{...before.assets[1],description:preview.description});assert.deepEqual(result.assets[0],before.assets[0]);assert.deepEqual(result.assets[2],before.assets[2]);assert.deepEqual(doc,before);
});
test("用户可编辑原预览，应用trim且不二次pl，不自动改目标name/voice",()=>{
  const doc=fixture(),request=freeze(doc),result=bridge.applyOriginalDescriptionResponse(doc,request,raw(),"  用户改好描述  ");assert.equal(result.assets[1].description,"用户改好描述");assert.equal(result.assetDescription.description,"用户改好描述");assert.equal(result.assets[1].name,"手机");
  for(const text of[""," ","x".repeat(2001),12])assert.throws(()=>bridge.applyOriginalDescriptionResponse(doc,request,raw(),text));
  const unchanged=bridge.applyOriginalDescriptionResponse(doc,request,raw(),doc.assets[1].description);assert.equal(unchanged.updatedAssets,0);
});
test("目标名称/原description/type/id变化或删除拒绝，保留原raw和当前稿",()=>{
  const original=fixture(),request=freeze(original);for(const mutate of[d=>{d.assets[1].name="新名";},d=>{d.assets[1].description="用户后改";},d=>{d.assets[1].kind="scene";},d=>{d.assets[1].id="new-id";},d=>{d.assets.splice(1,1);},d=>{d.assets.push(clone(d.assets[1]));}]){const doc=clone(original);mutate(doc);const before=clone(doc);assert.throws(()=>bridge.applyOriginalDescriptionResponse(doc,request,raw()),/目标设定/);assert.deepEqual(doc,before);assert.equal(bridge.decodeOriginalDescriptionResponse(request,raw()).original,request.input.target.description);}
});
test("原rC/zC仅target CAS，后改剧本/风格/其它素材、上传/素材库/固定操作全部保留",()=>{
  const doc=fixture(),request=freeze(doc);doc.script="用户改了另一段剧本";doc.settings.visualStyle="后改纸雕";doc.settings.durationSeconds=30;Object.assign(doc.assets[1],{imageUrl:"/new-library.png",assetId:22,imageSource:"LIBRARY",referenceImages:["/new-ref.png"],referenceAssetIds:[23],voiceDescription:"后来固定的声线",identityLocked:true});doc.assets[0].description="后来改的人物";doc.assets.push({id:"later",kind:"prop",name:"用户后来新增",description:"新增说明"});const before=clone(doc),result=bridge.applyOriginalDescriptionResponse(doc,request,raw());assert.deepEqual(result.assets[1],{...before.assets[1],description:result.assetDescription.description});assert.deepEqual(result.assets[0],before.assets[0]);assert.deepEqual(result.assets[3],before.assets[3]);assert.deepEqual(doc,before);
});
test("坏回包、额外素材、错名和超长原描述拒绝不进入编辑预览",()=>{
  const doc=fixture(),before=clone(doc),request=freeze(doc);for(const value of['{"props":[',JSON.stringify({characters:[],scenes:[],props:[]}),JSON.stringify({characters:[{name:"别人",description:"新建"}],scenes:[],props:[{name:"手机",description:"新说明"}]}),raw("x".repeat(2001))]){assert.throws(()=>bridge.decodeOriginalDescriptionResponse(request,value));assert.throws(()=>bridge.applyOriginalDescriptionResponse(doc,request,value,"用户试图跳过坏回包"));assert.deepEqual(doc,before);}
});
test("MySQL递归字典键序变化可恢复而数组、名称和消息不重签",()=>{
  const doc=fixture();doc.assets.unshift({id:"second-character",kind:"character",name:"陈舟",description:"年轻男性，灰色外套。"});const request=freeze(doc),reordered=reverse(request),preview=bridge.decodeOriginalDescriptionResponse(reordered,raw());assert.equal(reordered.system,request.system);assert.equal(reordered.content,request.content);assert.equal(reordered.singleRequestKey,request.singleRequestKey);assert.equal(preview.description,bridge.decodeOriginalDescriptionResponse(request,raw()).description);assert.deepEqual(bridge.applyOriginalDescriptionResponse(doc,reordered,raw()),bridge.applyOriginalDescriptionResponse(doc,request,raw()));
  const changed=clone(reordered);changed.sourceAssets.reverse();assert.throws(()=>bridge.validateFrozenOriginalDescriptionRequest(changed));
});

test("带进度说明前缀的真实风格回包仍能取出对应描述，无须重新生成",()=>{
  const document=fixture(),request=freeze(document);
  const response=" 正在核对手机的剧本身份线索，并整理一套中性静态设定。"+raw("黑色手机，圆角边框，完整屏幕，清晰的静态产品视图。");
  const result=bridge.applyOriginalDescriptionResponse(document,request,response);
  assert.equal(result.assetDescription.name,"手机");assert.match(result.assetDescription.description,/圆角边框/);
  assert.equal(result.assets.find(a=>a.id==="phone").assetId,11);
  assert.equal(result.assets.find(a=>a.id==="phone").identityLocked,true);
});
