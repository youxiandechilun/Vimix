import type { StudioAiJob } from "./studio-ai-result";

const MAX_TEXT=1200,MAX_REASONS=12;
function text(value:unknown):string {
  if(typeof value!=="string")return "";
  const cleaned=value.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/gu,"").trim();
  const characters=Array.from(cleaned.slice(0,MAX_TEXT*2+2));
  return characters.length>MAX_TEXT?characters.slice(0,MAX_TEXT).join("")+"…":cleaned;
}
function withoutBoilerplate(value:string):string {
  let previous:string;
  do{
    previous=value;
    value=value.replace(/[，,；;。\s]*(?:本轮)?已产生的(?:文字)?用量按实际结算[。.!！\s]*$/u,"")
      .replace(/[，,；;。\s]*(?:原草稿未修改|原稿未修改|现有草稿和分镜已保留)[。.!！\s]*$/u,"").trim();
  }while(value!==previous);
  return value;
}
const key=(value:string)=>withoutBoilerplate(value).replace(/^(?:第\s*\d+\s*镜(?:头)?|镜头\s*\d+)[：:\s]*/u,"")
  .replace(/[。.!！\s]+$/u,"").replace(/\s+/gu," ");
const generic=(value:string)=>/^(?:模型(?:创作)?结果未通过结构或原文校验|(?:分镜|剧本|视频提示词|推荐设定)结果未通过校验|本轮文字任务未完成|AI任务失败)$/u.test(key(value));

export function studioInvalidResultHeading(operation?:string):string {
  const subject=operation==="SCRIPT_CREATE"?"剧本":operation==="VIDEO_PROMPT"?"视频提示词":operation==="SCRIPT_RECOMMEND"?"推荐设定":"分镜";
  return `${subject}结果未通过校验`;
}

/** A model's warning can explain its response, but only a validation failure establishes a timing issue. */
export function studioStoryboardTimingIssue(job:StudioAiJob|null|undefined):string {
  if(job?.status!=="FAILED"||job.errorCode!=="STUDIO_RESULT_INVALID"
    ||!["STORYBOARD","STORYBOARD_REGENERATE","ORIGINAL_STORYBOARD"].includes(job.operation))return "";
  const diagnostic=(Array.isArray(job.result?.diagnostics)?job.result.diagnostics:[]).find(item=>item?.severity==="error"
    &&item.code==="COMPATIBLE_STORYBOARD_INVALID"&&["STORYBOARD_TOTAL_DURATION","STORYBOARD_DIALOGUE_CAPACITY"].includes(item.reasonCode??""));
  if(diagnostic?.reasonCode==="STORYBOARD_DIALOGUE_CAPACITY")return "本次分镜为原对白安排的时间不足。可以重新分配镜头时间，也可以编辑剧本与目标时长。";
  const totals=text(diagnostic?.message??job.errorMessage).match(/^分镜总时长为(\d+(?:\.\d+)?)秒，与目标成片总时长(\d+(?:\.\d+)?)秒不符/u);
  if(!totals)return "";
  return `模型给出的分镜合计 ${totals[1]} 秒，本次目标为 ${totals[2]} 秒。可以按当前目标重试，也可以编辑剧本与目标时长。`;
}

/** Display evidence only. Model warnings never drive recovery, retry or application. */
export function studioTaskFailureReasons(job:StudioAiJob|null|undefined,additional:readonly unknown[]=[]):string[] {
  const fallback=[job?.errorMessage,...additional].map(text).filter(Boolean),result=job?.result;
  const diagnostics=(Array.isArray(result?.diagnostics)?result.diagnostics.slice(0,100):[]).flatMap(item=>{
    if(!item||!["error","warning"].includes(item.severity))return [];
    const message=text(item.message);if(!message)return [];
    const shot=Number.isSafeInteger(item.shot)&&item.shot!>=1&&item.shot!<=300?item.shot:undefined;
    const prefix=shot&&!new RegExp(`^(?:第\\s*${shot}\\s*镜(?:头)?|镜头\\s*${shot})`,'u').test(message)?`第${shot}镜：`:"";
    const model=item.code==="MODEL_TIMING_WARNING";
    return[{body:message,plain:key(message),message:prefix+message,severity:model?"warning":item.severity,model}];
  }).sort((a,b)=>Number(a.severity!=="error")-Number(b.severity!=="error"));
  const specific=diagnostics.some(item=>item.severity==="error"&&!generic(item.body));
  const diagnosticBodies=new Set(diagnostics.map(item=>item.plain)),seen=new Set<string>(),reasons:string[]=[];
  const append=(message:string)=>{if(message&&!seen.has(message)){seen.add(message);reasons.push(message);}};
  for(const item of diagnostics){
    if(item.severity==="error"&&(!specific||!generic(item.body)))append(item.message);
  }
  for(const message of fallback){
    if(diagnosticBodies.has(key(message))||specific&&generic(message))continue;
    append(specific?withoutBoilerplate(message)||message:message);
  }
  for(const item of diagnostics)if(item.severity==="warning")append((item.model?"模型提示：":"")+item.message);
  // Warnings remain attributed model text. Duplicate diagnostic messages are
  // omitted, and no instruction inside a warning changes any task behavior.
  for(const warning of (Array.isArray(result?.warnings)?result.warnings.slice(0,100):[])){
    const message=text(warning);if(message&&!diagnosticBodies.has(key(message)))append("模型提示："+message);
  }
  const visible=reasons.slice(0,MAX_REASONS);
  if(reasons.length>MAX_REASONS)visible.push(`另有 ${reasons.length-MAX_REASONS} 条诊断未显示。`);
  if(result?.modelResponseTruncated===true)visible.push("原模型回复只保留了部分内容，无法据此还原完整回复。");
  return visible;
}
