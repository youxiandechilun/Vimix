<script setup lang="ts">
import { computed, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import type { Project } from "@/types/content";
import { CHARACTER_SHEET_COVER, IMAGE_STYLE_PRESETS } from "@/creation/visual-presets";

type Workshop = "creative" | "media";
const props = withDefaults(defineProps<{
  projects: Project[]; nickname?: string; loading?: boolean; focusProjectId?: number | null;
  /** Only use real workshop membership or recorded visits; Project.mode is not a workshop type. */
  projectSections?: Record<number, Workshop[]>;
}>(), { nickname: "", loading: false, projectSections: () => ({}) });
const emit = defineEmits<{ create: [section: Workshop]; open: [projectId: number, section: Workshop]; navigate: [section: Workshop] }>();
const query = ref(""), filter = ref<"all" | Workshop | "unclassified">("all"), sort = ref<"updated" | "created" | "title">("updated");
watch(() => props.focusProjectId, id => { if (id) { query.value = ""; filter.value = "all"; } }, { immediate: true });
const sectionLabels = { creative: "创作工坊", media: "影像工坊" } as const;
const mediaCover = IMAGE_STYLE_PRESETS.find(preset => preset.key === "cinema")!.cover;
const sectionsOf = (project: Project): Workshop[] => [...new Set((props.projectSections[project.id] || []).filter(section => section === "creative" || section === "media"))];
const counts = computed(() => ({
  all: props.projects.length,
  creative: props.projects.filter(project => sectionsOf(project).includes("creative")).length,
  media: props.projects.filter(project => sectionsOf(project).includes("media")).length,
  unclassified: props.projects.filter(project => !sectionsOf(project).length).length,
}));
const filterOptions = [{ value: "all", label: "全部项目" }, { value: "creative", label: "创作工坊" }, { value: "media", label: "影像工坊" }, { value: "unclassified", label: "通用项目" }] as const;
const timestamp = (value: string | undefined) => { const parsed = Date.parse(value || ""); return Number.isFinite(parsed) ? parsed : 0; };
const visibleProjects = computed(() => props.projects.filter(project => {
  const sections = sectionsOf(project);
  return (!query.value.trim() || project.title.toLocaleLowerCase().includes(query.value.trim().toLocaleLowerCase()))
    && (filter.value === "all" || filter.value === "unclassified" ? filter.value === "all" || !sections.length : sections.includes(filter.value));
}).sort((a, b) => Number(b.id === props.focusProjectId) - Number(a.id === props.focusProjectId)
  || (sort.value === "title" ? a.title.localeCompare(b.title, "zh-CN")
    : timestamp(sort.value === "created" ? b.createdAt : b.updatedAt) - timestamp(sort.value === "created" ? a.createdAt : a.updatedAt) || b.id - a.id)));
function dateLabel(value: string): string {
  const parsed = new Date(value);
  return Number.isFinite(parsed.getTime()) ? new Intl.DateTimeFormat("zh-CN", { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" }).format(parsed) : "时间未记录";
}
function defaultSection(project: Project): Workshop { return sectionsOf(project)[0] || "creative"; }
</script>

<template>
  <div class="studio-overview">
    <div class="overview-content">
      <header class="welcome"><div><span class="eyebrow">YOUR CREATIVE SPACE</span><h1>欢迎回来<span v-if="nickname">，{{ nickname }}</span></h1><p>让一个灵感，成为下一部作品。</p></div><button class="btn primary" @click="emit('create','creative')"><VIcon name="plus" :size="17" />新建创作项目</button></header>
      <section class="workshop-grid" aria-label="选择创作工坊">
        <article class="workshop-card creative-card"><div class="card-art"><img :src="CHARACTER_SHEET_COVER" alt="同一角色的头肩特写和正侧背面全身设定示例" /><span class="art-label">角色设计示例</span></div><div class="workshop-info"><div class="card-title"><span class="workshop-symbol"><VIcon name="film" :size="20" /></span><div><span class="eyebrow">STORY TO SCREEN</span><h2>创作工坊</h2></div></div><p>从剧本出发，建立角色与场景，<br />把故事编排成连贯的镜头。</p><div class="module-tags"><span>剧本输入</span><span>角色与场景</span><span>分镜制作</span></div><div class="card-actions"><button class="btn primary sm" @click="emit('create','creative')"><VIcon name="plus" :size="15" />新建剧本项目</button><button class="btn ghost sm" @click="emit('navigate','creative')">进入工坊<VIcon name="arrow-right" :size="15" /></button></div></div></article>
        <article class="workshop-card media-card"><div class="card-art"><img :src="mediaCover" alt="电影质感影像风格示例" /><span class="art-label">影像风格示例</span></div><div class="workshop-info"><div class="card-title"><span class="workshop-symbol"><VIcon name="image" :size="20" /></span><div><span class="eyebrow">IMAGINE AND CREATE</span><h2>影像工坊</h2></div></div><p>描述你的画面，加入参考图片，<br />探索图片与视频的创作可能。</p><div class="module-tags"><span>图片创作</span><span>参考图创作</span><span>视频创作</span></div><div class="card-actions"><button class="btn primary sm" @click="emit('create','media')"><VIcon name="plus" :size="15" />新建影像项目</button><button class="btn ghost sm" @click="emit('navigate','media')">进入工坊<VIcon name="arrow-right" :size="15" /></button></div></div></article>
      </section>
      <section class="recent-projects" aria-labelledby="recent-projects-title">
        <div class="projects-heading"><div><h2 id="recent-projects-title">最近项目 <span>{{ projects.length }}</span></h2><p>继续完善已有项目，或从新的灵感开始。</p></div><div class="project-tools"><div class="search-wrap"><VIcon name="search" :size="16" /><input v-model="query" class="input" aria-label="搜索创作项目" placeholder="搜索项目名称…" /></div><select v-model="sort" class="input sort-select" aria-label="项目排序"><option value="updated">最近更新</option><option value="created">最近创建</option><option value="title">项目名称</option></select></div></div>
        <p v-if="focusProjectId && !loading && !projects.some(project => project.id === focusProjectId)" class="loading-state" role="status">来源项目 #{{ focusProjectId }} 不在当前项目列表中，可能已归档或删除。</p>
        <div class="project-filters" role="group" aria-label="工坊类型筛选"><button v-for="option in filterOptions" :key="option.value" :aria-pressed="filter===option.value" @click="filter=option.value">{{ option.label }}<small>{{ counts[option.value] }}</small></button></div>
        <ContentTransition :view-key="`${filter}:${sort}:${visibleProjects.map(project => project.id).join(',')}`" :pending="loading" preserve>
        <p v-if="loading" class="loading-state" role="status">正在读取项目…</p>
        <div v-if="visibleProjects.length" class="project-list">
          <article v-for="project in visibleProjects" :key="project.id" class="project-row"><button class="project-main" :aria-label="'打开项目 '+project.title" @click="emit('open',project.id,defaultSection(project))"><span class="project-icon"><VIcon :name="sectionsOf(project).includes('media') && !sectionsOf(project).includes('creative') ? 'image' : 'file'" :size="21" /></span><div><h3>{{ project.title || '未命名项目' }}</h3><p><span v-if="project.id===focusProjectId">来源项目 · </span><span>最近编辑 {{ dateLabel(project.updatedAt) }}</span><span class="project-number">项目 #{{ project.id }}</span></p></div></button><div class="project-types"><span v-for="section in sectionsOf(project)" :key="section">{{ sectionLabels[section] }}</span><span v-if="!sectionsOf(project).length">通用项目</span></div><div class="project-open"><button class="btn ghost sm" :aria-label="'在创作工坊打开 '+project.title" @click="emit('open',project.id,'creative')"><VIcon name="film" :size="14" /><span>创作工坊</span></button><button class="btn ghost sm" :aria-label="'在影像工坊打开 '+project.title" @click="emit('open',project.id,'media')"><VIcon name="image" :size="14" /><span>影像工坊</span></button></div></article>
        </div>
        <div v-else-if="!loading" class="projects-empty"><VIcon :name="projects.length ? 'search' : 'folder'" :size="32" /><h3>{{ projects.length ? '没有找到匹配的项目' : '你的下一部作品，从这里开始' }}</h3><p>{{ projects.length ? '试试其他名称或工坊类型。项目可按需要进入任一工坊。' : '新建一个项目，把剧本、角色与画面保存在一起。' }}</p><button v-if="projects.length" class="btn sm" @click="query='';filter='all'">清除筛选</button><button v-else class="btn primary sm" @click="emit('create','creative')">创建第一个项目<VIcon name="arrow-right" :size="15" /></button></div>
        </ContentTransition>
      </section>
    </div>
  </div>
</template>

<style scoped>
.studio-overview{height:100%;min-height:0;overflow:auto;background:var(--surface)}.overview-content{max-width:1390px;margin:0 auto;padding:34px 38px 48px}.welcome{display:flex;align-items:center;justify-content:space-between;gap:22px;margin-bottom:30px}.eyebrow{font-size:10px;letter-spacing:1.5px;color:var(--faint)}h1{font-size:26px;font-weight:550;letter-spacing:-.6px;margin:10px 0 9px}.welcome p{font-size:12px;color:var(--faint);margin:0}.welcome>.btn{font-size:12px;flex:none}.workshop-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:22px}.workshop-card{min-width:0;border:1px solid var(--border);border-radius:16px;overflow:hidden;background:var(--surface);display:flex;flex-direction:column}.card-art{height:190px;position:relative;background:var(--bg-mint);border-bottom:1px solid var(--border);overflow:hidden}.card-art>img{width:100%;height:100%;object-fit:cover;display:block}.creative-card .card-art>img{object-fit:contain}.art-label{position:absolute;left:15px;bottom:12px;font-size:9px;background:var(--surface);color:var(--muted);border:1px solid var(--border);border-radius:5px;padding:5px 7px}.workshop-info{padding:23px 25px 21px}.card-title{display:flex;align-items:center;gap:12px}.workshop-symbol{display:grid;place-items:center;width:42px;height:42px;background:var(--primary-soft);border:1px solid var(--border);border-radius:11px;flex:none}.card-title .eyebrow{font-size:9px;letter-spacing:1.2px}h2{font-size:19px;font-weight:550;margin:6px 0 0}.workshop-info>p{font-size:12px;line-height:1.9;color:var(--muted);margin:16px 0}.module-tags{display:flex;flex-wrap:wrap;gap:6px}.module-tags>span{font-size:10px;line-height:1.4;color:var(--faint);padding:5px 8px;border:1px solid var(--border);border-radius:5px}.card-actions{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;margin-top:22px}.card-actions .btn{font-size:11px}.recent-projects{margin-top:35px}.projects-heading{display:flex;align-items:center;justify-content:space-between;gap:20px}.projects-heading h2{font-size:16px;margin:0;display:flex;align-items:center;gap:9px}.projects-heading h2>span{font-size:10px;color:var(--faint);font-weight:400;border:1px solid var(--border);border-radius:5px;padding:3px 6px}.projects-heading p{font-size:11px;color:var(--faint);margin:8px 0 0}.project-tools{display:flex;align-items:center;gap:9px}.search-wrap{position:relative}.search-wrap>svg{position:absolute;left:11px;top:11px;color:var(--faint)}.search-wrap>.input{padding-left:34px;font-size:11px;width:225px;height:38px}.sort-select{font-size:11px;width:115px;height:38px}.project-filters{display:flex;align-items:center;gap:5px;flex-wrap:wrap;margin:21px 0 15px}.project-filters>button{display:flex;align-items:center;gap:7px;padding:7px 11px;border:1px solid transparent;border-radius:7px;background:none;color:var(--faint);font-size:11px}.project-filters>button[aria-pressed=true]{border-color:var(--border);background:var(--primary-soft);color:var(--text)}.project-filters small{font-size:9px;color:var(--faint)}.project-list{border:1px solid var(--border);border-radius:11px;overflow:hidden}.project-row{display:flex;align-items:center;gap:20px;min-height:88px;padding:14px 19px;border-bottom:1px solid var(--border)}.project-row:last-child{border-bottom:0}.project-main{flex:1;min-width:0;display:flex;align-items:center;gap:13px;background:none;border:0;padding:0;text-align:left}.project-main>div{min-width:0}.project-icon{width:43px;height:48px;flex:none;display:grid;place-items:center;background:var(--primary-soft);border:1px solid var(--border);border-radius:9px;color:var(--muted)}.project-main h3{font-size:12px;font-weight:500;margin:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.project-main p{font-size:10px;line-height:1.8;color:var(--faint);display:flex;gap:12px;flex-wrap:wrap;margin:8px 0 0}.project-number{color:var(--faint)}.project-types{display:flex;gap:5px;flex-wrap:wrap;max-width:140px}.project-types>span{font-size:9px;border:1px solid var(--border);border-radius:5px;padding:4px 6px;color:var(--faint);white-space:nowrap}.project-open{display:flex;gap:3px;flex:none}.project-open>.btn{font-size:10px;padding:7px 9px}.projects-empty{min-height:240px;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:13px;padding:28px;border:1px dashed var(--border);border-radius:11px;color:var(--faint);text-align:center}.projects-empty h3{font-size:13px;font-weight:500;color:var(--muted);margin:3px 0 0}.projects-empty p{font-size:11px;line-height:1.9;margin:0 0 5px}.loading-state{font-size:12px;color:var(--faint);padding:15px 0}
@media(max-width:1250px){.overview-content{padding:28px 25px 40px}.workshop-grid{gap:16px}.card-art{height:165px}.workshop-info{padding:20px}.project-types{display:none}.project-row{gap:12px;padding:14px}.project-open>.btn{padding:7px}.project-tools .search-wrap>.input{width:185px}}
@media(max-width:900px){.welcome{align-items:flex-start}.welcome h1{font-size:23px}.projects-heading{align-items:flex-start;flex-direction:column}.project-tools{width:100%}.search-wrap{flex:1}.project-tools .search-wrap>.input{width:100%}.project-open>.btn span{display:none}.project-open>.btn{padding:8px}.workshop-info{padding:18px}.card-art{height:145px}.card-actions{gap:6px}.card-actions .btn{padding:7px 8px}.workshop-info>p br{display:none}}
@media(max-width:650px){.overview-content{padding:23px 17px 35px}.welcome{flex-direction:column;gap:18px}.workshop-grid{grid-template-columns:minmax(0,1fr)}.card-art{height:190px}.project-row{gap:10px}.project-main{gap:9px}.project-number{display:none}.project-icon{width:35px;height:40px}.recent-projects{margin-top:28px}}
</style>
