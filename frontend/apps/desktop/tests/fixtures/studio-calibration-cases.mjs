import {rawShot,project} from "./laoma-original-cases.mjs";
import {ORIGINAL_SHARED,renderStructuredPrompt} from "../../src/creation/laoma-kernel.js";
const clone=value=>JSON.parse(JSON.stringify(value));
export const calibrationBeforeState="林夏在客厅，姿态未知";
export const calibrationAfterState="林夏在客厅，姿态与持物未知";
export const calibrationReply=()=>JSON.stringify({changes:[{shot:1,reason:"只补清未明的状态",sourceRefs:[1],states:[{segment:1,start:calibrationAfterState,end:calibrationAfterState}]}],reviews:[]});
export function makeStudioCalibrationFixture({emptyStudio,parseScreenplay,projectOriginalShots,originalEditorFingerprint},{manual=false}={}) {
  const document=emptyStudio();document.script=project.scriptText;
  document.beats=parseScreenplay(document.script).beats;document.analysedScript=document.script;document.storyboardSourceScript=document.script;
  document.assets=[...project.characters.map(asset=>({...clone(asset),kind:"character"})),...project.scenes.map(asset=>({...clone(asset),kind:"scene"}))];
  document.settings.inference={template:"标准分镜",preferredDuration:15,stateReviewMode:"same"};
  const shot=rawShot();Object.assign(shot,{id:"shot-1",imageUrl:"/native.png",videoTaskId:"real-upstream-video",nativeEvidence:{sourceOrder:[3,1,2],text:"未知原生字段逐字保留"}});
  shot.visual=ORIGINAL_SHARED.Sn;shot.timeline[0].action=ORIGINAL_SHARED.Sn;
  Object.assign(shot.timeline[0].continuityState,{start:calibrationBeforeState,end:calibrationBeforeState});
  Object.assign(shot.structuredPrompt,{sceneState:calibrationBeforeState,continuity:calibrationBeforeState});
  shot.prompt=renderStructuredPrompt(shot,"标准分镜")+(manual?"\n  手工完整提示词\n保留每个标点！  ":"");
  const native=[shot];document.shots=projectOriginalShots(document,native,["shot-1"]);
  Object.assign(document.shots[0],{imageUrl:"/controlled.png",imageCandidateId:17,videoUrl:"/controlled.mp4",videoCandidateId:18,
    firstFrameAssetId:19,firstFrameUrl:"/first.png",firstFrameSignature:"a".repeat(64),firstFrameSignatureVersion:2,firstFrameSource:"MANUAL"});
  if(manual)document.shots[0].promptOverride=true;
  document.originalStoryboard={version:1,sourceScript:document.script,sourceRevision:3,template:"标准分镜",responseText:"原始模型回复逐字保留",
    rawShots:clone(native),packed:{version:1,durationSeconds:15,rawShots:clone(native),shots:clone(native)},shotIds:["shot-1"],editorFingerprint:originalEditorFingerprint(document.shots)};
  return document;
}
