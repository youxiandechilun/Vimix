import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {assertStudioVideoReferences}=await server.ssrLoadModule('/src/creation/studio-video-references.ts');
const {studioVideoInput}=await server.ssrLoadModule('/src/creation/studio-video-input.ts');
const clone=value=>JSON.parse(JSON.stringify(value));
function fixture(mode='all'){
 const shot={id:'shot-1',order:1,title:'收起手机',sceneName:'书店',characters:['林夏'],characterLooks:{林夏:'林夏雨衣'},durationSeconds:6,
  visual:'林夏收起手机。',dialogue:'',transition:'rebuild',startState:'拿着手机',endState:'手机收好',timeline:[],sourceBeatIds:[]};
 const asset=(id,kind,name,assetId)=>({id,kind,name,description:name,assetId,imageUrl:`/${id}.png`,imageSource:'GENERATED'});
 return{schemaVersion:1,script:'林夏收起手机。',beats:[],shots:[shot],assets:[asset('c1','character','林夏',11),
  {...asset('c2','character','林夏雨衣',12),identityId:'c1',lookStage:'雨衣'},asset('s1','scene','书店',13),asset('p1','prop','手机',14),
  {id:'unused',kind:'prop',name:'雨伞',description:'无关物品'}],settings:{visualStyle:'写实',durationSeconds:15,aspectRatio:'9:16',video:{referenceMode:mode}}};
}

test('多参新链检查当前造型、场景和物品成品，忽略未引用设定且不修改输入',()=>{
 const document=fixture(),before=clone(document);assert.doesNotThrow(()=>assertStudioVideoReferences(document,document.shots));
 assert.deepEqual(studioVideoInput(document,document.shots[0]).referenceAssetIds,[12,13,14]);assert.deepEqual(document,before);
});

test('参考URL、主参考和未采用的旧assetId都不能冒充成品图，错误指出具体缺图对象',()=>{
 for(const mutate of [asset=>{delete asset.assetId;},asset=>{delete asset.imageUrl;},asset=>{delete asset.imageSource;},asset=>{asset.assetId=0;}]){
  const document=fixture();mutate(document.assets[1]);
  document.assets[1].mainReferenceAssetId=99;document.assets[1].mainReferenceImageUrl='/reference.png';
  assert.throws(()=>assertStudioVideoReferences(document,document.shots),/人物造型“林夏雨衣”/);
 }
 const document=fixture();delete document.assets[2].assetId;delete document.assets[3].assetId;
 assert.throws(()=>assertStudioVideoReferences(document,document.shots),/场景“书店”、物品“手机”/);
});

test('只检查本次选择镜头并尊重排除、手动关联及共享成品图',()=>{
 const document=fixture();document.shots.push({...clone(document.shots[0]),id:'shot-2',order:2,title:'其他镜头',linkedAssetIds:['unused']});
 assert.doesNotThrow(()=>assertStudioVideoReferences(document,[document.shots[0]]));
 assert.throws(()=>assertStudioVideoReferences(document,[document.shots[1]]),/物品“雨伞”/);
 document.shots[1].excludedAssetIds=['unused'];assert.doesNotThrow(()=>assertStudioVideoReferences(document,[document.shots[1]]));
 document.assets[2].assetId=12;assert.doesNotThrow(()=>assertStudioVideoReferences(document,[document.shots[0]]));
});

test('明确文本和首帧模式保持其原输入合同，all模式不把没有任何关联图的镜头悄悄降成文本',()=>{
 for(const mode of ['text','first']){const document=fixture(mode);document.assets=[];assert.doesNotThrow(()=>assertStudioVideoReferences(document,document.shots));}
 const document=fixture();document.assets=[];document.shots[0].characterLooks={};
 assert.throws(()=>assertStudioVideoReferences(document,document.shots),/尚未关联人物、场景或物品设定图/);
});
