import { patchOriginalShot, renderStructuredPrompt, type LaomaPersistedShot, type LaomaRawShot } from "./laoma-kernel.js";
import { originalEditorFingerprint, originalProjectionCurrent, validateOriginalStoryboardState, type OriginalStoryboardState } from "./original-storyboard-state";
import { projectOriginalShots } from "./studio-original-director";
import { flatShotEditConflict } from "./shot-edit-conflict";
import type { CreationShot } from "./types";
import type { StudioDocument } from "./studio-document";

export type OriginalStudioShotPatch = Partial<Pick<LaomaRawShot,"title"|"sceneName"|"visual"|"dialogue"|"prompt">>;
export interface OriginalStudioShotEdit {
  shots: CreationShot[];
  originalState: OriginalStoryboardState;
  nativeShots: LaomaPersistedShot[];
  editedShotId: string;
  changedFields: string[];
}
const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
const own=(value:object,key:string)=>Object.prototype.hasOwnProperty.call(value,key);
const allowed=new Set(["title","sceneName","visual","dialogue","prompt"]);
function invalid(message:string,code="ORIGINAL_SOURCE_MISMATCH"):never{throw Object.assign(new Error(message),{code});}
function source(document:StudioDocument,shotId:string){
  const state=document.originalStoryboard;if(!state)invalid("缺少原始分镜快照，未从显示镜头重建结构");
  validateOriginalStoryboardState(state);
  if(!originalProjectionCurrent(document))invalid("剧本或显示分镜已变化，未从显示镜头重建原始内容");
  const index=state.shotIds.indexOf(shotId);
  if(index<0||document.shots[index]?.id!==shotId)invalid("原始分镜与当前镜头编号不一致");
  const native=(state.currentShots??state.packed.shots).map((shot,index)=>({...clone(shot),id:state.shotIds[index]!} as LaomaPersistedShot));
  return {state,index,native};
}
function materialize(document:StudioDocument,index:number,native:LaomaPersistedShot[],changedFields:string[],manualPrompt:boolean):OriginalStudioShotEdit{
  const old=document.shots[index]!,projected=projectOriginalShots(document,native,document.originalStoryboard!.shotIds),target=native[index]!;
  const shots=clone(document.shots);
  // Only project native authoring fields into the edited view. Existing controlled media,
  // candidate IDs and episode metadata remain available for review as in LC.co/Xu.
  shots[index]={...shots[index]!,...projected[index]!,order:old.order,
    ...(target.linkedAssetIds!==undefined?{linkedAssetIds:clone(target.linkedAssetIds)}:{}),...(target.excludedAssetIds!==undefined?{excludedAssetIds:clone(target.excludedAssetIds)}:{}),
    ...(manualPrompt?{promptOverride:true}:{})};
  const originalState:OriginalStoryboardState={...clone(document.originalStoryboard!),currentShots:clone(native),editorFingerprint:originalEditorFingerprint(shots)};
  validateOriginalStoryboardState(originalState);
  return {shots,originalState,nativeShots:clone(native),editedShotId:old.id,changedFields};
}
/** LC.co → original shared Xu. Native structure is never reverse-built from the
 * flat editor. No overwriteManualPrompt permission is inferred by this adapter. */
export function patchOriginalStudioShot(document:StudioDocument,shotId:string,patch:OriginalStudioShotPatch):OriginalStudioShotEdit{
  const {index,native}=source(document,shotId);
  if(!patch||typeof patch!=="object"||Array.isArray(patch)||Object.keys(patch).some(key=>!allowed.has(key)))invalid("该编辑尚无原生字段的无损映射，原分镜已保留","UNSUPPORTED_NATIVE_EDIT");
  const conflict=flatShotEditConflict(document.shots[index]!,patch);if(conflict)invalid(conflict.message,conflict.code);
  const before=native[index]!;
  // LC originally renders new inferred shots before exposing co. Preserve a
  // nonempty prompt exactly; initial empty snapshots use that same renderer.
  const structure=["sceneName","visual","dialogue"].some(key=>own(patch,key)&&patch[key as keyof OriginalStudioShotPatch]!==before[key]);
  const editable=before.prompt||!structure?before:{...before,prompt:renderStructuredPrompt(before,document.originalStoryboard!.template)};
  const updated=patchOriginalShot<LaomaPersistedShot>(editable,clone(patch),{sceneAssets:document.assets.filter(asset=>asset.kind==="scene").map(asset=>clone(asset))});
  const changedFields=Object.keys(patch).filter(key=>patch[key as keyof OriginalStudioShotPatch]!==before[key]);
  native[index]=updated;
  return materialize(document,index,native,changedFields,own(patch,"prompt")&&patch.prompt!==before.prompt);
}
/** Visible LC.uw → main.$y is intentionally different from Xu's structural
 * duration edit: it only changes this integer, preserving timeline/prompt/media. */
export function resizeOriginalStudioShot(document:StudioDocument,shotId:string,durationSeconds:number):OriginalStudioShotEdit{
  const {index,native}=source(document,shotId);
  if(!Number.isSafeInteger(durationSeconds)||durationSeconds<1||durationSeconds>300)throw Error("时长需为1–300秒的整数");
  const previous=native[index]!;native[index]={...previous,durationSeconds};
  // Do not re-project/re-time a duration-only operation: original $y does not
  // rewrite any display/native timeline field or complete prompt.
  const shots=clone(document.shots);shots[index]={...shots[index]!,durationSeconds};
  const originalState:OriginalStoryboardState={...clone(document.originalStoryboard!),currentShots:clone(native),editorFingerprint:originalEditorFingerprint(shots)};
  validateOriginalStoryboardState(originalState);
  return {shots,originalState,nativeShots:clone(native),editedShotId:shotId,changedFields:previous.durationSeconds===durationSeconds?[]:["durationSeconds"]};
}
