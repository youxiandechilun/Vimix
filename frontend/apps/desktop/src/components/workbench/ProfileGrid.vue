<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ResourceTile from "./ResourceTile.vue";
import { assetApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useSession } from "@/stores/session";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import type { ProfileView, Selection } from "@/types/content";

const props = defineProps<{ type: "PERSON" | "PRODUCT"; selections: Selection[]; selectionBusy?: boolean }>();
const emit = defineEmits<{ toggle: [id: number, selected: boolean] }>();
const router = useRouter(); const session = useSession();
const owner = computed(() => session.profile?.id ?? null);
const label = computed(() => props.type === "PERSON" ? "人物" : "商品");
const profiles = ref<ProfileView[]>([]); const search = ref(""); const limit = ref(40);
const loading = ref(false); const error = ref("");
let sequence = 0; let disposed = false;
const matches = computed(() => {
  const term = search.value.trim().toLocaleLowerCase();
  return profiles.value.filter(row => row.profile.profileType === props.type && (!term
    || `${row.profile.name} ${row.profile.description ?? ''} ${row.profile.factsText ?? ''}`.toLocaleLowerCase().includes(term)));
});
const shown = computed(() => matches.value.slice(0, limit.value));
const cover = (row: ProfileView): string | null => row.items.find(item => item.assetType === "IMAGE" && item.url)?.url ?? null;
const selected = (id: number): boolean => props.selections.some(row => row.itemType === "PROFILE" && row.itemId === id);
function toggle(id: number): void { if (!props.selectionBusy) emit("toggle", id, !selected(id)); }
async function load(): Promise<void> {
  if (disposed) return;
  const expected = ++sequence; const token = getToken(); const user = owner.value;
  profiles.value = []; error.value = ""; loading.value = Boolean(user);
  if (!user) return;
  try {
    const result = await assetApi.profiles(props.type);
    if (expected !== sequence || token !== getToken() || user !== owner.value) return;
    profiles.value = result;
  } catch (cause) { if (expected === sequence && token === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === sequence) loading.value = false; }
}
watch([() => props.type, owner], () => { search.value = ""; limit.value = 40; void load(); }, { immediate: true });
watch(search, () => { limit.value = 40; });
useReturnRefresh(load);
function profileDeleted(): void { void load(); }
onMounted(() => window.addEventListener("vimix:profile-deleted", profileDeleted));
onBeforeUnmount(() => { disposed = true; sequence++; window.removeEventListener("vimix:profile-deleted", profileDeleted); });
</script>

<template>
  <div class="profiles">
    <label class="search"><VIcon name="search" :size="16" /><input v-model="search" type="search" :aria-label="`搜索${label}资料`" :placeholder="`搜索${label}名称或说明`" /></label>
    <div class="resource-scroll" :aria-label="`${label}资料列表`" :aria-busy="loading">
      <p v-if="loading" class="notice" role="status">正在读取{{ label }}资料…</p>
      <p v-else-if="error" class="notice error" role="alert">{{ error }} <button type="button" class="link-btn" @click="load">重试</button></p>
      <p v-else-if="!matches.length" class="notice">{{ search.trim() ? `没有找到匹配的${label}资料` : `还没有${label}资料，可前往素材库创建` }}</p>
      <div class="resource-grid">
        <ResourceTile v-for="row in shown" :key="row.profile.id" :source="{ kind: 'PROFILE', id: row.profile.id, type: row.profile.profileType, name: row.profile.name, url: cover(row) }"
                      :selected="selected(row.profile.id)" :busy="selectionBusy" :subtitle="`${row.items.length} 个关联素材`"
                      @toggle="toggle(row.profile.id)" @detail="router.push(`/assets/profiles/${row.profile.id}`)" />
      </div>
      <button v-if="shown.length < matches.length" type="button" class="load-more" @click="limit += 40">加载更多（已显示 {{ shown.length }} / {{ matches.length }}）</button>
    </div>
    <div class="foot"><p class="hint">整份资料选用，或拖到输入框／画布</p><button type="button" class="link-btn" @click="router.push(`/assets/profiles?type=${type}`)">管理{{ label }} <VIcon name="arrow-right" :size="12" /></button></div>
  </div>
</template>

<style scoped>
.profiles { display: flex; flex-direction: column; height: 100%; min-height: 0; min-width: 0; container: resource-list / inline-size; }
.search { display: flex; align-items: center; gap: 6px; min-width: 0; padding: 0 8px; border: 1px solid var(--border); border-radius: 8px; color: var(--muted); margin-bottom: 10px; }
.search input { flex: 1; width: 0; min-width: 0; padding: 8px 0; border: 0; background: transparent; color: var(--text); font-size: 12px; }
.resource-scroll { flex: 1; min-width: 0; min-height: 0; overflow-y: auto; overflow-x: hidden; scrollbar-gutter: stable; }
.resource-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; align-content: start; min-width: 0; }
.notice { margin: 12px 0; color: var(--muted); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.notice.error { color: var(--danger); }
.load-more { width: 100%; margin-top: 12px; padding: 8px 0; border: 1px solid var(--border); border-radius: 7px; color: var(--text-2); background: var(--surface); font-size: 12px; }
.foot { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 4px; margin-top: 8px; }
.foot button { font-size: 12px; }
.hint { margin: 0; color: var(--muted); font-size: 11.5px; line-height: 1.5; }
@container resource-list (max-width: 210px) { .resource-grid { grid-template-columns: minmax(0, 1fr); } }
</style>
