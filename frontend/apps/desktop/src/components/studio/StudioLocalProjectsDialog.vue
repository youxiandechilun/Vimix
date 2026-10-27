<script setup lang="ts">
import { computed, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { useStudioLocalProjects } from "@/composables/use-studio-local-projects";
import type { StudioDocument } from "@/creation/studio-document";
const props=defineProps<{open:boolean;controller:ReturnType<typeof useStudioLocalProjects>;initialPane?:"projects"|"settings"}>();
const emit=defineEmits<{close:[];"restore-document":[document:StudioDocument]}>();
const local=props.controller,tab=ref<"works"|"settings">("works"),restoring=ref(false);
const recovery=computed(()=>local.draftRecovery.value),validSettings=computed(()=>!!local.directory.value&&Number.isInteger(local.concurrency.value)&&local.concurrency.value>=1&&local.concurrency.value<=6&&Number.isInteger(local.retryCount.value)&&local.retryCount.value>=0&&local.retryCount.value<=5);
watch(()=>[props.open,props.initialPane] as const,([open,pane])=>{if(open){tab.value=pane==="settings"?"settings":"works";void local.refresh();}},{immediate:true});
async function restore(apply:boolean){if(restoring.value)return;restoring.value=true;try{const document=await local.resolveDraftRecovery(apply);if(document)emit("restore-document",document);}finally{restoring.value=false;}}
function savedTime(value:string){const date=new Date(value);return Number.isFinite(date.getTime())?new Intl.DateTimeFormat("zh-CN",{month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit"}).format(date):value;}
</script>

<template>
  <ModalDialog :open="open && !recovery" title="本地作品" :width="820" @close="emit('close')">
    <nav class="tabs" aria-label="本地项目"><button class="tab" :class="{active:tab==='works'}" @click="tab='works'"><VIcon name="folder" :size="16" />本地作品</button><button class="tab" :class="{active:tab==='settings'}" @click="tab='settings'"><VIcon name="settings" :size="16" />保存设置</button></nav>
    <p v-if="!local.supported.value" class="error" role="alert">当前客户端尚未提供本地项目保存服务，请重启桌面客户端后重试。</p>
    <p v-if="local.error.value" class="error" role="alert">{{ local.error.value }}</p>
    <Transition name="local-fade" mode="out-in"><div :key="tab">
      <div v-if="tab==='settings'" class="settings">
        <label class="field"><span>项目保存位置</span><div class="path-row"><input class="input" readonly :value="local.directory.value" aria-label="项目保存位置" /><button class="btn" :disabled="local.saving.value || !local.supported.value" @click="local.chooseDirectory()">选择文件夹</button><button class="btn" :disabled="!local.directory.value || !local.supported.value" aria-label="打开项目保存位置" @click="local.openDirectory()"><VIcon name="folder" :size="17" /></button></div></label>
        <div class="columns"><label class="field"><span>同时下载数量</span><select v-model.number="local.concurrency.value" class="input" :disabled="local.saving.value" aria-label="同时下载数量"><option v-for="number in 6" :key="number" :value="number">{{ number }}</option></select></label><label class="field"><span>失败重试次数</span><select v-model.number="local.retryCount.value" class="input" :disabled="local.saving.value" aria-label="失败重试次数"><option v-for="number in [0,1,2,3,4,5]" :key="number" :value="number">{{ number }}</option></select></label></div>
      </div>
      <div v-else class="works">
        <div class="list-title"><h3>已保存作品 <span>{{ local.snapshots.value.length }}</span></h3><button class="btn ghost sm" :disabled="local.refreshing.value" @click="local.refresh()"><VIcon name="refresh" :size="14" />刷新</button></div>
        <section v-if="local.pending.value.length" aria-label="待完成的保存"><h3>待完成的保存</h3><article v-for="item in local.pending.value" :key="item.projectId" class="project-row"><VIcon name="folder" :size="24" /><div><strong>{{ item.title }}</strong><p v-if="local.saving.value && local.progress.value?.projectId===item.projectId" role="status">已保存 {{ local.progress.value.completed }}/{{ local.progress.value.total }} 份素材</p><p v-else>{{ savedTime(item.createdAt) }}</p></div><button class="btn sm" :disabled="local.saving.value || !validSettings" @click="local.saveLocal(item.projectId)">{{ local.saving.value && local.progress.value?.projectId===item.projectId ? '正在保存…' : '继续保存' }}</button></article></section>
        <p v-if="local.refreshing.value" class="empty" role="status">正在读取…</p>
        <div v-else-if="local.snapshots.value.length" class="project-list"><article v-for="item in local.snapshots.value" :key="item.projectId+item.revision" class="project-row"><VIcon name="folder" :size="24" /><div><strong>{{ item.title }}</strong><p>{{ item.shots }} 个分镜</p><details><summary>保存详情</summary><p class="version">版本：{{ item.revision }}</p></details></div><button class="btn sm" @click="local.openSnapshot(item)">打开作品</button></article></div>
        <p v-else-if="!local.pending.value.length" class="empty">暂无本地作品</p>
      </div>
    </div></Transition>
    <template #footer><span v-if="local.saving.value && local.progress.value" class="save-progress" role="status">已保存 {{ local.progress.value.completed }}/{{ local.progress.value.total }} 份素材</span><button class="btn" @click="emit('close')">关闭</button><button class="btn primary" :disabled="!local.supported.value || local.saving.value || !validSettings" @click="local.saveLocal()">{{ local.saving.value ? '正在保存…' : '保存到电脑' }}</button></template>
  </ModalDialog>
  <ModalDialog :open="!!recovery" title="发现本机未同步草稿" :width="560" @close="restore(false)">
    <div v-if="recovery" class="recovery"><strong>{{ recovery.title }}</strong><p>本机保存时间：{{ savedTime(recovery.savedAt) }}</p><p>恢复将替换当前项目的剧本、角色、场景、物品和分镜，并继续自动保存；当前稿会先保留为本机上一版草稿。</p><p v-if="local.error.value" class="error" role="alert">{{ local.error.value }}</p></div>
    <template #footer><button class="btn" :disabled="restoring" @click="restore(false)">打开已同步版本</button><button class="btn primary" :disabled="restoring" @click="restore(true)">{{ restoring ? '正在备份当前稿…' : '恢复本机草稿' }}</button></template>
  </ModalDialog>
</template>

<style scoped>
.tabs{display:flex;gap:20px;border-bottom:1px solid var(--border);margin:0 0 20px}.tab{display:flex;align-items:center;gap:7px;border:0;border-bottom:2px solid transparent;background:none;color:var(--muted);padding:12px 0;font-size:13px}.tab.active{color:var(--text);border-bottom-color:var(--text)}.settings{display:flex;flex-direction:column;gap:24px;padding:5px 0 16px}.field{display:flex;flex-direction:column;gap:10px;font-size:13px;color:var(--muted)}.path-row{display:flex;gap:10px;align-items:center}.path-row .input{flex:1;min-width:0;font-size:12px}.path-row .btn{flex:none;font-size:12px}.columns{display:grid;grid-template-columns:1fr 1fr;gap:22px}.list-title{display:flex;align-items:center;justify-content:space-between}.works h3{font-size:13px;font-weight:500;margin:0}.works h3 span{color:var(--faint);margin-left:7px}.works section{margin:18px 0 25px}.works section>h3{margin-bottom:8px}.project-row{display:flex;gap:14px;align-items:center;border-bottom:1px solid var(--border);padding:16px 0}.project-row>svg{flex:none;color:var(--muted)}.project-row>div{flex:1;min-width:0}.project-row strong{font-size:13px;font-weight:500;overflow-wrap:anywhere}.project-row p{font-size:12px;color:var(--muted);line-height:1.7;margin:7px 0 0}.project-row summary{font-size:12px;color:var(--muted);cursor:pointer;margin-top:8px}.project-row .version{font-size:11px;overflow-wrap:anywhere}.project-row .btn{flex:none}.empty{padding:40px 0;text-align:center;color:var(--muted);font-size:13px}.error{font-size:13px;color:var(--danger);line-height:1.8}.save-progress{margin-right:auto;align-self:center;font-size:12px;color:var(--muted);font-variant-numeric:tabular-nums}.recovery strong{font-size:14px;font-weight:500}.recovery p{font-size:13px;color:var(--muted);line-height:1.9}.local-fade-enter-active{transition:opacity 200ms ease}.local-fade-leave-active{transition:opacity 160ms ease}.local-fade-enter-from,.local-fade-leave-to{opacity:0}@media(prefers-reduced-motion:reduce){.local-fade-enter-active,.local-fade-leave-active{transition:none}}@media(max-width:650px){.columns{grid-template-columns:1fr}.path-row{align-items:stretch;flex-direction:column}}
</style>
