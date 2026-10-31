<script setup lang="ts">
import { computed, nextTick, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import BrandMark from "@/components/common/BrandMark.vue";
import MemberBadge from "@/components/common/MemberBadge.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import CreatorVisibilityDialog from "@/components/workbench/CreatorVisibilityDialog.vue";
import ChatSessionItem from "@/components/workbench/ChatSessionItem.vue";
import { useChatActions } from "@/composables/use-chat-actions";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { NAV_GROUPS, SETTINGS_NAV_GROUP, worksChildren, type NavChild, type NavGroup } from "./navConfig";

/** 固定左侧导航：博主会话在各页面常驻，折叠与显示名单按当前账号保存在本机。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const session = useSession();

const navKey = computed(() => String(route.meta.nav ?? ""));
const visibleGroups = computed(() => (navKey.value === "settings" ? [SETTINGS_NAV_GROUP, ...NAV_GROUPS] : NAV_GROUPS).filter((g) => g.key !== "source-accounts"));
const sourceAccounts = NAV_GROUPS.find((g) => g.key === "source-accounts");
const navigationScroll = ref<HTMLElement | null>(null);
const creatorsExpanded = ref(true);
const hiddenCreatorIds = ref<number[]>([]);
const creatorPickerOpen = ref(false);
const creatorPreferencesKey = computed(() => session.profile ? `vimix.workbench.creators.${session.profile.id}` : null);
const visibleCreators = computed(() => {
  const hidden = new Set(hiddenCreatorIds.value);
  return library.creators.filter((c) => !hidden.has(c.id));
});
const openGroups = ref<Set<string>>(new Set());
const openCreators = ref<Set<number | "none">>(new Set());
const currentProjectId = computed(() => Number(route.params.projectId ?? 0));
const inStudio = computed(() => navKey.value === "studio" || /^\/studio(?:\/|$)/.test(route.path));
const studioProjects = computed(() => route.path === "/studio/projects");
const studioExpanded = ref(false);
const studioSection = computed<"overview" | "creative" | "media">(() => {
  const section = route.query.section;
  if (section === "overview" || section === "creative" || section === "media") return section;
  if (route.query.tab === "image" || route.query.tab === "video") return "media";
  if (["write", "script", "cast", "storyboard"].includes(String(route.query.tab ?? ""))) return "creative";
  return "overview";
});
// A project ID from the workbench route belongs to that workspace, not to Studio.
const studioProjectPath = computed(() => inStudio.value && Number.isSafeInteger(currentProjectId.value) && currentProjectId.value > 0 ? `/studio/${currentProjectId.value}` : "/studio");
watch(() => route.fullPath, () => { if (inStudio.value) studioExpanded.value = true; }, { immediate: true });
const toast = useToast();
const chatActions = useChatActions({
  ownerId: computed(() => session.profile?.id ?? null),
  routePath: computed(() => route.fullPath),
  currentProjectId,
  refresh: library.refresh,
  navigate: path => router.push(path),
  notify: (message, failed) => failed ? toast.error(message) : toast.success(message),
});
const currentProject = computed(() => library.projects.find((p) => p.id === currentProjectId.value));
const unassigned = computed(() => library.projectsOf(null));

watch(navKey, async (key) => {
  if (key !== "workbench") creatorPickerOpen.value = false;
  if (visibleGroups.value.some((g) => g.key === key && !g.to) && !openGroups.value.has(key)) {
    openGroups.value = new Set([...openGroups.value, key]);
  }
  if (key === "settings") {
    await nextTick();
    if (navigationScroll.value) navigationScroll.value.scrollTop = 0;
  }
}, { immediate: true });

watch(creatorPreferencesKey, (key) => {
  creatorsExpanded.value = true;
  hiddenCreatorIds.value = [];
  creatorPickerOpen.value = false;
  if (!key) return;
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(key) ?? "null");
    if (saved && typeof saved === "object") {
      const preferences = saved as Record<string, unknown>;
      creatorsExpanded.value = preferences.collapsed !== true;
      if (Array.isArray(preferences.hiddenCreatorIds)) {
        hiddenCreatorIds.value = [...new Set(preferences.hiddenCreatorIds.filter((id): id is number =>
          typeof id === "number" && Number.isSafeInteger(id) && id > 0))];
      }
    }
  } catch { /* 无法读取本机偏好时使用默认显示。 */ }
}, { immediate: true });

function saveCreatorPreferences(): void {
  if (!creatorPreferencesKey.value) return;
  try {
    localStorage.setItem(creatorPreferencesKey.value, JSON.stringify({
      collapsed: !creatorsExpanded.value, hiddenCreatorIds: hiddenCreatorIds.value,
    }));
  } catch { /* 保存失败不影响当前显示。 */ }
}

function toggleCreators(): void {
  creatorsExpanded.value = !creatorsExpanded.value;
  saveCreatorPreferences();
}

function setCreatorVisible(id: number, visible: boolean): void {
  const hidden = new Set(hiddenCreatorIds.value);
  if (visible) hidden.delete(id);
  else hidden.add(id);
  hiddenCreatorIds.value = [...hidden];
  saveCreatorPreferences();
}

function setAllCreatorsVisible(visible: boolean): void {
  hiddenCreatorIds.value = visible ? [] : library.creators.map((c) => c.id);
  saveCreatorPreferences();
}

watch(navKey, (key) => {
  if (key === "works") void library.refreshWorkGroups().catch(() => undefined);
}, { immediate: true });

function childrenOf(group: NavGroup): NavChild[] {
  return group.key === "works" ? worksChildren(library.workGroups, (id) => library.creator(id)?.avatarUrl ?? null) : group.children;
}

watch(currentProject, (project) => {
  const key = project?.creatorId ?? (project ? "none" : null);
  if (key !== null) openCreators.value.add(key);
}, { immediate: true });

watch([() => route.path, () => route.query.creator], ([path, value]) => {
  const id = typeof value === "string" ? Number(value) : 0;
  if (path === "/workbench/new" && Number.isSafeInteger(id) && id > 0) openCreators.value.add(id);
}, { immediate: true });

watch(() => library.creators, (creators) => {
  if (openCreators.value.size === 0 && creators[0]) openCreators.value.add(creators[0].id);
}, { immediate: true });

function toggleGroup(group: NavGroup): void {
  const next = new Set(openGroups.value);
  if (next.has(group.key)) next.delete(group.key);
  else next.add(group.key);
  openGroups.value = next;
}

function openSettingsNavigation(): void {
  openGroups.value = new Set([...openGroups.value, "settings"]);
  if (navigationScroll.value) navigationScroll.value.scrollTop = 0;
}

function toggleCreator(id: number | "none"): void {
  const next = new Set(openCreators.value);
  if (next.has(id)) next.delete(id);
  else next.add(id);
  openCreators.value = next;
}

function isChildActive(match: (p: string, q: Record<string, unknown>) => boolean): boolean {
  return match(route.path, route.query as Record<string, unknown>);
}

function newCreation(creatorId: number | null): void {
  void router.push({ path: "/workbench/new", query: creatorId ? { creator: String(creatorId) } : {} });
}
</script>

<template>
  <nav class="nav" aria-label="主导航">
    <div class="brand-row drag"><BrandMark /></div>
    <div ref="navigationScroll" class="scroll">
      <RouterLink to="/workbench/new" class="item top" :class="{ active: navKey === 'workbench' }">
        <VIcon name="home" :size="20" /><span>工作台</span>
      </RouterLink>
      <div class="studio-navigation">
        <button type="button" class="item top" :class="{active:inStudio&&!studioExpanded,current:inStudio}" :aria-expanded="studioExpanded" aria-controls="studio-sections" @click="studioExpanded=!studioExpanded">
          <VIcon name="layers" :size="20" /><span class="grow">创作空间</span><VIcon :name="studioExpanded ? 'chevron-up' : 'chevron-down'" :size="16" />
        </button>
        <div v-if="studioExpanded" id="studio-sections" class="children studio-children" role="group" aria-label="创作空间分区">
          <RouterLink :to="{path:'/studio',query:{section:'overview'}}" class="child" :class="{active:inStudio&&!studioProjects&&studioSection==='overview'}"><VIcon name="grid" :size="18" /><span>创作总览</span></RouterLink>
          <RouterLink :to="{path:studioProjectPath,query:{section:'creative',tab:'write'}}" class="child" :class="{active:inStudio&&!studioProjects&&studioSection==='creative'}"><VIcon name="film" :size="18" /><span>创作工坊</span></RouterLink>
          <RouterLink :to="{path:studioProjectPath,query:{section:'media',tab:'image'}}" class="child" :class="{active:inStudio&&!studioProjects&&studioSection==='media'}"><VIcon name="image" :size="18" /><span>影像工坊</span></RouterLink>
          <RouterLink to="/studio/projects" class="child" :class="{active:studioProjects}"><VIcon name="folder" :size="18" /><span>项目管理</span></RouterLink>
        </div>
      </div>
      <div v-if="session.profile" class="workbench-creators">
        <div class="section">
          <button type="button" class="section-toggle" :aria-label="creatorsExpanded ? '收起博主菜单' : '展开博主菜单'"
                  :aria-expanded="creatorsExpanded" aria-controls="workbench-creators" @click="toggleCreators">
            <VIcon name="creator" :size="20" /><span class="grow">博主</span>
            <VIcon :name="creatorsExpanded ? 'chevron-up' : 'chevron-down'" :size="16" />
          </button>
          <button type="button" class="icon-btn" aria-label="选择显示的博主" title="选择显示的博主" @click="creatorPickerOpen = true"><VIcon name="eye" :size="17" /></button>
          <button type="button" class="icon-btn" aria-label="添加博主" title="添加博主" @click="router.push('/creators?add=1')"><VIcon name="plus" /></button>
        </div>
        <div v-if="creatorsExpanded" id="workbench-creators" role="group" aria-label="工作台博主">
          <div v-for="c in visibleCreators" :key="c.id" class="creator">
            <button type="button" class="creator-row" :aria-expanded="openCreators.has(c.id)" @click="toggleCreator(c.id)">
              <UserAvatar :src="c.avatarUrl" :name="c.nickname" :size="30" />
              <span class="grow ellipsis">{{ c.nickname }}</span>
              <VIcon :name="openCreators.has(c.id) ? 'chevron-up' : 'chevron-down'" :size="16" />
            </button>
            <div v-if="openCreators.has(c.id)" class="sessions">
              <button type="button" class="session" :class="{ active: route.path === '/workbench/new' && route.query.creator === String(c.id) }"
                      @click="newCreation(c.id)"><VIcon name="plus-circle" :size="17" /><span>新建创作</span></button>
              <ChatSessionItem v-for="p in library.projectsOf(c.id)" :key="p.id" :project="p" :active="currentProjectId === p.id"
                               :busy="chatActions.busyIds.value.includes(p.id)" @fork="chatActions.fork(p.id)" @archive="chatActions.archive(p.id)" />
            </div>
          </div>
          <div v-if="!library.loaded" class="creator-empty muted" role="status">正在加载博主…</div>
          <div v-else-if="library.creators.length && !visibleCreators.length" class="creator-empty">
            <span class="muted">暂未显示博主</span>
            <button type="button" class="link-btn" @click="creatorPickerOpen = true">选择博主</button>
          </div>
          <div v-if="unassigned.length || (library.loaded && !library.creators.length)" class="creator">
            <button type="button" class="creator-row" :aria-expanded="openCreators.has('none')" @click="toggleCreator('none')">
              <span class="unassigned-dot"><VIcon name="sparkle" :size="15" /></span>
              <span class="grow ellipsis">未选博主的创作</span>
              <VIcon :name="openCreators.has('none') ? 'chevron-up' : 'chevron-down'" :size="16" />
            </button>
            <div v-if="openCreators.has('none')" class="sessions">
              <button type="button" class="session" :class="{ active: route.path === '/workbench/new' && !route.query.creator }"
                      @click="newCreation(null)"><VIcon name="plus-circle" :size="17" /><span>新建创作</span></button>
              <ChatSessionItem v-for="p in unassigned" :key="p.id" :project="p" :active="currentProjectId === p.id"
                               :busy="chatActions.busyIds.value.includes(p.id)" @fork="chatActions.fork(p.id)" @archive="chatActions.archive(p.id)" />
            </div>
          </div>
        </div>
      </div>

      <div v-for="g in visibleGroups" :key="g.key" class="group" :class="{ 'settings-group': g.key === 'settings' }">
        <RouterLink v-if="g.to" :to="g.to" class="item top" :class="{ active: navKey === g.key }">
          <VIcon :name="g.icon" :size="20" /><span class="grow">{{ g.label }}</span>
        </RouterLink>
        <button v-else type="button" class="item top" :class="{ active: navKey === g.key && !openGroups.has(g.key), current: navKey === g.key }"
                :aria-expanded="openGroups.has(g.key)" @click="toggleGroup(g)">
          <VIcon :name="g.icon" :size="20" /><span class="grow">{{ g.label }}</span>
          <VIcon :name="openGroups.has(g.key) ? 'chevron-up' : 'chevron-down'" :size="16" />
        </button>
        <div v-if="!g.to && openGroups.has(g.key)" class="children" role="group" :aria-label="g.key === 'settings' ? '设置分区' : g.label">
          <RouterLink v-for="child in childrenOf(g)" :key="child.key" :to="child.to" class="child"
                      :class="{ active: isChildActive(child.match) }">
            <UserAvatar v-if="child.avatar" :src="child.avatar.src" :name="child.avatar.name" :size="26" /><VIcon v-else :name="child.icon" :size="18" /><span class="ellipsis">{{ child.label }}</span>
          </RouterLink>
        </div>
      </div>
    </div>

    <div v-if="sourceAccounts?.to" class="nav-bottom"><RouterLink :to="sourceAccounts.to" class="item" :class="{ active: navKey === sourceAccounts.key }"><VIcon :name="sourceAccounts.icon" :size="20" /><span>{{ sourceAccounts.label }}</span></RouterLink></div>
    <RouterLink to="/settings/account" class="me" :class="{ active: navKey === 'settings' }" @click="openSettingsNavigation">
      <UserAvatar :src="session.profile?.avatarUrl" :name="session.profile?.nickname ?? 'V'" :size="44" />
      <div class="grow">
        <div class="row"><strong class="ellipsis">{{ session.profile?.nickname ?? "未登录" }}</strong><MemberBadge :badge="session.profile?.membership" /></div>
        <div class="muted small">账号与设置</div>
      </div>
      <VIcon name="chevron-right" :size="16" />
    </RouterLink>

    <CreatorVisibilityDialog :open="creatorPickerOpen" :creators="library.creators" :hidden-creator-ids="hiddenCreatorIds" :loading="!library.loaded"
                             @close="creatorPickerOpen = false" @change="setCreatorVisible" @all="setAllCreatorsVisible" />
  </nav>
</template>

<style scoped>
.nav { width: var(--nav-width); flex: none; height: 100%; display: flex; flex-direction: column; background: var(--nav-surface); border-right: 1px solid var(--border); }
.brand-row { height: var(--brand-height); display: flex; align-items: center; padding: 0 24px; flex: none; }
.scroll { flex: 1; min-height: 0; overflow: auto; scrollbar-gutter: stable; padding: 4px 16px 12px; }
.nav-bottom { flex: none; padding: 8px 16px 12px; border-top: 1px solid var(--border); }
.nav-bottom .item { margin-top: 0; font-size: 15px; font-weight: 500; }
.item { width: 100%; display: flex; align-items: center; gap: 12px; height: 42px; padding: 0 14px; border-radius: 10px; border: 0;
  background: transparent; color: var(--text-2); font-size: 15px; font-weight: 400; text-align: left; margin-top: 6px; }
.item:hover { background: var(--bg-mint); }
.item.active { background: var(--primary-soft); color: var(--text); font-weight: 500; }
.item.current { color: var(--text); font-weight: 500; }
.section { display: flex; align-items: center; gap: 2px; height: 44px; margin-top: 10px; }
.section-toggle { flex: 1; min-width: 0; display: flex; align-items: center; gap: 12px; height: 40px; padding: 0 6px 0 14px;
  border: 0; border-radius: 10px; background: none; color: var(--text-2); font-size: 15px; font-weight: 400; text-align: left; }
.section-toggle:hover { background: var(--bg-mint); }
.icon-btn { border: 0; background: none; color: var(--text-2); padding: 6px; border-radius: 8px; display: grid; place-items: center; }
.icon-btn:hover { background: var(--bg-mint); }
.creator-empty { display: flex; flex-direction: column; align-items: flex-start; gap: 8px; padding: 10px 10px 14px 24px; font-size: 13px; }
.creator-row { width: 100%; display: flex; align-items: center; gap: 10px; padding: 8px 10px 8px 24px; border: 0; background: none;
  border-radius: 10px; font-size: 14px; font-weight: 400; color: var(--text-2); text-align: left; }
.creator-row:hover { background: var(--bg-mint); }
.unassigned-dot { width: 30px; height: 30px; border-radius: 50%; background: var(--bg-mint); display: grid; place-items: center; color: var(--primary-text); }
.sessions { margin-left: 40px; padding-left: 2px; border-left: 1px solid var(--border); display: flex; flex-direction: column; gap: 2px; padding-bottom: 4px; }
.session { display: flex; align-items: center; gap: 10px; height: 38px; padding: 0 12px; border-radius: 10px; color: var(--text-2);
  border: 0; background: none; font-size: 14.5px; text-align: left; margin-left: 8px; }
.session:hover { background: var(--bg-mint); }
.session.active { background: var(--primary-soft); color: var(--text); font-weight: 500; }
.group { margin-top: 10px; }
.settings-group { padding-bottom: 12px; margin-bottom: 8px; border-bottom: 1px solid var(--border); }
.children { display: flex; flex-direction: column; gap: 2px; margin: 4px 0 4px 26px; padding-left: 8px; border-left: 1px solid var(--border); }
.child { display: flex; align-items: center; gap: 10px; height: 40px; padding: 0 12px; border-radius: 10px; color: var(--text-2); font-size: 14px; }
.child:hover { background: var(--bg-mint); }
.child.active { background: var(--primary-soft); color: var(--text); font-weight: 500; }
.me { display: flex; align-items: center; gap: 10px; padding: 16px 18px 20px; border-top: 1px solid var(--border); margin: 0 6px; color: var(--text); }
.me:hover, .me.active { background: var(--bg-mint); border-radius: 12px; }
.small { font-size: 13px; margin-top: 2px; }
.item, .child, .session { transition: background-color .14s ease, color .14s ease; }
@media (prefers-reduced-motion: reduce) { .item, .child, .session { transition: none; } }
</style>
