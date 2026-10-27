import { buildOriginalAssetCoverageRequest,decodeOriginalAssetCoverageResponse,type OriginalAssetCoverageRequest } from "./original-asset-coverage";
import { originalAssetProject,creationAssetsFromOriginal } from "./studio-original-assets";
import type { OriginalAssetProject } from "./original-asset-extraction";
import { sameOriginalSnapshot } from "./studio-original-director";
import { parseScreenplay } from "./algorithms";
import { readStudio,type StudioDocument } from "./studio-document";
export interface FrozenOriginalCoverageRequest extends OriginalAssetCoverageRequest {
  modelId:string;singleRequestKey:string;sourceScript:string;sourceAssets:StudioDocument["assets"];sourceSettings:StudioDocument["settings"];
  input:{project:OriginalAssetProject};
}
const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
export function freezeOriginalCoverageRequest(document:StudioDocument,projectId:number,modelId:number,key:string):FrozenOriginalCoverageRequest {
  const source=clone(document),input={project:originalAssetProject(source,projectId)};
  return {...buildOriginalAssetCoverageRequest(input.project),modelId:String(modelId),singleRequestKey:key,
    sourceScript:source.script,sourceAssets:source.assets,sourceSettings:source.settings,input};
}
export function validateFrozenOriginalCoverageRequest(value:unknown,expected:{projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string}={}):asserts value is FrozenOriginalCoverageRequest {
  const request=value as FrozenOriginalCoverageRequest;
  if(!request||request.version!==1||request.outputContract?.kind!=="asset-coverage"||typeof request.modelId!=="string"
    ||typeof request.singleRequestKey!=="string"||!request.singleRequestKey.match(/^[A-Za-z0-9_-]{8,64}$/)
    ||typeof request.sourceScript!=="string"||!Array.isArray(request.sourceAssets)||!request.sourceSettings||!request.input?.project
    ||expected.projectId!==undefined&&request.input.project.id!==String(expected.projectId)
    ||expected.modelId!==undefined&&request.modelId!==String(expected.modelId)
    ||expected.requestKey!==undefined&&request.singleRequestKey!==expected.requestKey
    ||expected.sourceScript!==undefined&&request.sourceScript!==expected.sourceScript)throw Error("原素材完整性请求记录无效，未提交新任务");
  const id=Number(request.input.project.id);
  if(!Number.isSafeInteger(id)||id<1||!sameOriginalSnapshot(request.input.project,originalAssetProject({script:request.sourceScript,assets:request.sourceAssets,settings:request.sourceSettings},id)))throw Error("原素材校对资料与冻结输入不一致");
  const original=buildOriginalAssetCoverageRequest(request.input.project);
  if(original.system!==request.system||original.content!==request.content||original.maxOutputTokens!==request.maxOutputTokens||!sameOriginalSnapshot(original.outputContract,request.outputContract))
    throw Error("原素材校对消息已改变，原记录保留");
}
export function applyOriginalCoverageResponse(document:StudioDocument,request:FrozenOriginalCoverageRequest,raw:string) {
  validateFrozenOriginalCoverageRequest(request);
  if(document.script!==request.sourceScript)throw Error("剧本已改变，原素材校对结果保留");
  const result=decodeOriginalAssetCoverageResponse(clone(request.input.project),raw,{mergeProject:originalAssetProject(document,Number(request.input.project.id))});
  const assets=creationAssetsFromOriginal(result.project),beats=parseScreenplay(document.script).beats,existing=new Map(document.assets.map(asset=>[asset.id,asset]));
  readStudio({...document,assets,beats,analysedScript:request.sourceScript});
  return {assets,beats,warnings:result.skipped,addedAssets:assets.filter(asset=>!existing.has(asset.id)).length,
    updatedAssets:assets.filter(asset=>existing.has(asset.id)&&!sameOriginalSnapshot(asset,existing.get(asset.id))).length};
}
