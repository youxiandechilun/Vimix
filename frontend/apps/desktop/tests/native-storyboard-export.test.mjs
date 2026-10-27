import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
import {makeStudioCalibrationFixture,calibrationReply} from "./fixtures/studio-calibration-cases.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const api=await server.ssrLoadModule("/src/creation/native-storyboard-export.ts");
const bridge=await server.ssrLoadModule("/src/creation/studio-original-calibration.ts");
const {emptyStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {parseScreenplay}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const {originalEditorFingerprint}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {originalAssetProject}=await server.ssrLoadModule("/src/creation/studio-original-assets.ts");
const {SCRIPT_STYLE_PRESETS}=await server.ssrLoadModule("/src/creation/visual-presets.ts");
const fixture=options=>makeStudioCalibrationFixture({emptyStudio,parseScreenplay,projectOriginalShots,originalEditorFingerprint},options);
const clone=value=>JSON.parse(JSON.stringify(value));
const reorder=value=>Array.isArray(value)?value.map(reorder):value&&typeof value==="object"?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reorder(item)])):value;

test("原Wv只导出四个顶层字段，native未知字段/手写全文/真实媒体完整保留",()=>{
  const document=fixture({manual:true}),before=clone(document),result=api.originalStoryboardJson(document,12,"我的分镜");
  assert.deepEqual(Object.keys(result.payload),["project","script","visualStyle","storyboards"]);
  assert.equal(result.payload.project,"我的分镜");assert.equal(result.payload.script,document.script);assert.equal(result.filename,"分镜-我的分镜-全文.json");
  assert.deepEqual(result.payload.storyboards,bridge.nativeCalibrationProject(document,12).storyboards);assert.deepEqual(result.payload.storyboards[0].nativeEvidence,{sourceOrder:[3,1,2],text:"未知原生字段逐字保留"});
  assert.equal(result.payload.storyboards[0].prompt,document.shots[0].prompt);assert.equal(result.payload.storyboards[0].imageUrl,"/controlled.png");assert.equal(result.payload.storyboards[0].videoTaskId,"real-upstream-video");
  assert.equal("sourceOriginalState"in result.payload,false);assert.equal("assets"in result.payload,false);assert.equal("schemaVersion"in result.payload,false);assert.deepEqual(document,before);
  result.payload.storyboards[0].nativeEvidence.text="修改导出副本";assert.equal(document.originalStoryboard.packed.shots[0].nativeEvidence.text,"未知原生字段逐字保留");
});

test("Wv按原非法文件字符替换'-'，剧集标签和全文默认相同规则",()=>{
  const document=fixture(),title='项目\\/:*?"<>|名字',label='第1/2集:雨夜';
  assert.equal(api.originalStoryboardJson(document,12,title,label).filename,"分镜-项目---------名字-第1-2集-雨夜.json");
});

test("Wv单独转原风格preset对象，TR冻结仍保留原Vimix字符串合同",async()=>{
  for(const style of ["电影写实","  自定义水墨\n每行留白  ",...SCRIPT_STYLE_PRESETS.filter(item=>item.key!=="custom").map(item=>item.value)]){
    const document=fixture();document.settings.visualStyle=style;
    const result=api.originalStoryboardJson(document,12,"风格");assert.deepEqual(result.payload.visualStyle,originalAssetProject(document,12).visualStyle);
    assert.equal(typeof result.payload.visualStyle,"object");const frozen=await bridge.freezeOriginalCalibrationRequest(document,12,7,"calibration_export_style");assert.equal(frozen.input.project.visualStyle,style);
  }
});

test("Wv拒绝没有native快照或仅改flat的稿，不把显示字段伪造成原镜头",()=>{
  const document=fixture();delete document.originalStoryboard;assert.throws(()=>api.originalStoryboardJson(document,12,"缺快照"),/原始分镜快照/);
  const changed=fixture();changed.shots[0].title="未同步原稿";assert.throws(()=>api.originalStoryboardJson(changed,12,"改稿"),/已变化/);
});

test("原PR保留invalid首轮原raw/validationError和二轮结果，无需当前稿继续匹配原sig",async()=>{
  const document=fixture(),first=await bridge.freezeOriginalCalibrationRequest(document,12,7,"calibration_export_first"),invalid="  非JSON首轮回复\n逐字保留  ";
  const second=await bridge.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_71",{request:first,priorResponse:invalid,parentTaskId:71});
  const before=clone(second);document.script="用户后来的另一份新稿";document.assets=[];document.shots=[];
  const result=await api.originalCalibrationRecord(second,calibrationReply(),12);assert.equal(result.filename,"全片校准记录.json");assert.deepEqual(Object.keys(result.payload),["projectId","attempts"]);assert.equal(result.payload.projectId,"12");
  assert.equal(result.payload.attempts.length,2);assert.equal(result.payload.attempts[0].content,invalid);assert.ok(result.payload.attempts[0].validationError);assert.equal(result.payload.attempts[1].content,calibrationReply());assert.equal(result.payload.attempts[1].validationError,undefined);assert.deepEqual(second,before);
});

test("PR首轮待修、两轮都失败仍能导出所有证据，不伪装成功或发第三轮",async()=>{
  const document=fixture(),first=await bridge.freezeOriginalCalibrationRequest(document,12,7,"calibration_export_failed"),raw="broken raw";
  const one=await api.originalCalibrationRecord(first,raw,12);assert.equal(one.payload.attempts.length,1);assert.equal(one.payload.attempts[0].content,raw);assert.ok(one.payload.attempts[0].validationError);
  const second=await bridge.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_71",{request:first,priorResponse:raw,parentTaskId:71});
  const two=await api.originalCalibrationRecord(second,"still broken",12);assert.equal(two.payload.attempts.length,2);assert.ok(two.payload.attempts.every(item=>item.validationError));
  await assert.rejects(api.originalCalibrationRecord(second,"still broken",13),/冻结请求/);
});

test("PR恢复MySQL JSON键重排时只读重放原消息，无需当前稿、模型或新预算",async()=>{
  const document=fixture(),first=await bridge.freezeOriginalCalibrationRequest(document,12,7,"calibration_export_reorder"),invalid="invalid first";
  const second=await bridge.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_71",{request:first,priorResponse:invalid,parentTaskId:71});
  const restored=reorder(second),before=clone(restored),result=await api.originalCalibrationRecord(restored,calibrationReply(),12);
  assert.equal(result.payload.attempts.length,2);assert.equal(result.payload.attempts[0].content,invalid);assert.equal(result.payload.attempts[1].content,calibrationReply());assert.deepEqual(restored,before);
  const bad=clone(restored);bad.content+="额外命令";await assert.rejects(api.originalCalibrationRecord(bad,calibrationReply(),12),/消息不属于/);
});
