<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import BrandMark from "@/components/common/BrandMark.vue";
import MemberBadge from "@/components/common/MemberBadge.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { NAV_GROUPS, worksChildren, type NavChild, type NavGroup } from "./navConfig";

/** 固定左侧导航：工作台下按博主组织创作会话；库页面只展开当前一级的二级项；左下头像进入设置。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const session = useSession();

const navKey = computed(() => String(route.meta.nav ?? ""));
const openGroups = ref<Set<string>>(new Set());
const openCreators = ref<Set<number | "none">>(new Set());
const currentProjectId = computed(() => Number(route.params.projectId ?? 0));
const currentProject = computed(() => library.projects.find((p) => p.id === currentProjectId.value));
const unassigned = computed(() => library.projectsOf(null));

watch(navKey, (key) => {
  if (NAV_GROUPS.some((g) => g.key === key) && !openGroups.value.has(key)) {
    openGroups.value = new Set([...openGroups.value, key]);
  }
}, { immediate: true });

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

watch(() => library.creators, (creators) => {
  if (openCreators.value.size === 0 && creators[0]) openCreators.value.add(creators[0].id);
}, { immediate: true });

function toggleGroup(group: NavGroup): void {
  const next = new Set(openGroups.value);
  if (next.has(group.key)) next.delete(group.key);
  else next.add(group.key);
  openGroups.value = next;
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
    <div class="scroll">
      <RouterLink to="/workbench/new" class="item top" :class="{ active: navKey === 'workbench' }">
        <VIcon name="home" :size="20" /><span>工作台</span>
      </RouterLink>

      <template v-if="navKey === 'workbench'">
        <div class="section">
          <VIcon name="creator" :size="20" /><span class="grow">博主</span>
          <button type="button" class="icon-btn" aria-label="添加博主" @click="router.push('/creators?add=1')"><VIcon name="plus" /></button>
        </div>
        <div v-for="c in library.creators" :key="c.id" class="creator">
          <button type="button" class="creator-row" :aria-expanded="openCreators.has(c.id)" @click="toggleCreator(c.id)">
            <UserAvatar :src="c.avatarUrl" :name="c.nickname" :size="30" />
            <span class="grow ellipsis">{{ c.nickname }}</span>
            <VIcon :name="openCreators.has(c.id) ? 'chevron-up' : 'chevron-down'" :size="16" />
          </button>
          <div v-if="openCreators.has(c.id)" class="sessions">
            <button type="button" class="session" :class="{ active: route.path === '/workbench/new' && route.query.creator === String(c.id) }"
                    @click="newCreation(c.id)"><VIcon name="plus-circle" :size="17" /><span>新建创作</span></button>
            <RouterLink v-for="p in library.projectsOf(c.id)" :key="p.id" :to="`/workbench/${p.id}`" class="session"
                        :class="{ active: currentProjectId === p.id }">
              <VIcon name="text" :size="17" /><span class="ellipsis">{{ p.title }}</span>
            </RouterLink>
          </div>
        </div>
        <div v-if="unassigned.length || !library.creators.length" class="creator">
          <button type="button" class="creator-row" @click="toggleCreator('none')">
            <span class="unassigned-dot"><VIcon name="sparkle" :size="15" /></span>
            <span class="grow ellipsis">未选博主的创作</span>
            <VIcon :name="openCreators.has('none') ? 'chevron-up' : 'chevron-down'" :size="16" />
          </button>
          <div v-if="openCreators.has('none')" class="sessions">
            <button type="button" class="session" :class="{ active: route.path === '/workbench/new' && !route.query.creator }"
                    @click="newCreation(null)"><VIcon name="plus-circle" :size="17" /><span>新建创作</span></button>
            <RouterLink v-for="p in unassigned" :key="p.id" :to="`/workbench/${p.id}`" class="session" :class="{ active: currentProjectId === p.id }">
              <VIcon name="text" :size="17" /><span class="ellipsis">{{ p.title }}</span>
            </RouterLink>
          </div>
        </div>
      </template>

      <div v-for="g in NAV_GROUPS" :key="g.key" class="group">
        <button type="button" class="item top" :class="{ active: navKey === g.key && !openGroups.has(g.key), current: navKey === g.key }"
                :aria-expanded="openGroups.has(g.key)" @click="toggleGroup(g)">
          <VIcon :name="g.icon" :size="20" /><span class="grow">{{ g.label }}</span>
          <VIcon :name="openGroups.has(g.key) ? 'chevron-up' : 'chevron-down'" :size="16" />
        </button>
        <div v-if="openGroups.has(g.key)" class="children">
          <RouterLink v-for="child in childrenOf(g)" :key="child.key" :to="child.to" class="child"
                      :class="{ active: isChildActive(child.match) }">
            <UserAvatar v-if="child.avatar" :src="child.avatar.src" :name="child.avatar.name" :size="26" /><VIcon v-else :name="child.icon" :size="18" /><span class="ellipsis">{{ child.label }}</span>
          </RouterLink>
        </div>
      </div>
    </div>

    <RouterLink to="/settings/account" class="me" :class="{ active: navKey === 'settings' }">
      <UserAvatar :src="session.profile?.avatarUrl" :name="session.profile?.nickname ?? 'V'" :size="44" />
      <div class="grow">
        <div class="row"><strong class="ellipsis">{{ session.profile?.nickname ?? "未登录" }}</strong><MemberBadge :badge="session.profile?.membership" /></div>
        <div class="muted small">账号与设置</div>
      </div>
      <VIcon name="chevron-right" :size="16" />
    </RouterLink>
  </nav>
</template>

<style scoped>
.nav { width: var(--nav-width); flex: none; height: 100%; display: flex; flex-direction: column; background: #f8fbf9; border-right: 1px solid var(--border); }
.brand-row { height: var(--brand-height); display: flex; align-items: center; padding: 0 24px; flex: none; }
.scroll { flex: 1; overflow: auto; scrollbar-gutter: stable; padding: 4px 16px 12px; }
.item { width: 100%; display: flex; align-items: center; gap: 12px; height: 46px; padding: 0 14px; border-radius: 12px; border: 0;
  background: transparent; color: var(--text); font-size: 17px; font-weight: 600; text-align: left; margin-top: 6px; }
.item:hover { background: var(--bg-mint); }
.item.active { background: var(--primary-soft); color: var(--primary-text); }
.item.current { color: var(--primary-text); }
.section { display: flex; align-items: center; gap: 12px; height: 44px; padding: 0 6px 0 14px; margin-top: 10px; font-size: 17px; font-weight: 600; }
.icon-btn { border: 0; background: none; color: var(--text-2); padding: 6px; border-radius: 8px; display: grid; place-items: center; }
.icon-btn:hover { background: var(--bg-mint); }
.creator-row { width: 100%; display: flex; align-items: center; gap: 10px; padding: 8px 10px 8px 24px; border: 0; background: none;
  border-radius: 10px; font-size: 15px; font-weight: 600; color: var(--text); text-align: left; }
.creator-row:hover { background: var(--bg-mint); }
.unassigned-dot { width: 30px; height: 30px; border-radius: 50%; background: var(--bg-mint); display: grid; place-items: center; color: var(--primary-text); }
.sessions { margin-left: 40px; padding-left: 2px; border-left: 1px solid var(--border); display: flex; flex-direction: column; gap: 2px; padding-bottom: 4px; }
.session { display: flex; align-items: center; gap: 10px; height: 38px; padding: 0 12px; border-radius: 10px; color: var(--text-2);
  border: 0; background: none; font-size: 14.5px; text-align: left; margin-left: 8px; }
.session:hover { background: var(--bg-mint); }
.session.active { background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.group { margin-top: 10px; }
.children { display: flex; flex-direction: column; gap: 2px; margin: 4px 0 4px 26px; padding-left: 8px; border-left: 1px solid var(--border); }
.child { display: flex; align-items: center; gap: 10px; height: 42px; padding: 0 12px; border-radius: 10px; color: var(--text-2); font-size: 15px; }
.child:hover { background: var(--bg-mint); }
.child.active { background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.me { display: flex; align-items: center; gap: 10px; padding: 16px 18px 20px; border-top: 1px solid var(--border); margin: 0 6px; color: var(--text); }
.me:hover, .me.active { background: var(--bg-mint); border-radius: 12px; }
.small { font-size: 13px; margin-top: 2px; }
</style>
