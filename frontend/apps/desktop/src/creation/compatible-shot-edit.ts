import { attachCompatibleStoryboardState } from "./compatible-storyboard";
import { originalEditorFingerprint, originalProjectionCurrent, validateOriginalStoryboardState } from "./original-storyboard-state";
import { flatShotEditConflict } from "./shot-edit-conflict";
import { splitCreationShot } from "./shot-editing";
import { speechDurationTicks, type LaomaRawShot } from "./laoma-kernel.js";
import { readStudio, type StudioDocument } from "./studio-document";
import type { CreationShot } from "./types";

const clone=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
const semantic=(shot:CreationShot)=>originalEditorFingerprint([{...shot,order:0}]);
const fields=new Set(["title","sceneName","visual","dialogue","prompt","promptOverride","firstFramePrompt","shotSize","camera","cameraPosition","characters","characterLooks","startState","endState","timeline","sourceBeatIds","transition","linkedAssetIds","excludedAssetIds","durationSeconds"]);

/** Keep original model evidence immutable while adding missing authoring operations.
 * This implementation is explicitly marked as Vimix compatibility work. */
export function replaceCompatibleStudioShots(document:StudioDocument,rows:CreationShot[],operation="LOCAL_EDIT",nativeSourceShotIds?:Record<string,string>):StudioDocument {
  readStudio(document);
  const previous=document.originalStoryboard;
  if(previous&&!originalProjectionCurrent(document))throw Error("当前镜头与保存快照不一致，请先核对草稿");
  if(previous&&originalEditorFingerprint(document.shots)===originalEditorFingerprint(rows))return readStudio({...document,shots:clone(rows)});
  const result=attachCompatibleStoryboardState(document,clone(rows),{sourceRevision:Math.max(1,previous?.sourceRevision??1),operation,requireCompleteCoverage:false,nativeSourceShotIds});
  if(!previous)return readStudio({...document,...result,storyboardSourceScript:document.script});
  const native=result.originalStoryboard.currentShots??result.originalStoryboard.packed.shots;
  const oldNative=previous.currentShots??previous.packed.shots;
  const currentShots=native.map((shot,index)=>{
    const next=result.shots[index]!,oldIndex=previous.shotIds.indexOf(next.id),old=document.shots[oldIndex],base=oldNative[oldIndex];
    if(base&&old&&semantic(old)===semantic(next))return {...clone(base),id:next.id};
    const current:LaomaRawShot={...(base?clone(base):{}),...clone(shot),id:next.id};
    if(next.firstFramePrompt===undefined)delete current.firstFramePrompt;
    return current;
  });
  const state={...clone(previous),provenance:"VIMIX_COMPAT" as const,currentShots,
    shotIds:result.shots.map(shot=>shot.id),editorFingerprint:originalEditorFingerprint(result.shots)};
  validateOriginalStoryboardState(state);
  return readStudio({...document,shots:result.shots,storyboardGroups:result.storyboardGroups,originalStoryboard:state});
}

export function patchCompatibleStudioShot(document:StudioDocument,id:string,patch:Partial<CreationShot>):StudioDocument {
  const old=document.shots.find(shot=>shot.id===id);
  if(!old)throw Error("当前镜头已不存在");
  if(Object.keys(patch).some(field=>!fields.has(field)))throw Error("不支持修改该镜头字段");
  const conflict=flatShotEditConflict(old,patch);if(conflict)throw Error(conflict.message);
  const next={...clone(old),...clone(patch)};
  if((Object.hasOwn(patch,"timeline")||Object.hasOwn(patch,"durationSeconds"))&&next.timeline.some(beat=>beat.dialogue&&speechDurationTicks(beat.dialogue)>Math.round((beat.endSeconds-beat.startSeconds)*10)))
    throw Error("对白超出可说时长，请增加时间或拆分镜头，原内容未修改");
  if(Object.hasOwn(patch,"prompt"))next.promptOverride=true;
  return replaceCompatibleStudioShots(document,document.shots.map(shot=>shot.id===id?next:shot));
}

/** Explicitly return to generated structure; the Page saves the previous draft as its undo snapshot. */
export function restoreCompatibleStudioPrompt(document:StudioDocument,id:string):StudioDocument {
  if(!document.shots.some(shot=>shot.id===id))throw Error("当前镜头已不存在");
  return replaceCompatibleStudioShots(document,document.shots.map(shot=>shot.id===id?{...shot,prompt:undefined,promptOverride:false}:shot),"LOCAL_RESTORE_PROMPT");
}

export function moveCompatibleStudioShot(document:StudioDocument,id:string,offset:number):StudioDocument {
  if(!Number.isSafeInteger(offset))throw Error("镜头位置无效");
  const rows=clone(document.shots),from=rows.findIndex(shot=>shot.id===id),to=from+offset;
  if(from<0||to<0||to>=rows.length)throw Error("镜头已到边界");
  const [shot]=rows.splice(from,1);rows.splice(to,0,shot!);
  return replaceCompatibleStudioShots(document,rows.map((shot,index)=>({...shot,order:index+1})),"LOCAL_MOVE");
}

export function splitCompatibleStudioShot(document:StudioDocument,id:string):{document:StudioDocument;selectedId:string} {
  const old=document.shots.find(shot=>shot.id===id);if(!old)throw Error("当前镜头已不存在");
  if(old.promptOverride)throw Error("完整提示词已有手工修改，请先保留手写内容再拆分结构");
  const boundary=old.timeline.map(beat=>beat.endSeconds).filter(value=>Number.isInteger(value)&&value>=1&&value<=old.durationSeconds-1)
    .sort((a,b)=>Math.abs(a-old.durationSeconds/2)-Math.abs(b-old.durationSeconds/2))[0]??Math.floor(old.durationSeconds/2);
  const pieces=splitCreationShot(old,boundary);
  for(const piece of pieces)piece.timeline=piece.timeline.map(beat=>beat.sourceBeatId?beat:{...beat,sourceStart:0,sourceEnd:0});
  const rows=document.shots.flatMap(shot=>shot.id===id?pieces:[shot]).map((shot,index)=>({...shot,order:index+1}));
  if(rows.length>300)throw Error("最多保存300条分镜");
  return {document:replaceCompatibleStudioShots(document,rows,"LOCAL_SPLIT",{[pieces[1].id]:old.id}),selectedId:pieces[1].id};
}

export function deleteCompatibleStudioShot(document:StudioDocument,id:string):{document:StudioDocument;selectedId:string} {
  const index=document.shots.findIndex(shot=>shot.id===id);if(index<0)throw Error("当前镜头已不存在");
  const rows=document.shots.filter(shot=>shot.id!==id).map((shot,index)=>({...shot,order:index+1}));
  return {document:replaceCompatibleStudioShots(document,rows,"LOCAL_DELETE"),selectedId:rows[Math.min(index,rows.length-1)]?.id??""};
}
