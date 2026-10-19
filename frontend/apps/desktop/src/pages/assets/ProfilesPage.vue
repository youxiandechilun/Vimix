<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { Asset, ProfileView } from "@/types/content";


/** UI-17：人物与商品可复用资料，关联多角度素材与事实说明；创作中引用的商品事实只来自这里与用户输入。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const type = ref<"PERSON" | "PRODUCT">(route.query.type === "PERSON" ? "PERSON" : "PRODUCT");
const profiles = ref<ProfileView[]>([]);
const keyword = ref("");
const currentId = ref<number | null>(route.params.profileId ? Number(route.params.profileId) : null);
const name = ref("");
const description = ref("");
const facts = ref("");
const items = ref<{ assetId: number; angleLabel: string | null; url: string | null; assetName: string; assetType: string }[]>([]);
const pickerOpen = ref(false);
const pickable = ref<Asset[]>([]);
const isNew = ref(false);

async function load(): Promise<void> {
  profiles.value = await assetApi.profiles(type.value);
  if (!isNew.value) {
    const target = profiles.value.find((p) => p.profile.id === currentId.value) ?? profiles.value[0];
    if (target) select(target);
    else startNew();
  }
}
useReturnRefresh(() => load());
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
watch(type, () => { isNew.value = false; currentId.value = null; void load(); });

function select(p: ProfileView): void {
  isNew.value = false;
  currentId.value = p.profile.id;
  name.value = p.profile.name;
  description.value = p.profile.description ?? "";
  facts.value = p.profile.factsText ?? "";
  items.value = p.items.map((i) => ({ ...i }));
}
function startNew(): void {
  isNew.value = true;
  currentId.value = null;
  name.value = "";
  description.value = "";
  facts.value = "";
  items.value = [];
}
const shown = computed(() => profiles.value.filter((p) => !keyword.value || p.profile.name.includes(keyword.value)));


async function save(): Promise<void> {
  try {
    const saved = await assetApi.saveProfile(isNew.value ? null : currentId.value, { profileType: type.value, name: name.value, description: description.value || null,
      factsText: facts.value || null, items: items.value.map((i) => ({ assetId: i.assetId, angleLabel: i.angleLabel })) });
    toast.success("资料已保存");
    isNew.value = false;
    currentId.value = saved.profile.id;
    await load();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function openPicker(): Promise<void> {
  pickable.value = (await assetApi.list(null, "", 1, 100)).list.filter((a) => a.assetType === "IMAGE" || a.assetType === "VIDEO");
  pickerOpen.value = true;
}
function pick(a: Asset): void {
  if (!items.value.some((i) => i.assetId === a.id)) items.value.push({ assetId: a.id, angleLabel: "", url: a.url, assetName: a.name, assetType: a.assetType });
  pickerOpen.value = false;
}

async function useInCreation(): Promise<void> {
  if (!currentId.value) return;
  const projectId = library.projects[0]?.id ?? (await workbenchApi.create({ creatorId: null, mode: "SAME_STYLE" })).project.id;
  await workbenchApi.select(projectId, "PROFILE", currentId.value, true);
  await library.refresh();
  void router.push(`/workbench/${projectId}`);
}
</script>

<template>
  <div class="page">
    <div class="top drag">
      <h1 class="page-title">人物与商品</h1>
      <div class="row no-drag"><button type="button" class="btn primary lg" @click="startNew"><VIcon name="plus-circle" />新建资料</button>
        <label class="search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索人物或商品资料" aria-label="搜索资料" /></label></div>
    </div>
    <div class="seg"><button type="button" :class="{ on: type === 'PERSON' }" @click="type = 'PERSON'">人物</button><button type="button" :class="{ on: type === 'PRODUCT' }" @click="type = 'PRODUCT'">商品</button></div>
    <div class="cols">
      <aside class="list card">
        <div class="muted small">{{ shown.length }} 个资料</div>
        <button v-for="p in shown" :key="p.profile.id" type="button" class="p" :class="{ on: p.profile.id === currentId }" @click="select(p)">
          <span class="mini"><img v-if="p.items[0]?.url && p.items[0].assetType === 'IMAGE'" :src="p.items[0].url" alt="" /></span>
          <span class="grow"><strong>{{ p.profile.name }}</strong></span></button>
        <div v-if="!shown.length" class="empty">还没有{{ type === "PERSON" ? "人物" : "商品" }}资料</div>
      </aside>
      <main class="edit card">
        <h2>{{ isNew ? `新建${type === "PERSON" ? "人物" : "商品"}资料` : name }}</h2>
        <label class="lbl" for="pn">{{ type === "PERSON" ? "人物名称" : "商品名称" }}</label>
        <div class="inp"><input id="pn" v-model="name" class="input" maxlength="50" /><small>{{ name.length }}/50</small></div>
        <label class="lbl" for="pd">文字说明</label>
        <div class="inp"><textarea id="pd" v-model="description" class="input" rows="3" maxlength="200" /><small>{{ description.length }}/200</small></div>
        <label class="lbl" for="pf">{{ type === "PRODUCT" ? "特征与使用说明（商品事实，仅以此为准）" : "外貌与表现特征" }}</label>
        <div class="inp"><textarea id="pf" v-model="facts" class="input" rows="4" maxlength="500" /><small>{{ facts.length }}/500</small></div>
        <label class="lbl">多角度素材</label>
        <div class="angles">
          <div v-for="(i, idx) in items" :key="i.assetId" class="angle">
            <input v-model="i.angleLabel" class="al" placeholder="角度，如：正面" :aria-label="`${i.assetName} 的角度`" />
            <div class="img"><img v-if="i.url && i.assetType === 'IMAGE'" :src="i.url" :alt="i.assetName" /><video v-else-if="i.url" :src="i.url" muted />
              <button type="button" class="rm" :aria-label="`移除 ${i.assetName}`" @click="items.splice(idx, 1)"><VIcon name="close" :size="13" /></button></div>
          </div>
          <button type="button" class="addm" @click="openPicker"><VIcon name="plus-circle" :size="24" />添加已有素材</button>
        </div>
      </main>
      <aside class="linked card">
        <div class="sh"><h3>当前关联素材</h3><span class="muted small">{{ items.length }} 个素材</span></div>
        <div v-for="i in items" :key="i.assetId" class="li"><span class="mini"><img v-if="i.url && i.assetType === 'IMAGE'" :src="i.url" alt="" /></span>
          <div class="grow"><div class="ellipsis">{{ i.assetName }}</div><small class="muted">{{ i.assetType === "IMAGE" ? "图片" : "视频" }}</small></div></div>
        <button type="button" class="use" :disabled="!currentId" @click="useInCreation">用于创作</button>
        <p class="muted small">这些素材将作为该{{ type === "PERSON" ? "人物" : "商品" }}的参考素材，用于视频创作时快速选用。</p>
      </aside>
    </div>
    <div class="foot card"><span class="grow" /><button type="button" class="btn lg" @click="load">取消</button><button type="button" class="btn primary lg wide" :disabled="!name.trim()" @click="save">保存资料</button></div>
    <ModalDialog :open="pickerOpen" title="选择已有素材" :width="720" @close="pickerOpen = false">
      <div class="pgrid"><button v-for="a in pickable" :key="a.id" type="button" class="pk" @click="pick(a)">
        <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" :alt="a.name" /><video v-else-if="a.url" :src="a.url + '#t=0.5'" muted /><span class="ellipsis">{{ a.name }}</span></button>
        <p v-if="!pickable.length" class="muted">素材库暂无图片或视频，请先上传。</p></div>
    </ModalDialog>
  </div>
</template>

<style scoped>
.top { display: flex; justify-content: space-between; align-items: center; padding-top: 32px; }
.search { display: flex; align-items: center; gap: 8px; height: 46px; padding: 0 14px; width: 380px; border: 1px solid var(--border); border-radius: 10px; background: #fff; color: var(--muted); margin-right: 140px; }
.search input { flex: 1; border: 0; outline: none; }
.seg { display: inline-flex; padding: 4px; border: 1px solid var(--border); border-radius: 12px; background: #fff; margin-bottom: 14px; }
.seg button { width: 130px; height: 40px; border: 0; background: none; border-radius: 9px; font-size: 16px; }
.seg button.on { background: var(--primary-soft); color: var(--primary-text); font-weight: 700; }
.cols { display: grid; grid-template-columns: 296px 1fr 340px; gap: 12px; align-items: start; }
.card { box-shadow: none; }
.list { padding: 14px; display: flex; flex-direction: column; gap: 6px; }
.p { display: flex; align-items: center; gap: 12px; padding: 10px; border-radius: 10px; border: 0; background: none; text-align: left; }
.p.on { background: var(--primary-soft); }
.mini { width: 60px; height: 60px; border-radius: 8px; overflow: hidden; background: #eef2ef; flex: none; }
.mini img { width: 100%; height: 100%; object-fit: cover; }
.edit { padding: 18px 20px; display: flex; flex-direction: column; gap: 6px; }
.edit h2 { margin: 0; font-size: 24px; }
.lbl { font-weight: 600; margin-top: 10px; }
.inp { position: relative; }
.inp small { position: absolute; right: 12px; bottom: 10px; color: var(--muted); font-size: 12px; }
.angles { display: flex; gap: 12px; flex-wrap: wrap; }
.angle { width: 164px; }
.al { border: 0; background: none; font-size: 13px; color: var(--text-2); width: 100%; padding: 2px 0 4px; outline: none; }
.img { position: relative; height: 160px; border-radius: 10px; overflow: hidden; background: #eef2ef; }
.img img, .img video { width: 100%; height: 100%; object-fit: cover; }
.rm { position: absolute; top: 8px; right: 8px; width: 22px; height: 22px; border-radius: 50%; border: 0; background: rgba(0, 0, 0, .55); color: #fff; display: grid; place-items: center; }
.addm { width: 164px; height: 160px; margin-top: 22px; border: 1.5px dashed var(--border-strong); border-radius: 10px; background: var(--surface-soft); display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; color: var(--muted); }
.linked { padding: 18px; display: flex; flex-direction: column; gap: 10px; }
.sh { display: flex; justify-content: space-between; align-items: baseline; }
.sh h3 { margin: 0; font-size: 19px; }
.li { display: flex; gap: 12px; align-items: center; padding: 6px 0; }
.use { height: 40px; border-radius: 8px; border: 0; background: var(--surface-soft); text-align: left; padding: 0 14px; color: var(--text-2); }
.small { font-size: 12.5px; }
.foot { display: flex; gap: 12px; padding: 14px 18px; margin-top: 12px; }
.wide { min-width: 220px; }
.pgrid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; }
.pk { display: flex; flex-direction: column; gap: 6px; border: 1px solid var(--border); border-radius: 10px; padding: 6px; background: #fff; }
.pk img, .pk video { width: 100%; height: 110px; object-fit: cover; border-radius: 6px; }
</style>
