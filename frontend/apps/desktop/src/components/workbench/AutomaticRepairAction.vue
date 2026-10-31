<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from "vue";
import { workbenchApi } from "@/api/modules";
import { ApiError, errorMessage, getToken } from "@/api/http";
import type { AutomaticRepairStatus, TaskView } from "@/types/content";
import { terminalQualityPause } from "@/utils/generation-guard";

const props=withDefaults(defineProps<{task:TaskView;pollIntervalMs?:number}>(),{pollIntervalMs:2000});
const emit=defineEmits<{changed:[];viewTask:[id:number]}>();
const status=ref<AutomaticRepairStatus|null>(null),loading=ref(false),starting=ref(false),uncertain=ref(false),error=ref("");
let epoch=0,disposed=false,timer:ReturnType<typeof setTimeout>|undefined;
const eligible=computed(()=>terminalQualityPause(props.task));
const activeStates=new Set(["WATCHING","PLANNING","SUBMITTING","GENERATING"]);
const startableStates=new Set(["READY","NEEDS_CONFIRMATION"]);
const states=new Set(["READY","WATCHING","PLANNING","SUBMITTING","GENERATING","SUCCEEDED","FAILED","NEEDS_CONFIRMATION","NOT_NEEDED"]);
const active=computed(()=>!!status.value&&activeStates.has(status.value.state));
const canStart=computed(()=>!!status.value&&status.value.canStart&&startableStates.has(status.value.state));
const label=computed(()=>uncertain.value?"正在核实原修复请求":loading.value&&!status.value?"正在核实修复条件":({
  READY:"可由AI修复并继续",WATCHING:"正在核实原任务结果",PLANNING:"AI正在修复方案",SUBMITTING:"正在准备修复后的生成任务",
  GENERATING:"正在按修复方案继续生成",SUCCEEDED:"AI修复与生成已完成",FAILED:"AI修复未完成，已生成结果保留",
  NEEDS_CONFIRMATION:"自动修复已暂停，需要重新确认",NOT_NEEDED:"原任务无需修复",
} as Record<string,string>)[status.value?.state??""]??"");
const target=computed(()=>status.value?.composeTaskId??status.value?.generationTaskId??status.value?.planTaskId??null);
function maxValue(value:unknown):string|null {
  if(typeof value==="number")return Number.isSafeInteger(value)&&value>0?String(value):null;
  return typeof value==="string"&&/^[1-9]\d{0,18}$/.test(value)?value:null;
}
function checked(value:AutomaticRepairStatus):AutomaticRepairStatus{
  if(!value||value.sourceTaskId!==props.task.id||!states.has(value.state)||typeof value.canStart!=="boolean"
    ||!maxValue(value.maxMicro)||[value.planTaskId,value.correctedPlanId,value.generationTaskId,value.composeTaskId].some(id=>id!==null&&id!==undefined&&(!Number.isSafeInteger(id)||id<1)))
    throw Error("修复状态与当前任务不一致，未提交新请求");
  return value;
}
const current=()=>{const version=epoch,id=props.task.id,token=getToken();return()=>!disposed&&version===epoch&&id===props.task.id&&token===getToken();};
function schedule(){if(timer)clearTimeout(timer);timer=setTimeout(()=>void refresh(),props.pollIntervalMs);}
function receive(value:AutomaticRepairStatus){const previous=status.value?.state;status.value=checked(value);uncertain.value=false;error.value="";
  if(activeStates.has(value.state))schedule();
  if(value.state!==previous&&["SUCCEEDED","FAILED","NEEDS_CONFIRMATION"].includes(value.state))emit("changed");
}
async function refresh(){
  if(loading.value||starting.value||!eligible.value)return;
  const check=current();loading.value=true;
  try{const value=await workbenchApi.automaticRepair(props.task.id);if(check())receive(value);}
  catch(cause){if(check()){error.value=errorMessage(cause);if(active.value||uncertain.value)schedule();}}
  finally{if(check())loading.value=false;}
}
async function start(){
  if(starting.value||loading.value||uncertain.value||!eligible.value)return;
  const check=current();let submitted=false;starting.value=true;error.value="";
  try{
    const latest=checked(await workbenchApi.automaticRepair(props.task.id));if(!check())return;receive(latest);
    if(!latest.canStart||!startableStates.has(latest.state))return;
    const maximum=maxValue(latest.maxMicro);if(!maximum)throw Error("原确认额度不可读取，未提交新请求");
    submitted=true;const value=await workbenchApi.startAutomaticRepair(props.task.id,maximum);if(check()){receive(value);emit("changed");}
  }catch(cause){if(check()){error.value=errorMessage(cause);
    uncertain.value=submitted&&!(cause instanceof ApiError&&cause.status>=400&&cause.status<500&&![408,429].includes(cause.status));
    if(uncertain.value)schedule();}}
  finally{if(check())starting.value=false;}
}
watch([()=>props.task.id,eligible],()=>{epoch++;if(timer)clearTimeout(timer);status.value=null;loading.value=false;starting.value=false;uncertain.value=false;error.value="";if(eligible.value)void refresh();},{immediate:true});
onScopeDispose(()=>{disposed=true;epoch++;if(timer)clearTimeout(timer);});
</script>

<template>
  <div v-if="eligible" class="automatic-repair-action" aria-label="AI自动修复进度">
    <button v-if="!status || status.state==='READY' || canStart" type="button" class="btn primary" :disabled="loading||starting||uncertain||!!status&&!canStart" @click="start">{{ starting ? '正在提交修复…' : 'AI修复并继续' }}</button>
    <span v-if="label" class="repair-state" role="status">{{ label }}</span>
    <button v-if="target" class="link-btn" type="button" @click="emit('viewTask',target)">{{ status?.composeTaskId ? '查看成片任务' : '查看修复任务' }}</button>
    <p v-if="error||status?.errorMessage" class="repair-error" role="alert">{{ error||status?.errorMessage }}</p>
  </div>
</template>

<style scoped>
.automatic-repair-action{display:flex;align-items:center;flex-wrap:wrap;gap:9px;font-size:12px;min-width:0}.repair-state{color:var(--muted);line-height:1.7}.repair-error{flex-basis:100%;margin:0;color:var(--danger);line-height:1.7}.link-btn{font-size:12px}
</style>
