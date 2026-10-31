import {buildStoryboards,canCarryPreviousTail,parseScreenplay,resolveShotAssetDefinitions,validateDialogueCoverage} from "./algorithms";
import {automaticAssetIds,dialogueCapacity,renderStructuredPrompt,speechDurationTicks,type LaomaPersistedShot,type LaomaRawShot,type LaomaTimelineBeat} from "./laoma-kernel.js";
import {originalEditorFingerprint,originalShot,validateOriginalStoryboardState,type OriginalStoryboardState} from "./original-storyboard-state";
import {LAOMA_DIRECTOR_TEMPLATES,type LaomaDirectorTemplate} from "./laoma-inference-settings";
import {readStudio,type StoryboardGroup,type StudioDocument} from "./studio-document";
import type {CreationShot,ScriptBeat} from "./types";
import {parseSourceCues,buildSourcePlan,buildDialogueUnits} from "./original-storyboard-calibration-engine.js";

/** Self-developed compatibility contract, not the private protocol7/8 implementation. */
export interface CompatibleStoryboardOptions {
  sourceRevision:number;taskId?:number|string;operation?:string;responseText?:string;
  preferredDurationSeconds?:15|30;maxShotDurationSeconds?:number;minShotDurationSeconds?:number;allowedDurationSeconds?:number[];
  /** Editing can temporarily leave holes/reorder source. Generation must use the default true. */
  requireCompleteCoverage?:boolean;
  /** Explicit editor-only inheritance after splitting an old native shot whose
   * flat projection has no verified source position. New ID -> real parent ID. */
  nativeSourceShotIds?:Record<string,string>;
}
export interface CompatibleStoryboardCapability {
  preferredDurationSeconds:15|30;maximumDurationSeconds:number;minimumDurationSeconds:number;
  allowedDurationSeconds?:number[];clipDurationSeconds:number;videoCapabilityKnown:boolean;
}
export interface CompatibleStoryboardResult {
  beats:ScriptBeat[];shots:CreationShot[];storyboardGroups:StoryboardGroup[];
  originalStoryboard:OriginalStoryboardState;warnings:string[];previousOriginalStoryboard?:OriginalStoryboardState;
}
const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
const same=(a:unknown,b:unknown)=>JSON.stringify(a,(_key,value)=>value&&typeof value==="object"&&!Array.isArray(value)?Object.fromEntries(Object.keys(value).sort().map(key=>[key,value[key]])):value)
  ===JSON.stringify(b,(_key,value)=>value&&typeof value==="object"&&!Array.isArray(value)?Object.fromEntries(Object.keys(value).sort().map(key=>[key,value[key]])):value);
const stage=(operation:string)=>operation==="STORYBOARD_SPLIT"?"PLAN":operation==="STORYBOARD_DETAIL"?"DETAIL":operation==="STORYBOARD_REFINE"?"REFINE":operation==="STORYBOARD_REGENERATE"?"REGENERATE":"DIRECT";
export function isCompatibleStoryboardState(value:OriginalStoryboardState|undefined):boolean {return value?.provenance==="VIMIX_COMPAT";}

export function compatibleStoryboardCapability(document:StudioDocument,options:CompatibleStoryboardOptions):CompatibleStoryboardCapability {
  const preferred=options.preferredDurationSeconds??(document.settings.inference?document.settings.inference.preferredDuration===30?30:15:document.settings.storyboardTemplate==="FIXED_30"||document.settings.durationSeconds===30?30:15);
  if(preferred!==15&&preferred!==30)throw Error("兼容分镜规划时长必须为15或30秒");
  const maximum=options.maxShotDurationSeconds??30,minimum=options.minShotDurationSeconds??1;
  if(!Number.isFinite(maximum)||maximum<1||maximum>300||!Number.isFinite(minimum)||minimum<1||minimum>maximum)throw Error("当前视频模型时长能力无效");
  const effectiveMaximum=Math.min(30,maximum),allowed=options.allowedDurationSeconds;
  if(allowed!==undefined&&(!Array.isArray(allowed)||!allowed.length||allowed.some(value=>!Number.isFinite(value)||value<1||value>300)))throw Error("当前视频模型可选时长无效");
  const durations=allowed?[...new Set(allowed.filter(value=>value>=minimum&&value<=effectiveMaximum))].sort((a,b)=>a-b):undefined;
  if(durations&&!durations.length||minimum>effectiveMaximum)throw Error("当前视频模型没有兼容分镜支持的可用时长");
  const target=Math.min(preferred,effectiveMaximum),clip=durations?(durations.filter(value=>value<=target).at(-1)??durations[0]!):Math.max(minimum,Math.floor(target*10)/10);
  return{preferredDurationSeconds:preferred,maximumDurationSeconds:effectiveMaximum,minimumDurationSeconds:minimum,
    ...(durations?{allowedDurationSeconds:durations}:{}),clipDurationSeconds:clip,videoCapabilityKnown:options.maxShotDurationSeconds!==undefined};
}

/** Canonical source IDs and exact text always come from the current script. Preserve
 * separately authored visible-cast/look/duration metadata only for the same source beat. */
export function compatibleSourceBeats(document:StudioDocument):ScriptBeat[] {
  return parseScreenplay(document.script).beats.map(beat=>{const old=document.beats.find(item=>item.id===beat.id&&item.kind===beat.kind&&item.text===beat.text&&item.speaker===beat.speaker);
    return{...beat,...(old?.characters?{characters:[...old.characters]}:{}),...(old?.characterLooks?{characterLooks:{...old.characterLooks}}:{}),...(old?.durationSeconds!==undefined?{durationSeconds:old.durationSeconds}:{})};});
}
const retainedShot=(document:StudioDocument,id:string,options:CompatibleStoryboardOptions)=>document.originalStoryboard?.sourceScript===document.script?originalShot(document.originalStoryboard,options.nativeSourceShotIds?.[id]??id):undefined;
function verifySources(document:StudioDocument,beats:ScriptBeat[],shots:CreationShot[],complete:boolean,options:CompatibleStoryboardOptions) {
  const byId=new Map(beats.map(beat=>[beat.id,beat]));
  if(shots.length>300||new Set(shots.map(shot=>shot.id)).size!==shots.length)throw Error("兼容分镜不能超过300镜或包含重复编号");
  for(const [index,shot]of shots.entries()){
    if(!shot.id||shot.id.length>100||!Array.isArray(shot.timeline)||!shot.timeline.length)throw Error(`镜头${index+1}缺少可核实的原文时间轴`);
    let end=0;
    for(const [pieceIndex,piece]of shot.timeline.entries()){
      const source=byId.get(piece.sourceBeatId);
      const retained=!complete&&!source&&retainedShot(document,shot.id,options)?.timeline.length;
      if(!source&&!retained||!Number.isSafeInteger(piece.sourceStart)||!Number.isSafeInteger(piece.sourceEnd)||piece.sourceStart<0||piece.sourceEnd<piece.sourceStart||source&&piece.sourceEnd>source.text.length)
        throw Error(`镜头${index+1}引用的原文范围无效`);
      for(const offset of[piece.sourceStart,piece.sourceEnd])if(source&&offset>0&&offset<source.text.length&&/[\uD800-\uDBFF]/u.test(source.text[offset-1]!)&&/[\uDC00-\uDFFF]/u.test(source.text[offset]!))throw Error("不能在Unicode字符中间拆分原文");
      if(!Number.isFinite(piece.startSeconds)||!Number.isFinite(piece.endSeconds)||piece.startSeconds!==end||piece.endSeconds<=piece.startSeconds||piece.endSeconds>shot.durationSeconds)throw Error(`镜头${index+1}时间轴不连续或超出时长`);
      if(source?.kind==="dialogue"&&(piece.dialogue!==source.text.slice(piece.sourceStart,piece.sourceEnd)||piece.speaker!==source.speaker||piece.sourceStart===piece.sourceEnd))throw Error(`镜头${index+1}改写了原文对白或说话人`);
      if(source?.kind==="action"&&(piece.dialogue||!piece.actionContinuation&&(piece.sourceStart!==0||piece.sourceEnd!==source.text.length||piece.action!==source.text)
        ||piece.actionContinuation&&(piece.sourceStart!==source.text.length||piece.sourceEnd!==source.text.length)))throw Error(`镜头${index+1}改写了原文动作依据`);
      if(complete&&piece.dialogue&&speechDurationTicks(piece.dialogue)>Math.round((piece.endSeconds-piece.startSeconds)*10))throw Error(`镜头${index+1}对白超出可说时长，请拆分镜头或增加对白时间`);
      end=piece.endSeconds;
    }
    if(end!==shot.durationSeconds)throw Error(`镜头${index+1}时间轴未覆盖完整时长`);
    if(shot.dialogue!==shot.timeline.filter(piece=>piece.dialogue).map(piece=>`${piece.speaker?piece.speaker+"：":""}${piece.dialogue}`).join("\n"))throw Error(`镜头${index+1}对白汇总与时间轴不同`);
  }
  if(complete){const result=validateDialogueCoverage(beats,shots);if(!result.valid)throw Error(result.errors.join("；"));}
}
function groups(shots:CreationShot[],preferred:number):StoryboardGroup[] {
  const output:StoryboardGroup[]=[];let duration=0,previous:CreationShot|undefined;
  for(const shot of shots){let group=output.at(-1);if(!group||previous?.sceneName!==shot.sceneName||previous?.episodeId!==shot.episodeId||duration+shot.durationSeconds>preferred&&duration>=preferred/2){group={id:`compatible-group-${output.length+1}-${shot.id}`,title:`导演段 ${output.length+1}`,targetDurationSeconds:preferred,shotIds:[]};output.push(group);duration=0;}group.shotIds.push(shot.id);duration+=shot.durationSeconds;previous=shot;}
  return output;
}
interface CompatibleActionProof {action:string;evidence:string;ids:number[]}
function originalActionProofs(document:StudioDocument,beats:ScriptBeat[],duration:number):Map<string,CompatibleActionProof> {
  const names=document.assets.filter(asset=>asset.kind==="character").map(asset=>asset.name),cues=parseSourceCues(document.script,names),plan=buildSourcePlan(document.script,names,cues,buildDialogueUnits(cues,duration));
  const output=new Map<string,CompatibleActionProof>();let cursor=0;
  for(const beat of beats){const offset=document.script.indexOf(beat.text,cursor);if(offset<0)continue;cursor=offset+beat.text.length;if(beat.kind!=="action")continue;
    const units=plan.actionUnits.filter(unit=>typeof unit.sourceStart==="number"&&typeof unit.sourceEnd==="number"&&unit.sourceStart>=offset&&unit.sourceEnd<=cursor);
    if(!units.length)continue;
    const first=units[0]!,last=units.at(-1)!;
    output.set(beat.id,{action:units.map(unit=>`${unit.subject??""}${unit.text}`).join("\n"),evidence:units.length===1?first.text:document.script.slice(Number(first.sourceStart),Number(last.sourceEnd)),ids:units.map(unit=>unit.id)});
  }
  return output;
}
function nativeShot(document:StudioDocument,shot:CreationShot,beats:ScriptBeat[],options:CompatibleStoryboardOptions,capability:CompatibleStoryboardCapability,proofs:Map<string,CompatibleActionProof>):LaomaPersistedShot {
  const base=retainedShot(document,shot.id,options),inherited=options.nativeSourceShotIds?.[shot.id]!==undefined,known=resolveShotAssetDefinitions(shot,document.assets),byId=new Map(beats.map(beat=>[beat.id,beat]));
  const visible=known.filter(asset=>asset.kind==="character"),props=known.filter(asset=>asset.kind==="prop"),scenes=known.filter(asset=>asset.kind==="scene");
  const domain=[shot.sceneName,...visible.map(asset=>asset.name),...props.map(asset=>asset.name)].filter(Boolean).join("|");
  const ownBase=base?.compatibleProvenance as {origin?:string;boundaryStatesVersion?:number}|undefined,firstState=base?.timeline[0]?.continuityState;
  // Older compatible snapshots synthesized the whole-shot transition into every
  // segment. Those states are not authored local boundaries and must not win over
  // the corrected compiler when a user explicitly rebuilds the current snapshot.
  const repeatedWholeState=ownBase?.origin==="VIMIX_COMPAT"&&!!firstState&&base!.timeline.length>1
    &&base!.timeline.every(piece=>piece.continuityState?.start===firstState.start&&piece.continuityState?.end===firstState.end)
    &&base!.structuredPrompt?.sceneState===firstState.start&&base!.structuredPrompt?.continuity===[firstState.start,firstState.end].filter(Boolean).join(" → ");
  const splitWholeState=ownBase?.origin==="VIMIX_COMPAT"&&base?.timeline.length===1&&shot.timeline.length>1;
  const singleWholeState=ownBase?.origin==="VIMIX_COMPAT"&&base?.timeline.length===1&&!!firstState
    &&(base.timeline[0]?.compatibleBoundaryState===true||base.structuredPrompt?.sceneState===firstState.start
      &&base.structuredPrompt?.continuity===[firstState.start,firstState.end].filter(Boolean).join(" → "));
  const timeline=shot.timeline.map((piece,pieceIndex)=>{const source=byId.get(piece.sourceBeatId),quote=source?.text.slice(piece.sourceStart,piece.sourceEnd),proof=source?.kind==="action"&&!piece.actionContinuation?proofs.get(source.id):undefined;
    const candidates=base?.timeline.filter(item=>piece.dialogue?item.dialogue?.includes(piece.dialogue)&&item.speaker===piece.speaker:item.action===piece.action)??[];
    const old=source?base?.timeline.find(item=>item.sourceBeatId===piece.sourceBeatId&&item.sourceStart===piece.sourceStart&&item.sourceEnd===piece.sourceEnd):candidates.length===1?candidates[0]:inherited?undefined:base?.timeline[pieceIndex];
    const explicitState=!inherited&&!repeatedWholeState&&!splitWholeState&&!singleWholeState&&old?.startSeconds===piece.startSeconds&&old.endSeconds===piece.endSeconds
      &&old.action===piece.action&&(old.dialogue??"")===piece.dialogue?old.continuityState:undefined;
    const native:LaomaTimelineBeat={...(old?clone(old):{}),startSeconds:piece.startSeconds,endSeconds:piece.endSeconds,shotSize:shot.shotSize??old?.shotSize??"",camera:shot.camera??old?.camera??"",action:piece.action,
      dialogue:piece.dialogue,speaker:piece.speaker,
      continuityState:explicitState??(source&&shot.timeline.length===1?{start:shot.startState,end:shot.endState,domain,changeAt:proof?"end" as const:"none" as const,evidence:proof?.evidence??quote!}:undefined),
      compatibleBoundaryState:!explicitState&&source&&shot.timeline.length===1?true:undefined,
      actionContinuation:piece.actionContinuation,sourceBeatId:source?.id??piece.sourceBeatId,sourceStart:piece.sourceStart,sourceEnd:piece.sourceEnd};
    if(source){native.sourceEvidence={kind:source.kind,quote,...(source.speaker?{speaker:source.speaker}:{})};if(proof){native.verifiedSourceAction=proof.action;native.actionIds=proof.ids;}else{delete native.verifiedSourceAction;delete native.actionIds;}}
    else if(inherited||old&&(old.action!==piece.action||(old.dialogue??"")!==piece.dialogue)){delete native.verifiedSourceAction;delete native.sourceEvidence;delete native.continuityState;}
    return native;
  });
  const raw:LaomaPersistedShot={...(base?clone(base):{}),id:shot.id,title:shot.title,sceneName:shot.sceneName,visual:shot.visual,dialogue:shot.dialogue,durationSeconds:shot.durationSeconds,timeline,prompt:"",
    ...(shot.firstFramePrompt !== undefined ? { firstFramePrompt: shot.firstFramePrompt } : {}),
    ...(shot.episodeId?{episodeId:shot.episodeId}:{}),
    structuredPrompt:{...(base?.structuredPrompt?clone(base.structuredPrompt):{}),characters:[...shot.characters],scenes:scenes.map(asset=>asset.name),props:props.map(asset=>asset.name),
      voiceBindings:visible.filter(asset=>asset.voiceDescription?.trim()).map(asset=>({character:asset.name,voice:asset.voiceDescription!})),
      characterLooks:Object.entries(shot.characterLooks).map(([character,look])=>{const asset=visible.find(item=>item.id===look||item.name===look||item.lookStage===look);return asset?{character,assetName:asset.name}:null;}).filter((item):item is {character:string;assetName:string}=>!!item),
      sceneState:shot.startState,performance:shot.visual,continuity:shot.endState,visualStyle:document.settings.visualStyle,
      globalRules:"Vimix兼容分镜：原文动作、对白与说话人按已核实来源逐字保持；素材仅引用本项目现有设定；不新增剧情事实。"+(!shot.promptOverride&&shot.prompt?.trim()&&shot.prompt!==base?.prompt?`\n用户补充：${shot.prompt}`:"")},
    linkedAssetIds:[...(shot.linkedAssetIds??[])],excludedAssetIds:[...(shot.excludedAssetIds??[])],
    compatibleProvenance:{origin:"VIMIX_COMPAT",version:1,boundaryStatesVersion:2,operation:options.operation??"LOCAL",stage:stage(options.operation??"LOCAL"),planningDurationSeconds:capability.preferredDurationSeconds,maxShotDurationSeconds:capability.maximumDurationSeconds,videoCapabilityKnown:capability.videoCapabilityKnown}};
  // Real provider task identity cannot be reconstructed from a video URL/candidate ID.
  delete raw.videoTaskId;delete raw.imageUrl;
  if(shot.firstFramePrompt===undefined)delete raw.firstFramePrompt;
  if(shot.imageUrl)raw.imageUrl=shot.imageUrl;
  let authored:unknown;try{authored=JSON.parse(document.originalStoryboard?.editorFingerprint??"[]").find((item:{id?:string})=>item.id===shot.id);}catch{/* Unverifiable task linkage is not copied. */}
  if(!inherited&&typeof base?.videoTaskId==="string"&&base.videoTaskId&&authored&&same(authored,JSON.parse(originalEditorFingerprint([shot]))[0]))raw.videoTaskId=base.videoTaskId;
  const project={scriptText:document.script,characters:document.assets.filter(asset=>asset.kind==="character"),scenes:document.assets.filter(asset=>asset.kind==="scene"),props:document.assets.filter(asset=>asset.kind==="prop"),visualStyle:document.settings.visualStyle};
  raw.automaticAssetIds=automaticAssetIds(project,raw);
  raw.prompt=shot.promptOverride?shot.prompt??"":renderStructuredPrompt(raw);
  return raw;
}

/** Validate existing flat source ranges before creating a new, explicitly compatible
 * native snapshot. The previous original reply/raw/packed objects are never mutated. */
export function attachCompatibleStoryboardState(document:StudioDocument,input:CreationShot[],options:CompatibleStoryboardOptions):CompatibleStoryboardResult {
  if(!Number.isSafeInteger(options.sourceRevision)||options.sourceRevision<1)throw Error("兼容分镜缺少有效来源版本");
  if(!document.script.trim())throw Error("请先填写剧本");
  if(options.nativeSourceShotIds!==undefined&&(options.requireCompleteCoverage!==false||!options.nativeSourceShotIds||typeof options.nativeSourceShotIds!=="object"||Array.isArray(options.nativeSourceShotIds)
    ||document.originalStoryboard?.sourceScript!==document.script||Object.entries(options.nativeSourceShotIds).some(([id,parent])=>!input.some(shot=>shot.id===id)||typeof parent!=="string"||!parent||!originalShot(document.originalStoryboard,parent))))throw Error("旧原生镜头继承关系无效，未反推原文依据");
  const beats=compatibleSourceBeats(document),capability=compatibleStoryboardCapability(document,options),shots=clone(input).map((shot,index)=>({...shot,order:index+1}));
  verifySources(document,beats,shots,options.requireCompleteCoverage!==false,options);
  for(const shot of shots)if(!Number.isFinite(shot.durationSeconds)||shot.durationSeconds<capability.minimumDurationSeconds||shot.durationSeconds>capability.maximumDurationSeconds
    ||capability.allowedDurationSeconds&&!capability.allowedDurationSeconds.includes(shot.durationSeconds))throw Error(`镜头${shot.order}的${shot.durationSeconds}秒不符合当前视频模型能力，请拆分或调整镜长`);
  let proofs=new Map<string,CompatibleActionProof>(),proofWarning="";
  try{proofs=originalActionProofs(document,beats,capability.preferredDurationSeconds);}catch{proofWarning="原动作解析器未能核实此格式的动作编号，已保留兼容原文区间，未伪造原版动作证明。";}
  const native=shots.map(shot=>nativeShot(document,shot,beats,options,capability,proofs)),rawShots:LaomaRawShot[]=clone(native);
  const template:LaomaDirectorTemplate=LAOMA_DIRECTOR_TEMPLATES.includes(document.settings.inference?.template as LaomaDirectorTemplate)?document.settings.inference!.template:capability.preferredDurationSeconds===30?"短剧专用30秒分镜":"短剧专用15秒分镜";
  const originalStoryboard:OriginalStoryboardState={version:1,provenance:"VIMIX_COMPAT",sourceScript:document.script,sourceRevision:options.sourceRevision,template,
    responseText:options.responseText??JSON.stringify({origin:"VIMIX_COMPAT",operation:options.operation??"LOCAL",taskId:options.taskId??"LOCAL",shots:input}),
    rawShots,packed:{version:1,durationSeconds:capability.preferredDurationSeconds,rawShots:clone(rawShots),shots:clone(native)},currentShots:clone(native),
    shotIds:shots.map(shot=>shot.id),editorFingerprint:originalEditorFingerprint(shots)};
  validateOriginalStoryboardState(originalStoryboard);readStudio({...document,beats,shots,storyboardSourceScript:document.script,originalStoryboard});
  const warnings=capability.videoCapabilityKnown?[]:["尚未提供视频模型时长能力，当前只按30秒以内规划；实际生成前仍须核对所选模型。"];
  if(proofWarning)warnings.push(proofWarning);
  if(capability.clipDurationSeconds<capability.preferredDurationSeconds)warnings.push(`按${capability.preferredDurationSeconds}秒导演段规划，每个实际镜头受当前模型${capability.maximumDurationSeconds}秒上限约束。`);
  return{beats,shots,storyboardGroups:groups(shots,capability.preferredDurationSeconds),originalStoryboard,warnings,
    ...(document.originalStoryboard?{previousOriginalStoryboard:clone(document.originalStoryboard)}:{})};
}

/** Local compatibility planner. It never substitutes an original private-server
 * response, calls a model, crops dialogue, or invents media. Original speech cost
 * and prompt rendering are reused; source packing is Vimix's deterministic DP. */
export function buildCompatibleStoryboard(document:StudioDocument,options:CompatibleStoryboardOptions):CompatibleStoryboardResult {
  const beats=compatibleSourceBeats(document),capability=compatibleStoryboardCapability(document,options);
  let cps=dialogueCapacity(capability.clipDurationSeconds)/capability.clipDurationSeconds,shots:CreationShot[]=[];
  for(let attempt=0;attempt<12;attempt++){
    shots=buildStoryboards(beats,{targetDurationSeconds:capability.clipDurationSeconds,charactersPerSecond:Math.max(1.5,cps),maxSegments:8});
    if(shots.every(shot=>shot.timeline.every(piece=>!piece.dialogue||speechDurationTicks(piece.dialogue)<=Math.round((piece.endSeconds-piece.startSeconds)*10))))break;
    cps-=.25;
  }
  shots=shots.map(shot=>({...shot,...(stage(options.operation??"LOCAL")==="PLAN"?{}:{shotSize:"中景",camera:"固定镜头",cameraPosition:"按当前人物与空间关系建立机位"}),transition:shot.transition}));
  for(const [index,shot]of shots.entries())if(!index||!canCarryPreviousTail(shots[index-1]!,shot))shot.transition="rebuild";
  return attachCompatibleStoryboardState(document,shots,options);
}
