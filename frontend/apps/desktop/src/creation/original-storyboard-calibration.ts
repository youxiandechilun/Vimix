import { buildCalibrationPrompt,runCalibration,calibrationInputSignature,calibrationShotSignature,parseSourceCues,buildDialogueUnits,buildSourcePlan,
  characterRelations,sourceSetupProofs,sourceActionProofs,shotIssues,confirmedPreparations,validateDialogue,continuityIssues,parseStructuredShots,hasDirectorDesignPrefix,
  type CalibrationProject,type CalibrationDiagnostics,type CalibrationReceipt,type CalibrationResult } from "./original-storyboard-calibration-engine.js";
import type { LaomaPersistedShot } from "./laoma-kernel.js";
export type {CalibrationProject,CalibrationDiagnostics,CalibrationChange,CalibrationQuestion,CalibrationReview,CalibrationReceipt,CalibrationResult} from "./original-storyboard-calibration-engine.js";
export interface OriginalStoryboardCalibrationScope {
  modelId:string;duration:number;template:string;episodeId?:string|null;stateReviewModelId?:string;directorSettings?:unknown;
}
export interface OriginalStoryboardCalibrationInput {project:CalibrationProject;scope:OriginalStoryboardCalibrationScope}
export interface OriginalStoryboardCalibrationRequest {
  version:1;mode:"original-storyboard-calibration-v1";attempt:1|2;system:string;content:string;maxOutputTokens:8192;
  input:OriginalStoryboardCalibrationInput;inputSignature:string;shotsSignature:string;priorResponses:string[];
}
const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
const message=(value:unknown)=>value instanceof Error?value.message:String(value);
const canonical=(value:unknown):string=>JSON.stringify(value,(_key,item:unknown)=>item&&typeof item==="object"&&!Array.isArray(item)
  ?Object.fromEntries(Object.entries(item).sort(([left],[right])=>left.localeCompare(right))):item);
function signature(input:OriginalStoryboardCalibrationInput) {
  const {project,scope}=input;
  return calibrationInputSignature(project,scope.episodeId,scope.modelId,scope.duration,scope.template,scope.stateReviewModelId,scope.directorSettings);
}
/** MySQL JSON may reorder dictionary keys. Preserve all archived strings and
 * values; restore the original native key order only in a replay copy. */
export function calibrationReplayRequest<T extends OriginalStoryboardCalibrationRequest>(request:T):T {
  try {
    const input=JSON.parse(request.inputSignature) as Record<string,unknown>,shots=JSON.parse(request.shotsSignature) as LaomaPersistedShot[];
    if(!Array.isArray(shots)||canonical(JSON.parse(signature(request.input)))!==canonical(input)
      ||canonical(JSON.parse(calibrationShotSignature(request.input.project.storyboards)))!==canonical(shots))throw Error("changed");
    const restored=clone(request),media=request.input.project.storyboards;
    restored.input.project.storyboards=shots.map((shot,index)=>({...shot,
      ...(Object.hasOwn(media[index]!,"imageUrl")?{imageUrl:media[index]!.imageUrl}:{}),
      ...(Object.hasOwn(media[index]!,"videoTaskId")?{videoTaskId:media[index]!.videoTaskId}:{})}));
    if(Object.hasOwn(input,"visualStyle"))restored.input.project.visualStyle=clone(input.visualStyle);
    else delete restored.input.project.visualStyle;
    if(Object.hasOwn(input,"directorSettings"))restored.input.scope.directorSettings=clone(input.directorSettings);
    if(signature(restored.input)!==request.inputSignature||calibrationShotSignature(restored.input.project.storyboards)!==request.shotsSignature)throw Error("changed");
    return restored;
  }catch{throw Error("全片校准冻结来源已改变，原记录保留");}
}
/** These are the original TR source/diagnostic/validator calls, with only the UI yield removed. */
function context(input:OriginalStoryboardCalibrationInput) {
  const {project,scope}=input,names=project.characters.map(asset=>asset.name),source=project.scriptText;
  const cues=parseSourceCues(source,names),plan=buildSourcePlan(source,names,cues,buildDialogueUnits(cues,scope.duration));
  const base={source,characters:names,props:project.props.map(asset=>asset.name),sourceCues:cues,requireState:true,
    sourceScope:{source,start:0,end:source.length},characterRelations:characterRelations(source,names),
    sourceSetupProofs:sourceSetupProofs(source,{characters:names,scenes:project.scenes.map(asset=>asset.name)})};
  const known={knownScenes:project.scenes.map(asset=>asset.name),knownCharacters:names,knownProps:project.props.map(asset=>asset.name),propAssets:project.props};
  const issues=(shots:LaomaPersistedShot[])=>shots.flatMap((shot,index)=>shotIssues(shot,known).filter(issue=>issue.severity==="error").map(issue=>`第${index+1}镜：${issue.message}`));
  const diagnostics:CalibrationDiagnostics={issues:issues(project.storyboards),confirmedPreparations:confirmedPreparations(project.storyboards,
    {...base,sourceActionProofs:sourceActionProofs(plan,project.storyboards)}).map(item=>({shot:item.shotIndex,segment:item.segmentIndex,action:item.action}))};
  const validate=(shots:LaomaPersistedShot[])=>{
    validateDialogue(cues,shots,names);
    const errors=[...issues(shots),...continuityIssues(shots,{...base,sourceActionProofs:sourceActionProofs(plan,shots)})
      .map(issue=>`第${issue.shotIndex+1}镜第${issue.segmentIndex+1}段：${issue.issue}；${issue.suggestion}`)];
    if(errors.length)throw Error(errors.join("\n"));
    for(const shot of shots)parseStructuredShots(JSON.stringify({shots:[shot]}),shot.durationSeconds,true);
  };
  return{diagnostics,validate};
}
function eligible(input:OriginalStoryboardCalibrationInput) {
  if(!input.scope.modelId||!input.project.storyboards.length)throw Error("请先选择文字模型并保留待校准分镜");
  if(input.project.storyboards.some(shot=>hasDirectorDesignPrefix(shot.prompt)))
    throw Error("请直接在对应分镜编辑素材与动作；当前导演设计会保留。");
}
interface Pending {modelId:string;system:string;content:string}
type Evaluation={status:"complete";result:CalibrationResult}|{status:"retry";next:Pending;receipts:CalibrationReceipt[]}|{status:"failed";error:string;receipts:CalibrationReceipt[]};
async function evaluate(input:OriginalStoryboardCalibrationInput,responses:string[],signal:AbortSignal,expected?:OriginalStoryboardCalibrationRequest):Promise<Evaluation> {
  const captured=new Error("ORIGINAL_CALIBRATION_CAPTURED"),project=clone(input.project),checked=context(input);
  let ordinal=0,pending:Pending|undefined,receipts:CalibrationReceipt[]=[];
  try {
    const result=await runCalibration({project,shots:project.storyboards,modelId:input.scope.modelId,diagnostics:checked.diagnostics,signal,
      onReceipt:value=>{receipts=clone(value);},validate:checked.validate},async(modelId,system,content)=>{
        const index=ordinal++;
        if(index<responses.length) {
          if(expected&&index===expected.attempt-1&&(modelId!==input.scope.modelId||system!==expected.system||content!==expected.content))
            throw Error("全片校准回包不属于冻结原消息，原分镜保留");
          return{content:responses[index]!};
        }
        pending={modelId,system,content};throw captured;
      });
    return{status:"complete",result:clone(result)};
  }catch(error) {
    if(error===captured&&pending)return{status:"retry",next:pending,receipts};
    if(signal.aborted)throw error;
    return{status:"failed",error:message(error),receipts};
  }
}
/** Freeze one actual original gC message. This function performs no transport or billing. */
export async function buildOriginalStoryboardCalibrationRequest(input:OriginalStoryboardCalibrationInput,priorResponses:string[]=[],signal=new AbortController().signal):Promise<OriginalStoryboardCalibrationRequest> {
  const source=clone(input);eligible(source);
  if(priorResponses.length>1||priorResponses.some(raw=>typeof raw!=="string"))throw Error("原全片校准最多两轮，不创建额外请求");
  const result=await evaluate(source,[...priorResponses],signal);
  if(result.status==="complete")throw Error("原全片校准已经完成，不再建立新请求");
  if(result.status!=="retry")throw Error(result.error);
  return{version:1,mode:"original-storyboard-calibration-v1",attempt:(priorResponses.length+1) as 1|2,
    system:result.next.system,content:result.next.content,maxOutputTokens:8192,input:source,inputSignature:signature(source),
    shotsSignature:calibrationShotSignature(source.project.storyboards),priorResponses:[...priorResponses]};
}
export type OriginalStoryboardCalibrationOutcome={status:"complete";result:CalibrationResult}|{status:"retry";receipts:CalibrationReceipt[];nextRequest:OriginalStoryboardCalibrationRequest}|{status:"failed";error:string;receipts:CalibrationReceipt[]};
/** Message admission replays only retained responses through original gC. */
export async function validateOriginalStoryboardCalibrationRequest(request:OriginalStoryboardCalibrationRequest,signal=new AbortController().signal):Promise<void> {
  if(request.version!==1||request.mode!=="original-storyboard-calibration-v1"||![1,2].includes(request.attempt)
    ||!Array.isArray(request.priorResponses)||request.priorResponses.length!==request.attempt-1||request.maxOutputTokens!==8192)
    throw Error("全片校准冻结来源已改变，原记录保留");
  const replay=calibrationReplayRequest(request);
  const original=await buildOriginalStoryboardCalibrationRequest(replay.input,replay.priorResponses,signal);
  if(original.system!==request.system||original.content!==request.content)throw Error("全片校准消息不属于原流程，原记录保留");
}
/** Replays retained original replies through gC, including its one correction and unresolved reviews. */
export async function decodeOriginalStoryboardCalibrationResponse(request:OriginalStoryboardCalibrationRequest,raw:string,signal=new AbortController().signal):Promise<OriginalStoryboardCalibrationOutcome> {
  await validateOriginalStoryboardCalibrationRequest(request,signal);
  const replay=calibrationReplayRequest(request);
  const result=await evaluate(replay.input,[...request.priorResponses,raw],signal,request);
  if(result.status==="complete")return result;
  if(result.status==="failed")return result;
  return{status:"retry",receipts:result.receipts,nextRequest:await buildOriginalStoryboardCalibrationRequest(replay.input,[...request.priorResponses,raw],signal)};
}
/** Original TR callback: guard exact source/shot signatures and keep the latest image/video references by ID.
 * TR itself has no backup call. Consumers retain their own project-save/error handling. */
export async function mergeOriginalStoryboardCalibrationResult<T extends CalibrationProject>(current:T,scope:OriginalStoryboardCalibrationScope,
  request:OriginalStoryboardCalibrationRequest,result:CalibrationResult,signal=new AbortController().signal):Promise<T> {
  const guard=()=>{
    if(canonical(JSON.parse(signature({project:current,scope})))!==canonical(JSON.parse(request.inputSignature))
      ||canonical(JSON.parse(calibrationShotSignature(current.storyboards)))!==canonical(JSON.parse(request.shotsSignature)))
      throw Error("项目、剧本、素材或分镜已变化，原校准结果保留");
  };
  guard();
  if(!Array.isArray(result.attempts)||result.attempts.length!==request.attempt||!result.attempts.at(-1))throw Error("缺少原始校准回包，未应用候选");
  const verified=await decodeOriginalStoryboardCalibrationResponse(request,result.attempts.at(-1)!.content,signal);
  if(verified.status!=="complete"||canonical(verified.result)!==canonical(result))throw Error("校准候选未通过原始回包复验，原分镜保留");
  guard();
  if(!verified.result.changes.length)return current;
  const media=new Map(current.storyboards.map(shot=>[shot.id,shot]));
  return{...current,storyboards:verified.result.shots.map(shot=>({...clone(shot),imageUrl:media.get(shot.id)?.imageUrl,videoTaskId:media.get(shot.id)?.videoTaskId}))};
}

/** Source-visible first request, useful when inspecting a frozen input without running the driver. */
export function originalStoryboardCalibrationPrompt(input:OriginalStoryboardCalibrationInput) {
  eligible(input);return buildCalibrationPrompt(input.project,input.project.storyboards,context(input).diagnostics);
}
