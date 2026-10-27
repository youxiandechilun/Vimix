import {buildOriginalAssetDescriptionRequest,decodeOriginalAssetDescriptionResponse,type OriginalAssetDescriptionRequest,type OriginalDescriptionTarget,type OriginalDescriptionKind} from "./original-asset-description";
import type {OriginalAssetProject} from "./original-asset-extraction";
import {originalAssetProject} from "./studio-original-assets";
import {sameOriginalSnapshot} from "./studio-original-director";
import {readStudio,type StudioDocument} from "./studio-document";
import type {CreationAsset,CreationAssetKind} from "./types";
export interface FrozenOriginalDescriptionRequest extends OriginalAssetDescriptionRequest {
  modelId:string;singleRequestKey:string;sourceScript:string;
  sourceAssets:StudioDocument["assets"];sourceSettings:StudioDocument["settings"];
  input:{project:OriginalAssetProject;target:OriginalDescriptionTarget};
}
const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
const plural:Record<CreationAssetKind,OriginalDescriptionKind>={character:"characters",scene:"scenes",prop:"props"};
const singular:Record<OriginalDescriptionKind,CreationAssetKind>={characters:"character",scenes:"scene",props:"prop"};
const object=(value:unknown):value is Record<string,unknown>=>!!value&&typeof value==="object"&&!Array.isArray(value);
type Expected={projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string;targetAssetId?:string};
export function freezeOriginalDescriptionRequest(document:StudioDocument,projectId:number,modelId:number,key:string,targetAssetId:string,_modelKey=""):FrozenOriginalDescriptionRequest {
  const source=clone(document),matches=source.assets.filter(asset=>asset.id===targetAssetId),asset=matches[0];
  if(matches.length!==1||!asset||!plural[asset.kind]||!asset.name.trim())throw Error("请选择唯一且有名称的目标设定，未提交优化请求");
  const project=originalAssetProject(source,projectId),target:OriginalDescriptionTarget={id:asset.id,kind:plural[asset.kind],name:asset.name,description:asset.description};
  const request:FrozenOriginalDescriptionRequest={...buildOriginalAssetDescriptionRequest(project,target.kind,target),modelId:String(modelId),singleRequestKey:key,
    sourceScript:source.script,sourceAssets:source.assets,sourceSettings:source.settings,input:{project,target}};
  validateFrozenOriginalDescriptionRequest(request,{projectId,modelId,requestKey:key,targetAssetId});return request;
}
/** Verify frozen evidence/messages. Live editing has a different, target-only CAS below. */
export function validateFrozenOriginalDescriptionRequest(value:unknown,expected:Expected={}):asserts value is FrozenOriginalDescriptionRequest {
  const request=value as FrozenOriginalDescriptionRequest,target=request?.input?.target,project=request?.input?.project;
  if(!object(request)||request.version!==1||request.mode!=="original-asset-description-v1"||"parentTaskId"in request||"priorResponses"in request||"attempt"in request
    ||typeof request.modelId!=="string"||!/^\d+$/.test(request.modelId)||!Number.isSafeInteger(Number(request.modelId))||Number(request.modelId)<1
    ||typeof request.singleRequestKey!=="string"||!/^[A-Za-z0-9_-]{8,64}$/.test(request.singleRequestKey)
    ||typeof request.sourceScript!=="string"||!Array.isArray(request.sourceAssets)||!object(request.sourceSettings)||!object(project)||!object(target)
    ||typeof target.id!=="string"||!target.id||typeof target.kind!=="string"||!Object.hasOwn(singular,target.kind)||typeof target.name!=="string"||!target.name.trim()||typeof target.description!=="string"
    ||expected.projectId!==undefined&&project.id!==String(expected.projectId)||expected.modelId!==undefined&&request.modelId!==String(expected.modelId)
    ||expected.requestKey!==undefined&&request.singleRequestKey!==expected.requestKey||expected.sourceScript!==undefined&&request.sourceScript!==expected.sourceScript
    ||expected.targetAssetId!==undefined&&target.id!==expected.targetAssetId)throw Error("原描述优化请求记录无效，未提交新任务");
  const projectId=Number(project.id);
  if(!Number.isSafeInteger(projectId)||projectId<1||!sameOriginalSnapshot(project,originalAssetProject({script:request.sourceScript,assets:request.sourceAssets,settings:request.sourceSettings},projectId)))
    throw Error("原描述优化资料与冻结输入不一致");
  const matches=request.sourceAssets.filter(asset=>asset.id===target.id),asset=matches[0];
  if(matches.length!==1||!asset||plural[asset.kind]!==target.kind||asset.name!==target.name||asset.description!==target.description)
    throw Error("原描述优化目标与冻结设定不一致");
  const original=buildOriginalAssetDescriptionRequest(project,target.kind,target);
  if(request.system!==original.system||request.content!==original.content||request.maxOutputTokens!==original.maxOutputTokens||!sameOriginalSnapshot(request.outputContract,original.outputContract))
    throw Error("原描述优化消息已改变，原请求保留");
}
/** rC keeps a preview even if unrelated project fields changed; no live project mutation occurs. */
export function decodeOriginalDescriptionResponse(request:FrozenOriginalDescriptionRequest,raw:string) {
  validateFrozenOriginalDescriptionRequest(request);
  return decodeOriginalAssetDescriptionResponse(request.input.project,request.input.target,raw);
}
/** Match zC's project/asset identity and original name/description before applying edited preview.
 * The caller already selects the project from the frozen task route. Voice, media, locks and all
 * other assets are copied from the current document. There is no original global script/style lock.
 */
export function applyOriginalDescriptionResponse(document:StudioDocument,request:FrozenOriginalDescriptionRequest,raw:string,editedDescription?:string) {
  const preview=decodeOriginalDescriptionResponse(request,raw),target=request.input.target;
  const matches=document.assets.filter(asset=>asset.id===target.id),current=matches[0];
  if(matches.length!==1||!current||current.kind!==singular[target.kind]||current.name!==target.name||current.description!==target.description)
    throw Error("目标设定的名称、描述或类型已变化，原优化结果保留");
  const text=editedDescription??preview.description;
  if(typeof text!=="string"||!text.trim()||text.length>2000)throw Error("优化后的描述不能为空或超过2000字符");
  const description=text.trim(),assetDescription={id:target.id,kind:current.kind,name:target.name,description};
  const assets:CreationAsset[]=document.assets.map(asset=>asset.id===target.id?{...asset,description}:asset);
  readStudio({...document,assets});
  return{assets,beats:document.beats,assetDescription,warnings:[] as string[],addedAssets:0,updatedAssets:description===current.description?0:1};
}
