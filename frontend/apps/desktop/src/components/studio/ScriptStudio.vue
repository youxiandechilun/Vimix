<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import StylePresetPicker from "./StylePresetPicker.vue";
import { SCRIPT_STYLE_PRESETS, LEGACY_SCRIPT_STYLE_PRESETS, CUSTOM_SCRIPT_STYLE_VALUE } from "@/creation/visual-presets";
const props = withDefaults(defineProps<{ script: string; visualStyle: string; beatCount: number; characterCount: number; sceneCount: number; warnings: string[]; stale: boolean; aiEnabled?: boolean; aiBusy?: boolean; setupRunning?:boolean; setupPending?:boolean; setupStatus?:string;
  targetDurationSeconds?:number|null; timingLocked?:boolean }>(), { aiEnabled: false, aiBusy: false });
const emit = defineEmits<{ "update:script": [value: string]; "update:visualStyle": [value: string]; analyse: []; "ai-analyse": []; next: []; sample: []; setup:[]; "setup-resume":[]; "setup-stop":[]; "save-target-duration":[seconds:number] }>();
const targetDurationInput=ref("");
const enteredTarget=computed(()=>Number(targetDurationInput.value));
const canSaveTarget=computed(()=>!!props.script.trim()&&!props.timingLocked&&Number.isFinite(enteredTarget.value)
  &&enteredTarget.value>=1&&enteredTarget.value<=3600&&enteredTarget.value!==props.targetDurationSeconds);
watch(()=>props.targetDurationSeconds,value=>{targetDurationInput.value=value==null?"":String(value);},{immediate:true});
function saveTargetDuration(){if(canSaveTarget.value)emit("save-target-duration",enteredTarget.value);}
const customInput = ref<HTMLTextAreaElement | null>(null), customMode = ref(false);
const legacySelected = computed(() => LEGACY_SCRIPT_STYLE_PRESETS.some(style => style.value === props.visualStyle));
watch(() => props.visualStyle, value => { customMode.value = !SCRIPT_STYLE_PRESETS.some(style => style.value === value && style.key !== "custom") && !LEGACY_SCRIPT_STYLE_PRESETS.some(style => style.value === value); }, { immediate: true });
async function pickStyle(value: string) {
  if (value === CUSTOM_SCRIPT_STYLE_VALUE) { customMode.value = true; await nextTick(); customInput.value?.focus(); return; }
  customMode.value = false; emit("update:visualStyle", value);
}
const upload = ref<HTMLInputElement | null>(null), error = ref("");
const imported=ref<string|null>(null), importing=ref(false);let mounted=true,importRevision=0;
onBeforeUnmount(()=>{mounted=false;importRevision++;});
async function importScript(event: Event) {
  const input=event.target as HTMLInputElement,file = input.files?.[0]; if (!file) return;const version=++importRevision;importing.value=true;imported.value=null;error.value="";
  try { if (!/\.(txt|md)$/i.test(file.name) || file.size > 5 * 1024 * 1024) throw Error("请选择不超过 5 MiB 的 TXT 或 Markdown 文件");
    const value = (await file.text()).replace(/^\uFEFF/, ""); if (value.length > 50000) throw Error("剧本文字超过 50000 字符，请分集导入");
    if(!mounted||version!==importRevision)return;if(props.script.trim()&&value!==props.script)imported.value=value;else emit("update:script", value); error.value = "";
  } catch (cause) { if(mounted&&version===importRevision)error.value = cause instanceof Error ? cause.message : "无法读取文件"; }
  finally { input.value="";if(mounted&&version===importRevision)importing.value=false; }
}
function replaceScript(){if(imported.value!==null)emit("update:script",imported.value);imported.value=null;}
</script>

<template>
  <ContentTransition class="script-layout" :view-key="`${customMode}:${legacySelected}`" preserve fill>
  <div class="script-studio">
    <section class="script-sheet">
      <header class="sheet-toolbar"><div><h2>先写下你的故事</h2></div><div class="row"><button class="btn sm" @click="emit('sample')">载入示例</button><button class="btn sm" @click="upload?.click()"><VIcon name="upload" :size="15" />导入剧本</button></div></header>
      <p v-if="error" class="error import-error" role="alert">{{ error }}</p>
      <input ref="upload" type="file" accept=".txt,.md,text/plain,text/markdown" class="sr-only" @change="importScript" />
      <textarea :value="script" maxlength="50000" class="script-input" aria-label="剧本文本" placeholder="【场景：雨夜的咖啡店】&#10;林夏：你真的决定离开了吗？&#10;陈默：等雨停了，我就走。&#10;林夏把一封信放在桌上。&#10;&#10;按场景与角色对白分行，故事就从这里开始。" @input="error='';emit('update:script', ($event.target as HTMLTextAreaElement).value)" />
      <footer><span>{{ script.length.toLocaleString() }} / 50,000 字符</span><span>TXT / Markdown · 最多 5 MiB</span></footer>
    </section>
    <aside class="script-guide">
      <div class="guide-scroll">
      <form v-if="targetDurationSeconds !== undefined && script.trim()" class="film-target" @submit.prevent="saveTargetDuration">
        <label class="field"><span>全片目标时长（秒）</span><input :value="targetDurationInput" type="number" min="1" max="3600" step="any" class="input" aria-label="全片目标时长" :disabled="timingLocked" @input="targetDurationInput=($event.target as HTMLInputElement).value" /></label>
        <button type="submit" class="btn sm" :disabled="!canSaveTarget">保存目标时长</button>
      </form>
      <div class="script-style-presets"><h3>画面风格</h3><p class="current-style">当前风格：{{ visualStyle || '待填写' }}</p><StylePresetPicker :model-value="customMode ? CUSTOM_SCRIPT_STYLE_VALUE : visualStyle" :presets="SCRIPT_STYLE_PRESETS" @update:model-value="pickStyle" /><details class="legacy-styles" :open="legacySelected"><summary>更多风格</summary><StylePresetPicker :model-value="visualStyle" :presets="LEGACY_SCRIPT_STYLE_PRESETS" label="原有风格" @update:model-value="pickStyle" /></details><label class="field custom-style-field"><span>自定义风格要求</span><textarea ref="customInput" class="input" :value="visualStyle" rows="3" maxlength="2000" aria-label="自定义剧本视觉风格" placeholder="填写视觉材质、配色、表现媒介与画面要求…" @input="emit('update:visualStyle',($event.target as HTMLTextAreaElement).value)" /></label></div>
      <div v-if="beatCount" class="analysis-stats"><div><strong>{{ beatCount }}</strong><span>原文段落</span></div><div><strong>{{ characterCount }}</strong><span>人物</span></div><div><strong>{{ sceneCount }}</strong><span>场景</span></div></div>
      <p v-if="stale" class="notice"><VIcon name="info" :size="15" />剧本有新修改，请重新识别后编排分镜。</p>
      <p v-for="warning in warnings" :key="warning" class="notice">{{ warning }}</p>
      </div>
      <div class="guide-actions"><button type="button" class="btn primary lg" :disabled="!script.trim() || setupRunning || importing || imported!==null || !!error" @click="emit('next')">{{ importing ? '正在读取剧本…' : '下一步' }}<VIcon name="arrow-right" :size="16" /></button></div>
    </aside>
    <ModalDialog :open="imported!==null" title="替换当前剧本" @close="imported=null"><p>导入的文本会替换当前剧本。点击下一步将同步角色、场景与物品，移除新剧本未使用的旧设定。仍使用的设定会保留已上传图片；原有分镜需要按新剧本重新编排。</p><template #footer><button type="button" class="btn" @click="imported=null">取消</button><button type="button" class="btn primary" @click="replaceScript">替换剧本文本</button></template></ModalDialog>
  </div>
  </ContentTransition>
</template>

<style scoped>
.film-target{display:flex;align-items:end;gap:8px}.film-target .field{min-width:0;flex:1}.film-target .btn{flex:none;white-space:nowrap}
/* 承接内容区的确定高度，避免过渡容器随长列表撑开，导致滚动区被外层裁切。 */
.script-layout{height:100%;overflow:hidden}.script-studio{display:grid;grid-template-columns:minmax(0,1fr) 300px;grid-template-rows:minmax(0,1fr);gap:24px;flex:1;height:100%;min-height:0;padding:24px 28px;overflow:hidden}.script-sheet{min-height:0;display:flex;flex-direction:column;border:1px solid var(--border);border-radius:16px;background:var(--surface);overflow:hidden}.sheet-toolbar{display:flex;justify-content:space-between;align-items:center;padding:24px 26px 18px;gap:16px}.eyebrow{font-size:11px;font-weight:600;letter-spacing:1.6px;color:var(--faint)}h2{font-size:22px;font-weight:550;margin:9px 0 0;letter-spacing:-.5px}.script-input{flex:1;min-height:260px;width:100%;resize:none;border:0;outline:none;background:transparent;padding:10px 28px 24px;font-size:15px;line-height:2.2;color:var(--text)}.script-input::placeholder{color:var(--faint)}footer{display:flex;justify-content:space-between;padding:13px 25px;border-top:1px solid var(--border);font-size:12px;color:var(--faint)}.script-guide{min-height:0;overflow:auto;display:flex;flex-direction:column;gap:25px;padding:6px 0}h3{font-size:17px;line-height:1.6;font-weight:500;margin:10px 0 23px}.field{font-size:12px;color:var(--muted)}.field .input{font-size:13px;margin-top:5px}.guide-block{padding-top:20px;border-top:1px solid var(--border)}h4{font-size:13px;font-weight:550;margin:0 0 10px}p{font-size:12px;line-height:1.9;color:var(--muted);margin:9px 0}code{font:12px var(--font);background:var(--primary-soft);padding:2px 5px;border-radius:4px}.analysis-stats{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;padding:16px 0;border-block:1px solid var(--border)}.analysis-stats div{display:flex;flex-direction:column;gap:6px}.analysis-stats strong{font-size:23px;font-weight:500}.analysis-stats span{font-size:12px;color:var(--faint)}.guide-actions{margin-top:auto;display:flex;flex-direction:column;gap:10px}.guide-actions>span{font-size:11px;color:var(--faint);text-align:center}.notice{color:var(--warning);display:flex;gap:6px}.error{color:var(--danger)}.import-error{margin:0 26px 10px}@media(max-width:1100px){.script-studio{grid-template-columns:minmax(0,1fr) 250px;padding:18px;gap:18px}}@media(max-width:850px){.script-studio{grid-template-columns:1fr;grid-template-rows:auto auto;align-content:start;overflow:auto}.script-sheet{min-height:440px}.script-guide{overflow:visible}.guide-actions{margin-top:0}}
.script-guide{overflow:hidden;gap:0;padding:0}.guide-scroll{min-height:0;flex:1;overflow:auto;overscroll-behavior-y:contain;display:flex;flex-direction:column;gap:23px;padding:6px 0 20px}.guide-scroll>*{flex-shrink:0}.guide-actions{flex:none;margin-top:0;padding:15px 0 0;border-top:1px solid var(--border);background:var(--surface);gap:9px}.guide-actions>.btn{font-size:12px;justify-content:center}.guide-actions>.btn.lg{font-size:12px;padding:13px 10px}.guide-actions>span{font-size:10px;line-height:1.7}.script-style-presets :deep(.custom-style){display:none}.current-style{font-size:11px;line-height:1.8;white-space:pre-wrap;overflow-wrap:anywhere;margin:-9px 0 15px}.style-summary{font-size:11px;color:var(--faint);margin:10px 0 0}.legacy-styles{margin-top:20px}.legacy-styles summary{font-size:11px;line-height:1.8;color:var(--faint);cursor:pointer;margin-bottom:13px}.custom-style-field{margin-top:21px;gap:7px}.custom-style-field small{font-size:10px;line-height:1.8;color:var(--faint)}@media(max-width:850px){.script-guide,.guide-scroll{overflow:visible}.guide-scroll{flex:none}.guide-actions{margin-top:5px}}
</style>
