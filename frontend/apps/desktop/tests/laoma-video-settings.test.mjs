import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import vm from "node:vm";
import { after, test } from "node:test";
import { createServer } from "vite";
const root=resolve(import.meta.dirname,"..");
const server=await createServer({root,configFile:false,appType:"custom",logLevel:"silent",resolve:{alias:{"@":resolve(root,"src")}},server:{middlewareMode:true,hmr:false},optimizeDeps:{noDiscovery:true}});
after(()=>server.close());
const current=await server.ssrLoadModule("/src/creation/laoma-video-settings.ts");
const kernel=await server.ssrLoadModule("/src/creation/laoma-kernel.js");
const fixture=JSON.parse(await readFile(new URL("fixtures/laoma-video-settings-original.json",import.meta.url),"utf8"));
assert.equal(fixture.sourceSha256,"188a9d2d3ac0ee2367e20b63e51b84c6c6d4a07d0c558c315b41e29bd8a510a0");
const context=vm.createContext({_1:kernel.normalizeVoiceReferences,d1:kernel.hasBeatBoundary});
vm.runInContext(fixture.slices.map(slice=>slice.source).join("\n")+"\nglobalThis.original={normalize:Kp,tail:Xp,defaults:vC};",context,{timeout:1000});
const clean=value=>JSON.parse(JSON.stringify(value));
test("视频默认设置与原vC逐字段一致",()=>assert.deepEqual(current.defaultVideoSettings(),clean(context.original.defaults)));
test("Kp所有枚举、边界和历史首尾帧恢复与原函数差分",()=>{
  const values=[null,[],{},false,{duration:null},{duration:0},{duration:31},{duration:1.5},{concurrency:100},{concurrency:0},{concurrency:51},
    {referenceMode:"first_last",carryTail:true},{referenceMode:"text",carryTail:true},
    {resolution:"480p",ratio:"3:4",referenceMode:"unknown",audio:1},
    {resolution:"1080P",ratio:"4:3",duration:30,sendOrder:"reverse",audio:false,watermark:true,voiceConsistency:true},
    {voiceReferences:[{characterId:"a",url:"https://media.example/api/uploads/a",name:"声音",durationSeconds:3}]}];
  for(const value of values)assert.deepEqual(current.normalizeVideoSettings(value),clean(context.original.normalize(value)),JSON.stringify(value));
});
const shot=(state="白天",characters=["林夏"],looks=[])=>({title:"镜头",sceneName:"咖啡店",visual:"动作",dialogue:"",prompt:"镜头",durationSeconds:5,
  timeline:[{startSeconds:0,endSeconds:5,action:"起身",shotSize:"中景",camera:"固定"}],structuredPrompt:{characters,characterLooks:looks,scenes:["咖啡店"],props:[],sceneState:state,performance:"",continuity:"",visualStyle:"",globalRules:"",voiceBindings:[]}});
test("Xp场景、角色造型、昼夜、时间跳转和状态域逐项对照原函数",()=>{
  const a=shot(),cases=[shot(),{...shot(),sceneName:" 咖啡店"},{...shot(),episodeId:"第二集"},shot("夜晚"),shot("次日清晨"),shot("换装后"),
    shot("白天",["@林夏"]),shot("白天",["张伟"]),shot("白天",["林夏"],[{character:"林夏",assetName:"红裙"}]),
    {...shot(),timeline:[{startSeconds:0,endSeconds:5,action:"起身",continuityState:{start:"门外",end:"门外",domain:"室外",changeAt:"none",evidence:"门外"}}]}];
  for(const next of cases)assert.equal(current.canUseOriginalTail(a,next),context.original.tail(a,next),JSON.stringify(next));
  assert.equal(current.canUseOriginalTail(undefined,a),context.original.tail(undefined,a));
});
test("当前参考选项只all/first/text，连续模式纠正发送顺序及纯文本模式",()=>{
  const text=current.setVideoReferenceMode({...current.defaultVideoSettings(),carryTail:true},"text");
  assert.equal(text.carryTail,false);
  const continuous=current.setVideoGenerationMethod({...text,sendOrder:"reverse"},true);
  assert.equal(continuous.sendOrder,"forward");assert.equal(continuous.referenceMode,"all");
  assert.equal(current.setVideoGenerationMethod({...continuous,concurrency:2},false).concurrency,50);
});
