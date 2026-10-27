import { buildOriginalAssetRequest,decodeOriginalAssetResponse,type OriginalAssetRequest,type OriginalAssetProject } from "./original-asset-extraction";
import { SCRIPT_STYLE_PRESETS } from "./visual-presets";
import { sameOriginalSnapshot } from "./studio-original-director";
import { parseScreenplay } from "./algorithms";
import { readStudio,type StudioDocument } from "./studio-document";
import type { CreationAsset } from "./types";
export interface FrozenOriginalAssetsRequest extends OriginalAssetRequest {
  modelId:string;singleRequestKey:string;sourceScript:string;
  sourceAssets:StudioDocument["assets"];sourceSettings:StudioDocument["settings"];
  input:{project:OriginalAssetProject};
}
const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
function project(document:Pick<StudioDocument,"script"|"assets"|"settings">,projectId:number):OriginalAssetProject {
  const preset=SCRIPT_STYLE_PRESETS.find(style=>style.value===document.settings.visualStyle&&style.key!=="custom");
  const assets=(kind:CreationAsset["kind"])=>document.assets.filter(asset=>asset.kind===kind).map(asset=>clone(asset));
  return {id:String(projectId),scriptText:document.script,visualStyle:{presetId:preset?.key??"custom",customPrompt:preset?"":document.settings.visualStyle},
    characters:assets("character"),scenes:assets("scene"),props:assets("prop")};
}
export { project as originalAssetProject };
export function creationAssetsFromOriginal(project:OriginalAssetProject):CreationAsset[] {
  const assets:CreationAsset[]=[];
  for(const [kind,list] of [["character",project.characters],["scene",project.scenes],["prop",project.props]] as const)
    for(const asset of list)assets.push({...asset,kind} as CreationAsset);
  return assets;
}
export function freezeOriginalAssetsRequest(document:StudioDocument,projectId:number,modelId:number,key:string,modelKey=""):FrozenOriginalAssetsRequest {
  const source=clone(document),input={project:project(source,projectId)},request=buildOriginalAssetRequest(input.project,modelKey);
  return {...request,modelId:String(modelId),singleRequestKey:key,sourceScript:source.script,sourceAssets:source.assets,sourceSettings:source.settings,input};
}
export function validateFrozenOriginalAssetsRequest(value:unknown,expected:{projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string}={}):asserts value is FrozenOriginalAssetsRequest {
  const request=value as FrozenOriginalAssetsRequest;
  if(!request||request.version!==1||!["asset-extraction-fast","asset-extraction-single"].includes(request.mode)
    ||typeof request.modelId!=="string"||typeof request.modelKey!=="string"||typeof request.singleRequestKey!=="string"
    ||!request.singleRequestKey.match(/^[A-Za-z0-9_-]{8,64}$/)||typeof request.sourceScript!=="string"
    ||!Array.isArray(request.sourceAssets)||!request.sourceSettings||!request.input?.project
    ||expected.projectId!==undefined&&request.input.project.id!==String(expected.projectId)
    ||expected.modelId!==undefined&&request.modelId!==String(expected.modelId)
    ||expected.requestKey!==undefined&&request.singleRequestKey!==expected.requestKey
    ||expected.sourceScript!==undefined&&request.sourceScript!==expected.sourceScript)throw Error("原素材识别请求记录无效，未提交新任务");
  const id=Number(request.input.project.id);
  if(!Number.isSafeInteger(id)||id<1||!sameOriginalSnapshot(request.input.project,project({script:request.sourceScript,assets:request.sourceAssets,settings:request.sourceSettings},id)))
    throw Error("原素材识别输入与冻结资料不一致");
  const original=buildOriginalAssetRequest(request.input.project,request.modelKey);
  if(original.mode!==request.mode||original.system!==request.system||original.content!==request.content||original.maxOutputTokens!==request.maxOutputTokens)
    throw Error("原素材识别消息已改变，原请求保留");
}
export function applyOriginalAssetsResponse(document:StudioDocument,request:FrozenOriginalAssetsRequest,raw:string) {
  const signature=clone(document);validateFrozenOriginalAssetsRequest(request);
  if(document.script!==request.sourceScript||document.settings.visualStyle!==request.sourceSettings.visualStyle)
    throw Error("剧本或画面风格已变化，原识别回复已保留");
  const result=decodeOriginalAssetResponse(clone(request.input.project),raw,{mergeProject:project(document,Number(request.input.project.id))}),assets=creationAssetsFromOriginal(result.project);
  const beats=parseScreenplay(document.script).beats;
  readStudio({...signature,assets,beats,analysedScript:request.sourceScript});
  const pending=result.pendingLooks.map(({item,reason})=>`“${item.name}”：${reason}`);
  const existing=new Map(document.assets.map(asset=>[asset.id,asset]));
  return {assets,beats,warnings:[...result.warnings,...pending],addedAssets:assets.filter(asset=>!existing.has(asset.id)).length,
    updatedAssets:assets.filter(asset=>existing.has(asset.id)&&!sameOriginalSnapshot(asset,existing.get(asset.id))).length};
}
