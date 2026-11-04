import { applyOriginalDirectorResponse, validateFrozenOriginalDirectorRequest, type FrozenOriginalDirectorRequest } from "./studio-original-director";
import { decodeOriginalReorderResponse, validateFrozenOriginalReorderRequest, validateOriginalReorderMessages, type FrozenOriginalReorderRequest } from "./original-repair-workflow";
import type { StudioAiApplication, StudioAiJob } from "./studio-ai-result";
import type { StudioDocument } from "./studio-document";
import { applyOriginalAssetsResponse,validateFrozenOriginalAssetsRequest,type FrozenOriginalAssetsRequest } from "./studio-original-assets";
import { applyOriginalCoverageResponse,validateFrozenOriginalCoverageRequest,type FrozenOriginalCoverageRequest } from "./studio-original-coverage";
import { applyOriginalCalibrationResponse, validateFrozenOriginalCalibrationRequest, validateOriginalCalibrationMessages,
  type FrozenOriginalCalibrationRequest } from "./studio-original-calibration";
import { applyOriginalDescriptionResponse, validateFrozenOriginalDescriptionRequest, type FrozenOriginalDescriptionRequest } from "./studio-original-description";
import { assertStudioDurationTotal, assertStudioTargetDuration } from "./studio-target-duration";
export type FrozenOriginalStudioRequest = FrozenOriginalDirectorRequest | FrozenOriginalReorderRequest | FrozenOriginalAssetsRequest | FrozenOriginalCoverageRequest | FrozenOriginalCalibrationRequest | FrozenOriginalDescriptionRequest;
const reorder = (value: FrozenOriginalStudioRequest): value is FrozenOriginalReorderRequest => "mode" in value && value.mode === "original-reorder-v1";
const calibration = (value: FrozenOriginalStudioRequest): value is FrozenOriginalCalibrationRequest => "mode" in value && value.mode === "original-storyboard-calibration-v1";
export function validateOriginalStudioRequest(value: unknown,expected:{projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string;parentTaskId?:number;targetAssetId?:string}={}):asserts value is FrozenOriginalStudioRequest {
  if(value&&typeof value==="object"&&"mode" in value&&value.mode==="original-asset-description-v1")validateFrozenOriginalDescriptionRequest(value,expected);
  else if(value&&typeof value==="object"&&"mode" in value&&value.mode==="original-storyboard-calibration-v1")validateFrozenOriginalCalibrationRequest(value,expected);
  else if((value as FrozenOriginalCoverageRequest)?.outputContract?.kind==="asset-coverage")validateFrozenOriginalCoverageRequest(value,expected);
  else if(value&&typeof value==="object"&&"mode" in value&&(value.mode==="asset-extraction-fast"||value.mode==="asset-extraction-single"))validateFrozenOriginalAssetsRequest(value,expected);
  else if(value&&typeof value==="object"&&"mode" in value&&value.mode==="original-reorder-v1")validateFrozenOriginalReorderRequest(value,expected);
  else validateFrozenOriginalDirectorRequest(value,expected);
}
export async function validateOriginalStudioMessages(value:unknown,expected:{projectId?:number;modelId?:number;requestKey?:string;sourceScript?:string;parentTaskId?:number;targetAssetId?:string}={},signal?:AbortSignal):Promise<void> {
  validateOriginalStudioRequest(value,expected);
  if(reorder(value))await validateOriginalReorderMessages(value,expected,signal);
  else if(calibration(value))await validateOriginalCalibrationMessages(value,expected,signal);
  else if(expected.parentTaskId!==undefined)throw Error("只有原局部重排或全片校准可以继承首轮预算");
}
export async function originalStudioApplication(document:StudioDocument,job:StudioAiJob):Promise<StudioAiApplication> {
  if(!job.originalRequest||!job.result?.originalResponse)throw Error("原始分镜请求或回包缺失，不能覆盖草稿");
  const request=job.originalRequest;
  await validateOriginalStudioMessages(request,{projectId:job.projectId,modelId:job.textModelId??undefined,requestKey:job.clientRequestId,sourceScript:job.sourceScript,parentTaskId:job.parentTaskId,targetAssetId:job.targetAsset?.id});
  if(job.operation==="ORIGINAL_ASSET_DESCRIPTION") {
    if(!("mode" in request)||request.mode!=="original-asset-description-v1")throw Error("原描述优化任务与消息不一致");
    const result=applyOriginalDescriptionResponse(document,request,job.result.originalResponse);
    return {...result,operation:job.operation,sourceScript:job.sourceScript};
  }
  if(job.operation==="ORIGINAL_STORYBOARD_CALIBRATION") {
    if(!calibration(request))throw Error("原全片校准任务与消息不一致");
    const result=await applyOriginalCalibrationResponse(document,request,job.result.originalResponse);
    return {...result,operation:job.operation,sourceScript:job.sourceScript,assets:document.assets,beats:document.beats,addedAssets:0,updatedAssets:0};
  }
  if(job.operation==="ORIGINAL_ASSET_COVERAGE") {
    const result=applyOriginalCoverageResponse(document,request as FrozenOriginalCoverageRequest,job.result.originalResponse);
    return {...result,operation:job.operation,sourceScript:job.sourceScript};
  }
  if(job.operation==="ORIGINAL_ASSETS") {
    if(!("mode" in request)||!["asset-extraction-fast","asset-extraction-single"].includes(request.mode))throw Error("原识别任务与消息不一致");
    const result=applyOriginalAssetsResponse(document,request as FrozenOriginalAssetsRequest,job.result.originalResponse);
    return {...result,operation:job.operation,sourceScript:job.sourceScript};
  }
  if(reorder(request)) {
    const result=await decodeOriginalReorderResponse(document,request,job.result.originalResponse);
    if(result.status!=="complete")throw Error(result.status==="failed"?result.error:`${result.failedShotIds.length} 个镜头未通过原校验，原分镜和回包已保留`);
    assertStudioDurationTotal(result.application.shots,document.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),"原分镜总时长");
    return {operation:job.operation,sourceScript:job.sourceScript,assets:document.assets,beats:document.beats,shots:result.application.shots,
      originalStoryboard:result.application.originalState,warnings:[],addedAssets:0,updatedAssets:0};
  }
  const result=await applyOriginalDirectorResponse(document,request as FrozenOriginalDirectorRequest,job.result.originalResponse,job.taskId,job.sourceRevision);
  assertStudioTargetDuration(document,result.shots);
  return {...result,operation:job.operation,sourceScript:job.sourceScript,assets:document.assets,addedAssets:0,updatedAssets:0};
}
