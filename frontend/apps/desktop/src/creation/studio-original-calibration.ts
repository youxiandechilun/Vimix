import { buildOriginalStoryboardCalibrationRequest, validateOriginalStoryboardCalibrationRequest,
  decodeOriginalStoryboardCalibrationResponse, mergeOriginalStoryboardCalibrationResult,
  type CalibrationProject, type CalibrationResult, type OriginalStoryboardCalibrationRequest,
  type OriginalStoryboardCalibrationScope } from "./original-storyboard-calibration";
import { calibrationInputSignature, calibrationShotSignature } from "./original-storyboard-calibration-engine.js";
import type { LaomaPersistedShot } from "./laoma-kernel.js";
import { specialTemplateId } from "./laoma-inference-settings";
import { originalEditorFingerprint, originalProjectionCurrent, validateOriginalStoryboardState,
  type OriginalStoryboardState } from "./original-storyboard-state";
import { projectOriginalShots, sameOriginalSnapshot } from "./studio-original-director";
import type { StudioDocument } from "./studio-document";
import type { CreationShot } from "./types";

const clone = <T>(value:T):T => JSON.parse(JSON.stringify(value)) as T;
const record = (value:unknown):value is Record<string,unknown> => !!value && typeof value === "object" && !Array.isArray(value);
const validKey = (value:unknown):value is string => typeof value === "string" && /^[A-Za-z0-9_-]{8,64}$/.test(value);
type Expected = {projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string;parentTaskId?:number};

export interface FrozenOriginalCalibrationRequest extends OriginalStoryboardCalibrationRequest {
  modelId:string; singleRequestKey:string; template:string; parentTaskId?:number;
  sourceScript:string; sourceAssets:StudioDocument["assets"]; sourceSettings:StudioDocument["settings"];
  sourceShots:CreationShot[]; sourceOriginalState:OriginalStoryboardState;
}
export interface OriginalCalibrationContinuation {
  request:FrozenOriginalCalibrationRequest; priorResponse:string; parentTaskId:number;
}

/** Native snapshots are the only semantic source. Display records contribute
 * their actual image URL, never a guessed timeline or a candidate-as-task ID.
 * Unlike RR/MR this TR mapping does not globally reject manual full prompts. */
export function nativeCalibrationProject(document:StudioDocument,projectId:number):CalibrationProject {
  const state=document.originalStoryboard;
  if(!state)throw Error("缺少原始分镜快照，未从显示镜头重建校准内容");
  validateOriginalStoryboardState(state);
  if(!originalProjectionCurrent(document))throw Error("剧本或显示分镜已变化，原始分镜快照保留");
  const definitions=(kind:"character"|"scene"|"prop")=>document.assets.filter(asset=>asset.kind===kind).map(asset=>clone(asset));
  return {id:String(projectId),scriptText:document.script,visualStyle:document.settings.visualStyle,
    characters:definitions("character"),scenes:definitions("scene"),props:definitions("prop"),
    storyboards:(state.currentShots??state.packed.shots).map((raw,index)=>{
      const shot=clone(raw) as LaomaPersistedShot, editor=document.shots[index]!;
      shot.id=state.shotIds[index]!;
      if(editor.imageUrl!==undefined)shot.imageUrl=editor.imageUrl;
      return shot;
    })};
}

/** LC Q/te, main:35694–35728. Fast review routing requires an actually available
 * model; callers may supply that selected ID rather than invent availability. */
export function originalCalibrationScope(document:StudioDocument,modelId:number|string,
  selected:Pick<OriginalStoryboardCalibrationScope,"episodeId"|"stateReviewModelId">={}):OriginalStoryboardCalibrationScope {
  const inference=document.settings.inference,state=document.originalStoryboard;
  if(!state)throw Error("缺少原始分镜快照");
  const template=inference?.template??state.template,U=inference?.preferredDuration??state.packed.durationSeconds;
  const directorSettings={duration:U===30?30:15,timingMode:inference?.timingMode??"fixed",density:inference?.density??"compact"};
  const duration=template==="智能导演分镜"||specialTemplateId(template)?directorSettings.duration
    :["短剧专用","短剧15秒分镜专用"].includes(template)?15:U;
  return {modelId:String(modelId),duration,template,stateReviewModelId:selected.stateReviewModelId??String(modelId),
    ...(selected.episodeId!==undefined?{episodeId:selected.episodeId}:{}),directorSettings};
}
function signatures(project:CalibrationProject,scope:OriginalStoryboardCalibrationScope) {
  return {inputSignature:calibrationInputSignature(project,scope.episodeId,scope.modelId,scope.duration,scope.template,scope.stateReviewModelId,scope.directorSettings),
    shotsSignature:calibrationShotSignature(project.storyboards)};
}
function signatureEqual(left:string,right:string):boolean {
  try{return sameOriginalSnapshot(JSON.parse(left),JSON.parse(right));}catch{return false;}
}
/** MySQL JSON transports may reorder dictionary keys while the retained ys/Od
 * strings still contain the exact original order. Restore that order only after
 * verifying every non-media value and array position. Never re-sign a message,
 * change a request key, or rebuild native semantics from a flat editor. */
function orderedNative(shots:LaomaPersistedShot[],signature:string):LaomaPersistedShot[] {
  const frozen=JSON.parse(signature) as LaomaPersistedShot[];
  const withoutMedia=shots.map(({imageUrl:_image,videoTaskId:_video,...shot})=>shot);
  if(!Array.isArray(frozen)||!sameOriginalSnapshot(withoutMedia,frozen))throw Error("校准冻结镜头已改变，原记录保留");
  return frozen.map((shot,index)=>({...clone(shot),
    ...(shots[index]!.imageUrl!==undefined?{imageUrl:shots[index]!.imageUrl}:{}),
    ...(shots[index]!.videoTaskId!==undefined?{videoTaskId:shots[index]!.videoTaskId}:{})}));
}
function orderedScope(scope:OriginalStoryboardCalibrationScope,signature:string):OriginalStoryboardCalibrationScope {
  if(scope.template!=="智能导演分镜")return clone(scope);
  const original=JSON.parse(signature) as {directorSettings?:unknown};
  if(!sameOriginalSnapshot(original.directorSettings,scope.directorSettings))throw Error("校准导演设置已变化");
  return{...clone(scope),directorSettings:clone(original.directorSettings)};
}
function pureRequest(request:FrozenOriginalCalibrationRequest):FrozenOriginalCalibrationRequest {
  const restored=clone(request);
  restored.input.project.storyboards=orderedNative(restored.input.project.storyboards,request.shotsSignature);
  restored.input.scope=orderedScope(restored.input.scope,request.inputSignature);
  return restored;
}
function currentInput(document:StudioDocument,request:FrozenOriginalCalibrationRequest) {
  return {project:nativeCalibrationProject(document,Number(request.input.project.id)),
    scope:originalCalibrationScope(document,request.modelId,request.input.scope)};
}
/** Original Od/ys source boundary: only native imageUrl/videoTaskId are ignored.
 * Asset images/reference uploads/locks and local candidate metadata remain free
 * to change; source text, asset definitions and native structure must still match. */
export function originalCalibrationSourceCurrent(document:StudioDocument,request:FrozenOriginalCalibrationRequest):boolean {
  try {
    const input=currentInput(document,request),current=signatures(input.project,input.scope);
    return signatureEqual(current.inputSignature,request.inputSignature)&&signatureEqual(current.shotsSignature,request.shotsSignature);
  }catch{return false;}
}
function requireCurrent(document:StudioDocument,request:FrozenOriginalCalibrationRequest):void {
  if(!originalCalibrationSourceCurrent(document,request))throw Error("项目、剧本、素材或分镜已变化，原校准请求和回包保留");
}

/** Fast envelope verification is separate from asynchronous replay admission. */
export function validateFrozenOriginalCalibrationRequest(value:unknown,expected:Expected={}):asserts value is FrozenOriginalCalibrationRequest {
  try {
    if(!record(value)||value.version!==1||value.mode!=="original-storyboard-calibration-v1"||![1,2].includes(Number(value.attempt))
      ||!validKey(value.singleRequestKey)||typeof value.modelId!=="string"||!/^\d+$/.test(value.modelId)||Number(value.modelId)<1
      ||typeof value.template!=="string"||typeof value.system!=="string"||!value.system||typeof value.content!=="string"||!value.content
      ||value.maxOutputTokens!==8192||typeof value.sourceScript!=="string"||!value.sourceScript.trim()||value.sourceScript.length>50000
      ||!Array.isArray(value.sourceAssets)||!record(value.sourceSettings)||!Array.isArray(value.sourceShots)
      ||!record(value.input)||!record(value.input.project)||!record(value.input.scope)
      ||typeof value.input.project.id!=="string"||!/^\d+$/.test(value.input.project.id)||Number(value.input.project.id)<1
      ||value.input.scope.modelId!==value.modelId||value.input.scope.template!==value.template
      ||!Array.isArray(value.priorResponses)||value.priorResponses.length!==Number(value.attempt)-1
      ||value.priorResponses.some(raw=>typeof raw!=="string"||!raw.trim())
      ||typeof value.inputSignature!=="string"||typeof value.shotsSignature!=="string"
      ||expected.projectId!==undefined&&value.input.project.id!==String(expected.projectId)
      ||expected.modelId!==undefined&&value.modelId!==String(expected.modelId)
      ||expected.requestKey!==undefined&&value.singleRequestKey!==expected.requestKey
      ||expected.sourceScript!==undefined&&value.sourceScript!==expected.sourceScript)throw Error("invalid envelope");
    if(value.attempt===1) {
      if(value.parentTaskId!==undefined||expected.parentTaskId!==undefined||value.singleRequestKey.startsWith("original_calibration_2_"))throw Error("invalid first parent");
    } else if(!Number.isSafeInteger(value.parentTaskId)||Number(value.parentTaskId)<1
      ||value.singleRequestKey!==`original_calibration_2_${value.parentTaskId}`
      ||expected.parentTaskId!==undefined&&value.parentTaskId!==expected.parentTaskId)throw Error("invalid second parent");
    validateOriginalStoryboardState(value.sourceOriginalState);
    const request=value as unknown as FrozenOriginalCalibrationRequest;
    const document={script:request.sourceScript,assets:request.sourceAssets,settings:request.sourceSettings,
      shots:request.sourceShots,originalStoryboard:request.sourceOriginalState} as StudioDocument;
    const input=currentInput(document,request);
    const computed=signatures(input.project,input.scope);
    if(!sameOriginalSnapshot(input,request.input)||!signatureEqual(computed.inputSignature,request.inputSignature)
      ||!signatureEqual(computed.shotsSignature,request.shotsSignature))throw Error("inconsistent source");
  }catch{throw Error("原始全片校准冻结请求不完整或与本次任务不一致，原记录保留");}
}
export async function validateOriginalCalibrationMessages(value:unknown,expected:Expected={},signal=new AbortController().signal):Promise<void> {
  validateFrozenOriginalCalibrationRequest(value,expected);
  await validateOriginalStoryboardCalibrationRequest(pureRequest(value),signal);
}

export async function freezeOriginalCalibrationRequest(document:StudioDocument,projectId:number,modelId:number,key:string,
  continuation?:OriginalCalibrationContinuation,signal=new AbortController().signal):Promise<FrozenOriginalCalibrationRequest> {
  if(!Number.isSafeInteger(projectId)||projectId<1||!Number.isSafeInteger(modelId)||modelId<1||!validKey(key))throw Error("全片校准项目、模型或请求编号无效");
  if(continuation) {
    const {request,priorResponse,parentTaskId}=continuation;
    await validateOriginalCalibrationMessages(request,{projectId,modelId},signal);
    if(request.attempt!==1||!Number.isSafeInteger(parentTaskId)||parentTaskId<1||key!==`original_calibration_2_${parentTaskId}`)
      throw Error("原全片校准最多两轮，第二轮必须绑定首轮任务");
    requireCurrent(document,request);
    const next=await buildOriginalStoryboardCalibrationRequest(pureRequest(request).input,[priorResponse],signal);
    requireCurrent(document,request);
    return clone({...request,...next,singleRequestKey:key,parentTaskId});
  }
  if(key.startsWith("original_calibration_2_"))throw Error("第二轮请求编号不能用于首轮");
  const source=clone(document),input={project:nativeCalibrationProject(source,projectId),scope:originalCalibrationScope(source,modelId)};
  const request=await buildOriginalStoryboardCalibrationRequest(input,[],signal);
  const frozen:FrozenOriginalCalibrationRequest={...request,modelId:String(modelId),singleRequestKey:key,template:input.scope.template,
    sourceScript:source.script,sourceAssets:source.assets,sourceSettings:source.settings,sourceShots:source.shots,sourceOriginalState:source.originalStoryboard!};
  requireCurrent(document,frozen);return clone(frozen);
}
export async function decodeOriginalCalibrationResponse(document:StudioDocument,request:FrozenOriginalCalibrationRequest,raw:string,
  signal=new AbortController().signal) {
  requireCurrent(document,request);
  const result=await decodeRetainedOriginalCalibrationResponse(request,raw,signal);
  requireCurrent(document,request);return result;
}
/** Historical evidence replay is read-only and does not require today's draft
 * to remain the source of a completed task. Admission still verifies its own
 * frozen source/messages; no provider transport or fresh budget is involved. */
export async function decodeRetainedOriginalCalibrationResponse(request:FrozenOriginalCalibrationRequest,raw:string,
  signal=new AbortController().signal) {
  await validateOriginalCalibrationMessages(request,{},signal);
  return decodeOriginalStoryboardCalibrationResponse(pureRequest(request),raw,signal);
}

export interface OriginalCalibrationApplication {
  shots:CreationShot[];originalStoryboard:OriginalStoryboardState;nativeShots:LaomaPersistedShot[];
  calibration:CalibrationResult;
  changes:CalibrationResult["changes"];reviews:CalibrationResult["reviews"];unresolved:CalibrationResult["unresolved"];
  warnings:string[];localMediaAffectedShotIds:string[];
}
/** TR changes current native/editor state only. Raw/packed/response evidence,
 * candidate IDs, controlled first frames and all later media remain intact. */
export async function applyOriginalCalibrationResponse(document:StudioDocument,request:FrozenOriginalCalibrationRequest,raw:string,
  signal=new AbortController().signal):Promise<OriginalCalibrationApplication> {
  const decoded=await decodeOriginalCalibrationResponse(document,request,raw,signal);
  if(decoded.status!=="complete")throw Error(decoded.status==="failed"?decoded.error:"原全片校准需要修正本次回复，未应用未通过的候选");
  const input=currentInput(document,request);
  input.project.storyboards=orderedNative(input.project.storyboards,request.shotsSignature);
  input.scope=orderedScope(input.scope,request.inputSignature);
  const merged=await mergeOriginalStoryboardCalibrationResult(input.project,input.scope,pureRequest(request),decoded.result,signal);
  requireCurrent(document,request);
  // Refresh media after the asynchronous replay; only the final synchronous
  // projection below is applied, so a completed candidate never gets rolled back.
  const latest=currentInput(document,request).project,media=new Map(latest.storyboards.map(shot=>[shot.id,shot]));
  const nativeShots=merged.storyboards.map(shot=>({...clone(shot),
    ...(media.get(shot.id)?.imageUrl!==undefined?{imageUrl:media.get(shot.id)!.imageUrl}:{}),
    ...(media.get(shot.id)?.videoTaskId!==undefined?{videoTaskId:media.get(shot.id)!.videoTaskId}:{})}));
  const changed=new Set(decoded.result.changes.map(change=>change.shot-1));
  const projected=projectOriginalShots(document,nativeShots,document.originalStoryboard!.shotIds);
  const shots=document.shots.map((old,index)=>changed.has(index)?{...clone(old),...projected[index]!,order:old.order,
    ...(nativeShots[index]!.linkedAssetIds!==undefined?{linkedAssetIds:clone(nativeShots[index]!.linkedAssetIds)}:{}),
    ...(nativeShots[index]!.excludedAssetIds!==undefined?{excludedAssetIds:clone(nativeShots[index]!.excludedAssetIds)}:{})}:clone(old));
  const originalStoryboard:OriginalStoryboardState=changed.size
    ?{...clone(document.originalStoryboard!),currentShots:clone(nativeShots),editorFingerprint:originalEditorFingerprint(shots)}
    :clone(document.originalStoryboard!);
  validateOriginalStoryboardState(originalStoryboard);
  return{shots,originalStoryboard,nativeShots,calibration:clone(decoded.result),changes:clone(decoded.result.changes),reviews:clone(decoded.result.reviews),unresolved:clone(decoded.result.unresolved),
    warnings:decoded.result.unresolved.map(review=>`第${review.shot}镜：${review.reason}`),
    localMediaAffectedShotIds:[...changed].filter(index=>{const shot=document.shots[index];return shot&&(shot.imageUrl||shot.videoUrl||shot.imageCandidateId||shot.videoCandidateId||shot.firstFrameAssetId);}).map(index=>document.shots[index]!.id)};
}
