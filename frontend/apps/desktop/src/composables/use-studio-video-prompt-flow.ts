import { onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage, getToken } from "@/api/http";
import type { StudioDocument } from "@/creation/studio-document";
import { studioVideoPromptIsCurrent, videoPromptSourceKey } from "@/creation/studio-video-prompt-source";
import { assertStudioVideoReferences } from "@/creation/studio-video-references";
import { assertStudioVideoTiming } from "@/creation/studio-video-input";
import { videoSettings } from "@/creation/laoma-video-settings";
import type { StudioAiController } from "./use-studio-ai";
import { studioUsesPreviousTail } from "./use-studio-shot-generation";
import type { CanvasCandidate } from "@/types/creative";
import { usableStudioCandidate } from "@/creation/studio-candidate-links";

interface Options {
  ownerId:Readonly<Ref<number|null>>; projectId:Readonly<Ref<number|null>>;
  document:Readonly<Ref<StudioDocument>>; ai:StudioAiController;
  maxDurationSeconds?:Readonly<Ref<number|undefined>>;
  videos?(): Record<string, CanvasCandidate>;
  onError?(message:string):void;
}

/** Match queue admission: an undelivered predecessor also needs authored prose
 * and references before a request can start from a later continuous shot. */
export function studioVideoPromptTargets(document:StudioDocument,ids:string[],videos:Record<string,CanvasCandidate>):string[]{
  const selected=new Set(ids);
  for(const id of ids){
    let position=document.shots.findIndex(shot=>shot.id===id);
    while(position>0&&studioUsesPreviousTail(document,document.shots[position]!.id)){
      const previous=document.shots[position-1]!,video=videos[previous.id];
      if (video?.kind === "VIDEO" && usableStudioCandidate(video)) break;
      selected.add(previous.id);position--;
    }
  }
  return document.shots.filter(shot=>selected.has(shot.id)).map(shot=>shot.id);
}

/** A video action first prepares prose from completed shots, then its caller
 * starts media. AI receipts own persistence; reloading only recovers that task. */
export function useStudioVideoPromptFlow(options:Options) {
  const running=ref(false),status=ref("");
  let disposed=false,intent=0,stopWaiting:(()=>void)|undefined,pending:Promise<boolean>|null=null;
  function report(message:string){status.value=message;options.onError?.(message);}
  async function run(ids:string[],force:boolean,forVideo:boolean):Promise<boolean>{
    const owner=options.ownerId.value,project=options.projectId.value,token=getToken(),attemptIntent=intent;
    const current=()=>!disposed&&attemptIntent===intent&&owner===options.ownerId.value&&project===options.projectId.value&&token===getToken();
    if(!owner||!project){report("请先保存当前项目，再生成视频提示词");return false;}
    const chosen=new Set(ids),shots=options.document.value.shots.filter(shot=>chosen.has(shot.id));
    if(!shots.length||shots.length!==ids.length||shots.length>300){report("请选择有效且不重复的镜头");return false;}
    try{
      for(const shot of shots)assertStudioVideoTiming(shot,forVideo?Math.min(30,options.maxDurationSeconds?.value??30):30);
      if(forVideo)assertStudioVideoReferences(options.document.value,shots);
      const referenceMode=videoSettings(options.document.value.settings.video).referenceMode;
      const planReady=(shot:typeof shots[number])=>studioVideoPromptIsCurrent(options.document.value,shot);
      const targets=shots.filter(shot=>!shot.promptOverride&&(force||!planReady(shot)));
      if(!targets.length)return true;
      const source=new Map(targets.map(shot=>[shot.id,videoPromptSourceKey(options.document.value,shot)]));
      const sourceCurrent=()=>{try{return current()&&videoSettings(options.document.value.settings.video).referenceMode===referenceMode&&targets.every(shot=>{
        const now=options.document.value.shots.find(item=>item.id===shot.id);
        return now&&!now.promptOverride&&source.get(shot.id)===videoPromptSourceKey(options.document.value,now);
      });}catch{return false;}};
      status.value="正在根据分镜判断首帧并编写视频提示词";
      await options.ai.show("VIDEO_PROMPT",targets.map(shot=>shot.id),{background:true});
      if(!sourceCurrent())throw Error("镜头或设定已变化，请按当前分镜重新生成视频提示词");
      if(!options.ai.activeJob.value){
        if(!options.ai.canStart.value){options.ai.reveal();throw Error(options.ai.error.value||"请先在任务设置中选择可用文字模型");}
        await options.ai.start();
        if(!current())return false;
      }
      const job=options.ai.activeJob.value;
      if(!job||job.operation!=="VIDEO_PROMPT"||job.projectId!==project
        ||JSON.stringify(job.targetShots?.map(shot=>shot.id))!==JSON.stringify(targets.map(shot=>shot.id)))
        throw Error(options.ai.error.value||"请先核实已有AI任务，再生成本次视频提示词");
      const taskId=job.taskId;
      return await new Promise<boolean>(resolve=>{
        let ended=false,applying=false,stopWatch:(()=>void)|undefined;
        const finish=(success:boolean)=>{if(ended)return;ended=true;stopWatch?.();stopWaiting=undefined;resolve(success);};
        stopWaiting=()=>finish(false);
        const inspect=async()=>{
          if(ended||applying)return;
          if(!current()){finish(false);return;}
          const active=options.ai.activeJob.value;
          if(!active||active.taskId!==taskId){report("当前AI任务已切换，原视频提示词任务保留");finish(false);return;}
          if(["FAILED","CANCELLED"].includes(active.status)){report(active.errorMessage||"视频提示词尚未生成，请查看原任务");finish(false);return;}
          if(active.status!=="SUCCEEDED")return;
          if(options.ai.appliedTaskIds.value.has(taskId)){
            if(targets.every(shot=>{const now=options.document.value.shots.find(item=>item.id===shot.id);return now&&planReady(now);})){
              status.value="视频提示词已完成，正在准备图片驱动视频";finish(true);
            }else{report("本次结果缺少当前镜头的首帧决策或来源已变化，请重新编写视频提示词");finish(false);}
            return;
          }
          if(!sourceCurrent()){report("镜头或设定已变化，原视频提示词结果已保留");finish(false);return;}
          if(options.ai.preparingResult.value||options.ai.applying.value)return;
          if(!options.ai.canApply.value){if(options.ai.resultError.value){report(options.ai.resultError.value);finish(false);}return;}
          applying=true;
          try{
            if(!await options.ai.applyResult()){report(options.ai.error.value||options.ai.resultError.value||"视频提示词尚不可应用");finish(false);}
          }catch(cause){report(errorMessage(cause));finish(false);
          }finally{applying=false;}
          if(!ended)void inspect();
        };
        stopWatch=watch([options.ai.activeJob,options.ai.applying,options.ai.preparingResult,options.ai.canApply,
          options.ai.resultError,options.ai.appliedTaskIds,options.ownerId,options.projectId],()=>{void inspect();},{deep:true});
        void inspect();
      });
    }catch(cause){if(current())report(errorMessage(cause));return false;}
  }
  async function prepareSelection(ids: string[], force: boolean, forVideo: boolean): Promise<boolean> {
    if (!forVideo || !options.videos || !ids.length || new Set(ids).size !== ids.length
      || !ids.every(id => options.document.value.shots.some(shot => shot.id === id))) return run(ids, force, forVideo);
    const owner = options.ownerId.value, project = options.projectId.value, token = getToken(), selectionIntent = intent;
    const current = () => !disposed && intent === selectionIntent && owner === options.ownerId.value
      && project === options.projectId.value && token === getToken();
    const prepared = new Set<string>();
    while (current()) {
      const targets = studioVideoPromptTargets(options.document.value, ids, options.videos()).filter(id => !prepared.has(id));
      if (!targets.length) return prepared.size > 0 && ids.every(id => options.document.value.shots.some(shot => shot.id === id));
      if (!await run(targets, force, true) || !current()) return false;
      for (const id of targets) prepared.add(id);
      // Recompute predecessors after the AI has decided whether each shot needs a still.
    }
    return false;
  }
  function prepare(ids:string[],request:{force?:boolean;forVideo?:boolean}={}):Promise<boolean>{
    if(pending)return Promise.resolve(false);
    running.value=true;
    const attempt=prepareSelection(ids,request.force===true,request.forVideo!==false).finally(()=>{if(pending===attempt){pending=null;running.value=false;}});
    pending=attempt;return attempt;
  }
  function stop(){intent++;stopWaiting?.();status.value="视频提示词任务继续在后台核实，后续视频生成已停止";}
  onScopeDispose(()=>{disposed=true;stopWaiting?.();});
  return{running,status,prepare,stop};
}
