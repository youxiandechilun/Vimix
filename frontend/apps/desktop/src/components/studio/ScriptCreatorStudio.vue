<script setup lang="ts">
import { computed, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { defaultScriptCreationBrief, scriptCreationBriefError, validatedScriptRecommendationBrief, type ScriptCreationBrief } from "@/creation/script-creation";

const props = withDefaults(defineProps<{
  modelValue: string;
  brief?: ScriptCreationBrief;
  busy?: boolean;
  recommending?: boolean;
  recommended?: boolean;
  disabled?: boolean;
  status?: string;
  error?: string;
  warnings?: string[];
}>(), { brief: () => defaultScriptCreationBrief(), busy: false, recommending: false, recommended: false, disabled: false, status: "", error: "" });
const emit = defineEmits<{
  "update:modelValue": [value: string];
  "update:brief": [value: ScriptCreationBrief];
  create: [brief: ScriptCreationBrief];
  recommend: [brief: ScriptCreationBrief];
  next: [];
  useExisting: [];
}>();
const localError = ref("");
const formLocked = computed(() => props.busy || props.recommending || props.disabled);
const scriptLength = computed(() => props.modelValue.length.toLocaleString("zh-CN"));
function update<K extends keyof ScriptCreationBrief>(key: K, value: ScriptCreationBrief[K]) {
  if (formLocked.value) return;
  localError.value = "";
  emit("update:brief", { ...props.brief, [key]: value });
}
function text(event: Event): string { return (event.target as HTMLInputElement | HTMLTextAreaElement).value; }
function editScript(event: Event) { if (!formLocked.value) emit("update:modelValue", text(event)); }
function create() {
  if (formLocked.value) return;
  const brief = { ...props.brief, idea: props.brief.idea.trim() };
  localError.value = scriptCreationBriefError(brief);
  if (!localError.value) emit("create", brief);
}
function recommend() {
  if (formLocked.value) return;
  try { const brief = validatedScriptRecommendationBrief(props.brief); localError.value = ""; emit("recommend", brief); }
  catch (cause) { localError.value = cause instanceof Error ? cause.message : "暂时无法推荐，请检查故事想法。"; }
}
</script>

<template>
  <div class="script-creator">
    <header class="creator-heading">
      <div><h2>先把想法写成故事</h2><p>先写想法，让 AI 推荐人物、场景和物品；调整后再创作剧本。</p></div>
      <button type="button" class="btn sm" :disabled="formLocked" @click="emit('useExisting')"><VIcon name="file" :size="15" />去输入已有剧本</button>
    </header>

    <div class="creator-workspace">
      <section class="brief-panel" aria-label="剧本创作要求">
        <div class="brief-scroll">
          <div class="section-heading"><h3><b>1</b>说说你的想法</h3></div>
          <label class="brief-field"><span>故事想法 <small>必填</small></span><textarea class="input idea-input" :value="brief.idea" :disabled="formLocked" maxlength="4000" rows="5" aria-label="故事想法" placeholder="想讲什么故事？简单一句话也可以，不必先想好人物、场景或物品。" @input="update('idea', text($event))" /></label>
          <div class="recommend-actions"><button type="button" class="btn" :disabled="formLocked" @click="recommend"><VIcon name="sparkle" :size="15" />{{ recommending ? '正在推荐人物与场景…' : recommended ? '重新推荐人物与场景' : '推荐人物与场景' }}</button><p>AI 会按想法安排人物、场景和重要物品。</p></div>

          <div class="section-heading recommendation-heading"><h3><b>2</b>调整故事设定</h3><span v-if="recommended">已推荐</span></div>
          <p class="recommend-note">{{ recommended ? '推荐后仍可修改。人物、场景和物品可直接增删、改名，调整满意后再生成剧本。' : '可以先让 AI 推荐，再修改下面的内容；也可以直接填写自己的设定。' }}</p>

          <div class="counts-grid">
            <label class="brief-field"><span>几个角色</span><div class="number-input"><input type="number" class="input" :value="brief.characterCount" :disabled="formLocked" min="1" max="20" step="1" aria-label="角色数量" @input="update('characterCount', Number(text($event)))" /><span>人</span></div></label>
            <label class="brief-field"><span>几个场景</span><div class="number-input"><input type="number" class="input" :value="brief.sceneCount" :disabled="formLocked" min="1" max="20" step="1" aria-label="场景数量" @input="update('sceneCount', Number(text($event)))" /><span>个</span></div></label>
            <label class="brief-field"><span>目标时长</span><div class="number-input"><input type="number" class="input" :value="brief.durationSeconds" :disabled="formLocked" min="10" max="3600" step="1" aria-label="剧本目标时长" @input="update('durationSeconds', Number(text($event)))" /><span>秒</span></div></label>
          </div>

          <label class="brief-field"><span>题材与氛围 <small>选填</small></span><input class="input" :value="brief.genre" :disabled="formLocked" maxlength="100" aria-label="剧本题材与氛围" placeholder="例如：温暖日常、悬疑反转、轻喜剧、情感短剧" @input="update('genre', text($event))" /></label>
          <label class="brief-field"><span>人物与关系 <small>可增删、修改</small></span><textarea class="input" :value="brief.characters" :disabled="formLocked" maxlength="2000" rows="3" aria-label="人物与关系要求" placeholder="每行一个人物，可写姓名、身份和人物关系。直接添加或删除一行即可调整。" @input="update('characters', text($event))" /></label>
          <label class="brief-field"><span>场景与切换 <small>可增删、修改</small></span><textarea class="input" :value="brief.scenes" :disabled="formLocked" maxlength="2000" rows="3" aria-label="场景与切换要求" placeholder="每行一个场景，可写地点和切换时机。直接添加或删除一行即可调整。" @input="update('scenes', text($event))" /></label>
          <label class="brief-field"><span>重要物品 <small>可增删、修改</small></span><textarea class="input" :value="brief.props" :disabled="formLocked" maxlength="2000" rows="2" aria-label="剧本重要物品" placeholder="每行一个物品，可写它在故事中的作用。不需要的物品可以直接删除。" @input="update('props', text($event))" /></label>
          <label class="brief-field"><span>对白要求 <small>选填</small></span><textarea class="input" :value="brief.dialogueStyle" :disabled="formLocked" maxlength="2000" rows="2" aria-label="剧本对白要求" placeholder="例如：口语自然、简短有趣，或指定必须保留的一句话。" @input="update('dialogueStyle', text($event))" /></label>
        </div>
        <footer class="brief-actions">
          <p v-if="localError || error" class="creator-error" role="alert">{{ localError || error }}</p>
          <p v-else-if="busy || recommending || status" class="creator-status" role="status"><span v-if="busy || recommending" class="creator-spinner" />{{ status || (recommending ? '正在推荐人物、场景与物品…' : '正在创作剧本…') }}</p>
          <button type="button" class="btn primary" :disabled="formLocked" @click="create"><VIcon name="sparkle" :size="16" />{{ recommending ? '推荐完成后创作剧本' : busy ? '正在创作剧本…' : modelValue.trim() ? '按要求重新创作剧本' : 'AI 一键创作剧本' }}</button>
        </footer>
      </section>

      <section class="screenplay-panel" aria-label="创作剧本编辑区">
        <header class="screenplay-heading"><div><h3>剧本</h3><span>{{ modelValue.trim() ? '可以直接修改，满意后进入下一步' : '生成后在这里查看和编辑' }}</span></div><span class="script-length">{{ scriptLength }} / 50,000</span></header>
        <details v-if="warnings?.length" class="screenplay-warnings" :open="warnings.length===1">
          <summary>剧本创作提示（{{ warnings.length }}）</summary>
          <ul><li v-for="(warning,index) in warnings" :key="index">{{ warning }}</li></ul>
        </details>
        <textarea class="screenplay-input" :value="modelValue" :disabled="formLocked" maxlength="50000" aria-label="创作剧本文本" placeholder="剧本会包含场景、人物动作与角色对白。&#10;&#10;你也可以直接在这里写下或粘贴自己的剧本。" @input="editScript" />
        <footer class="screenplay-actions"><span>下一步继续完善角色、场景和物品设定</span><button type="button" class="btn primary" :disabled="formLocked || !modelValue.trim()" @click="emit('next')">使用剧本并继续<VIcon name="arrow-right" :size="16" /></button></footer>
      </section>
    </div>
  </div>
</template>

<style scoped>
.script-creator { display:flex; flex-direction:column; height:100%; min-height:0; padding:22px 28px; gap:20px; overflow:hidden; }
.creator-heading { display:flex; align-items:center; justify-content:space-between; gap:20px; flex:none; }
.creator-heading h2 { margin:0; font-size:21px; font-weight:550; letter-spacing:-.4px; }
.creator-heading p { margin:7px 0 0; font-size:12px; line-height:1.7; color:var(--muted); }
.creator-heading>.btn { flex:none; }
.creator-workspace { flex:1; min-height:0; display:grid; grid-template-columns:minmax(310px, 39%) minmax(0, 1fr); gap:20px; }
.brief-panel, .screenplay-panel { min-height:0; min-width:0; display:flex; flex-direction:column; border:1px solid var(--border); border-radius:12px; background:var(--surface); overflow:hidden; }
.screenplay-warnings { flex:none; max-height:25%; overflow:auto; padding:8px 20px; font-size:12px; line-height:1.6; color:var(--muted); border-bottom:1px solid var(--border); }
.screenplay-warnings summary { cursor:pointer; color:var(--text); }
.screenplay-warnings ul { margin:6px 0 2px; padding-left:20px; }
.brief-scroll { flex:1; min-height:0; overflow:auto; overscroll-behavior:contain; padding:20px; display:flex; flex-direction:column; gap:17px; scrollbar-width:none; }
.brief-scroll::-webkit-scrollbar { display:none; }
.brief-field { display:flex; flex-direction:column; gap:7px; min-width:0; font-size:12px; color:var(--text-2); }
.brief-field>span { display:flex; align-items:center; gap:7px; }
.brief-field small { color:var(--faint); font-size:10px; font-weight:400; }
.brief-field .input { width:100%; font-size:12px; line-height:1.75; resize:vertical; }
.brief-field .idea-input { min-height:112px; }
.section-heading { display:flex; align-items:center; justify-content:space-between; gap:10px; }.section-heading h3 { display:flex; align-items:center; gap:8px; margin:0; font-size:13px; font-weight:550; }.section-heading h3 b { display:grid; place-items:center; width:20px; height:20px; border:1px solid var(--border); border-radius:6px; font-size:11px; font-weight:500; color:var(--muted); }.section-heading>span { font-size:11px; color:var(--muted); }.recommendation-heading { padding-top:18px; border-top:1px solid var(--border); }.recommend-actions { display:flex; flex-direction:column; align-items:flex-start; gap:6px; }.recommend-actions>.btn { min-height:34px; }.recommend-actions p, .recommend-note { margin:0; font-size:11px; line-height:1.7; color:var(--muted); }.recommend-note { margin-top:-6px; }
.counts-grid { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; }
.number-input { position:relative; min-width:0; }
.number-input input { padding-right:32px; }
.number-input>span { position:absolute; right:11px; top:50%; transform:translateY(-50%); pointer-events:none; color:var(--faint); font-size:11px; }
.brief-actions { flex:none; padding:14px 20px; border-top:1px solid var(--border); display:flex; flex-direction:column; gap:10px; }
.brief-actions>.btn { width:100%; justify-content:center; }
.creator-error, .creator-status { margin:0; font-size:12px; line-height:1.7; overflow-wrap:anywhere; }
.creator-error { color:var(--danger); }.creator-status { display:flex; align-items:center; gap:7px; color:var(--muted); }
.creator-spinner { width:12px; height:12px; flex:none; border:2px solid var(--border); border-top-color:var(--text); border-radius:50%; animation:creator-spin .9s linear infinite; }
.screenplay-heading { flex:none; display:flex; justify-content:space-between; align-items:center; gap:12px; padding:19px 22px 16px; border-bottom:1px solid var(--border); }
.screenplay-heading h3 { font-size:15px; font-weight:550; margin:0 0 5px; }.screenplay-heading span { font-size:11px; color:var(--muted); }.script-length { flex:none; font-variant-numeric:tabular-nums; }
.screenplay-input { flex:1; min-height:220px; width:100%; padding:20px 22px; border:0; outline:none; resize:none; background:transparent; color:var(--text); font-size:14px; line-height:2; }
.screenplay-input::placeholder { color:var(--faint); }
.screenplay-actions { flex:none; display:flex; align-items:center; justify-content:space-between; gap:14px; padding:14px 20px; border-top:1px solid var(--border); }
.screenplay-actions>span { min-width:0; font-size:11px; line-height:1.6; color:var(--muted); }.screenplay-actions>.btn { flex:none; }
@keyframes creator-spin { to { transform:rotate(360deg); } }
@media(max-width:1100px) { .script-creator { padding:18px 20px; gap:16px; }.creator-workspace { grid-template-columns:minmax(290px, 42%) minmax(0,1fr); gap:16px; }.brief-scroll { padding:16px; gap:15px; }.screenplay-actions { align-items:flex-end; }.screenplay-actions>span { max-width:130px; } }
@media(max-width:820px) { .script-creator { overflow:auto; }.creator-heading { align-items:flex-start; flex-wrap:wrap; gap:12px; }.creator-workspace { display:flex; flex-direction:column; flex:none; }.brief-scroll { overflow:visible; }.screenplay-panel { min-height:470px; }.screenplay-actions { align-items:center; }.screenplay-actions>span { max-width:none; }.creator-heading h2 { font-size:19px; } }
@media(prefers-reduced-motion:reduce) { .creator-spinner { animation:none; } }
</style>
