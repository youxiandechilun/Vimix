import assert from "node:assert/strict";
import { test } from "node:test";
import { readFile } from "node:fs/promises";
import { createHash } from "node:crypto";
import { resolve } from "node:path";
import vm from "node:vm";
import ts from "typescript";

const root=resolve(import.meta.dirname,".."),manifest=JSON.parse(await readFile(resolve(root,"electron/jianyingDraft.manifest.json"),"utf8"));
const fixture=await readFile(resolve(root,manifest.fixture)),original=fixture.toString("utf8"),ported=await readFile(resolve(root,manifest.port),"utf8");
const compiled=ts.transpileModule(ported,{compilerOptions:{target:ts.ScriptTarget.ES2023,module:ts.ModuleKind.ESNext}}).outputText;
const digest=value=>createHash("sha256").update(value).digest("hex"),plain=value=>JSON.parse(JSON.stringify(value));
const NOW=1_700_000_123_456;
function context(source) {
  let sequence=0;
  const sandbox={Date:{now:()=>NOW},crypto:{randomUUID:()=>`uuid-${++sequence}`}};
  vm.runInNewContext(source.replace(/^export\s+/gm,"")+"\nglobalThis.generated = buildJianyingDraft;",sandbox,{timeout:1000});
  return{generate:sandbox.generated,get calls(){return sequence;}};
}
function execute(source,name,clips,explicitUuid=true) {
  const loaded=context(source);let counter=0;
  try {return{value:plain(explicitUuid?loaded.generate(name,clips,()=>`explicit-${++counter}`):loaded.generate(name,clips)),uuidCalls:counter+loaded.calls};}
  catch(error) {return{error:error.message,uuidCalls:counter+loaded.calls};}
}
function same(name,clips,explicitUuid=true) {
  const left=execute(original,name,clips,explicitUuid),right=execute(compiled,name,clips,explicitUuid);assert.deepEqual(right,left);return right;
}

test("原发行文件、函数字节与纯端口来源精确绑定；仅增加参数类型，函数体不改写",()=>{
  assert.equal(fixture.length,manifest.source.bytes);assert.equal(digest(fixture),manifest.source.sha256);
  assert.equal(digest(fixture.subarray(manifest.binding.sourceUtf8Offset,manifest.binding.sourceUtf8Offset+manifest.binding.sourceBytes)),manifest.binding.sourceSha256);
  const parse=source=>ts.createSourceFile("original.mjs",source,ts.ScriptTarget.Latest,true,ts.ScriptKind.JS);
  const sourceAst=parse(original),portAst=ts.createSourceFile("ported.mts",ported,ts.ScriptTarget.Latest,true,ts.ScriptKind.TS);
  const body=ast=>ast.statements.find(item=>ts.isFunctionDeclaration(item)&&item.name?.text==="buildJianyingDraft").body.getText(ast);
  assert.equal(body(portAst),body(sourceAst));
  assert.equal(portAst.statements.filter(item=>ts.isImportDeclaration(item)).length,0);
  assert.deepEqual(manifest.runtimeChanges,[]);assert.equal(manifest.source.archiveDeclaredIntegrityVerified,true);
});

test("两镜草稿与原函数逐字段相等，视频按实际时长紧接，UUID与微秒时间码保持原顺序",()=>{
  const clips=[{name:"第一镜",path:"C:\\verified\\001.mp4",seconds:5.125,width:1080,height:1920},{name:"第二镜",path:"C:\\verified\\002.mp4",seconds:2.3333336,width:1920,height:1080}];
  const {value,uuidCalls}=same("原项目",clips),{draft,meta}=value;
  assert.equal(uuidCalls,6);assert.equal(draft.id,"explicit-5");assert.equal(draft.tracks[0].id,"explicit-6");
  assert.deepEqual(draft.materials.videos.map(video=>video.id),["explicit-1","explicit-3"]);
  assert.deepEqual(draft.tracks[0].segments.map(segment=>segment.id),["explicit-2","explicit-4"]);
  assert.deepEqual(draft.tracks[0].segments.map(segment=>segment.source_timerange),[{start:0,duration:5_125_000},{start:0,duration:2_333_334}]);
  assert.deepEqual(draft.tracks[0].segments.map(segment=>segment.target_timerange),[{start:0,duration:5_125_000},{start:5_125_000,duration:2_333_334}]);
  assert.equal(draft.duration,7_458_334);assert.equal(meta.tm_duration,draft.duration);assert.equal(meta.draft_id,draft.id);
  assert.equal(draft.create_time,Math.floor(NOW/1000));assert.equal(meta.tm_draft_create,draft.create_time*1_000_000);
});

test("横竖画布、默认宽高、帧率与版本保持原生成器，而非猜测剪映新版本协议",()=>{
  for(const clip of [{name:"默认",path:"/verified/a.mp4",seconds:1},{name:"竖屏",path:"/verified/b.mp4",seconds:6,width:1080,height:1920},
    {name:"零值走原默认",path:"/verified/c.mp4",seconds:.5,width:0,height:0}]) {
    const {value}=same("测试",[clip]);assert.equal(value.draft.version,360000);assert.equal(value.draft.new_version,"139.0.0");assert.equal(value.draft.fps,30);
    assert.deepEqual(value.draft.canvas_config,{width:clip.width||1920,height:clip.height||1080,ratio:"original"});
    assert.deepEqual(value.draft.platform,{app_id:3704,app_source:"lv",app_version:"5.9.0",os:"windows",os_version:""});
  }
});

test("原导出只保留成品原声一条视频轨，不从提示词或参考图制造首帧、字幕和配音",()=>{
  const clip={name:"成品",path:"/verified/final.mp4",seconds:3,width:1920,height:1080,prompt:"不提交模型",referenceImages:["/ref.png"],voiceDescription:"不重新配音"};
  const {value}=same("原项目",[clip]);assert.equal(value.draft.tracks.length,1);assert.equal(value.draft.tracks[0].type,"video");
  assert.equal(value.draft.materials.videos[0].has_audio,true);assert.equal(value.draft.config.video_mute,false);
  for(const name of ["audios","texts","stickers","effects","transitions","speeds"])assert.deepEqual(value.draft.materials[name],[]);
  const segment=value.draft.tracks[0].segments[0];assert.equal(segment.speed,1);assert.equal(segment.volume,1);assert.equal(segment.visible,true);
});

test("无完成视频、云地址、空路径和非法实际时长与原函数产生相同拒绝；不降级为占位媒体",()=>{
  const invalid=[[],[{name:"空路径",path:"",seconds:5}],[{name:"云路径",path:"https://upstream.invalid/video.mp4",seconds:5}],
    [{name:"大写云路径",path:"HTTP://upstream.invalid/video.mp4",seconds:5}],...[0,-1,NaN,Infinity].map(seconds=>[{name:"坏时长",path:"/verified/a.mp4",seconds}])];
  for(const clips of invalid) {const result=same("原项目",clips);assert.match(result.error,/没有已完成的视频可导出|视频路径或实际时长无效/);}
});

test("标题、路径和首个素材尺寸原样进入草稿，生成过程不改写输入或访问文件",()=>{
  const clips=[{name:"人物 / 台词：你好 😀",path:"C:\\verified\\名字 有空格.mp4",seconds:2.75,width:720,height:1280}],before=plain(clips);
  const {value}=same("项目:保留原名",clips);assert.deepEqual(clips,before);assert.equal(value.draft.name,"项目:保留原名");
  assert.equal(value.draft.materials.videos[0].path,clips[0].path);assert.equal(value.draft.materials.videos[0].material_name,clips[0].name);
  assert.equal(value.meta.draft_fold_path,"");assert.equal(value.meta.draft_root_path,"");assert.equal(value.meta.draft_json_file,"draft_content.json");
});

test("默认UUID来自注入的crypto；小数微秒舍入与原函数一致，无额外时长补正",()=>{
  const result=same("原项目",[{name:"微秒",path:"/verified/a.mp4",seconds:.00000149},{name:"进位",path:"/verified/b.mp4",seconds:.00000151}],false);
  assert.equal(result.uuidCalls,6);assert.equal(result.value.draft.id,"uuid-5");assert.deepEqual(result.value.draft.materials.videos.map(video=>video.duration),[1,2]);
});

test("批量输入与原函数差分，数组顺序不受文件名排序或镜头补齐改变",()=>{
  for(let count=1;count<=30;count++) {
    const clips=Array.from({length:count},(_,index)=>({name:`原第${count-index}镜`,path:`/verified/${String(count-index).padStart(3,"0")}.mp4`,seconds:(index+1)*.5123456,width:720+index,height:1280}));
    const {value}=same("顺序",clips);assert.deepEqual(value.draft.materials.videos.map(video=>video.material_name),clips.map(clip=>clip.name));
    assert.equal(value.draft.duration,clips.reduce((sum,clip)=>sum+Math.round(clip.seconds*1e6),0));
  }
});
