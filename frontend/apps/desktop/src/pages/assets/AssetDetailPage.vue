<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import UploadPanel from "@/components/assets/UploadPanel.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { AssetDetail } from "@/types/content";
import { dateTime, duration, fileSize } from "@/utils/format";

/** UI-16：素材详情。名称、说明可编辑；来源、实际格式与“永久”只读；删除前列出受影响引用。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const session = useSession();
const toast = useToast();
const id = computed(() => Number(route.params.assetId));
const detail = ref<AssetDetail | null>(null);
const name = ref("");
const description = ref("");
const text = ref("");
const removeOpen = ref(false);
const uploadOpen = ref(false);

async function load(): Promise<void> {
  detail.value = await assetApi.get(id.value);
  name.value = detail.value.asset.name;
  description.value = detail.value.asset.description ?? "";
  text.value = detail.value.textContent ?? "";
}
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
const dirty = computed(() => detail.value && (name.value !== detail.value.asset.name || description.value !== (detail.value.asset.description ?? "")
  || (detail.value.asset.assetType === "TEXT" && text.value !== (detail.value.textContent ?? ""))));

async function save(): Promise<void> {
  try {
    detail.value = await assetApi.update(id.value, name.value, description.value || null, detail.value?.asset.assetType === "TEXT" ? text.value : null);
    toast.success("已保存");
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function remove(): Promise<void> {
  try {
    await assetApi.remove(id.value);
    toast.success("素材已删除");
    void router.replace(`/assets?type=${detail.value?.asset.assetType ?? "IMAGE"}`);
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function addToCreation(): Promise<void> {
  const projectId = library.projects[0]?.id ?? (await workbenchApi.create({ creatorId: null, mode: "SAME_STYLE" })).project.id;
  await workbenchApi.select(projectId, "ASSET", id.value, true);
  await library.refresh();
  void router.push(`/workbench/${projectId}`);
}

async function download(): Promise<void> {
  const url = detail.value?.asset.url;
  if (!url || !window.vimixDesktop) return;
  const result = await window.vimixDesktop.download(url, name.value, session.settings?.downloadDir);
  if (result.ok) toast.success(`已下载到 ${result.path}`);
  else toast.error(result.message ?? "下载失败");
}
</script>

<template>
  <div class="layout">
    <div class="page">
      <PageHeader title="素材详情" :description="detail?.asset.name ?? '查看素材内容、说明与关联信息。'"><button type="button" class="btn" @click="router.back()"><VIcon name="arrow-left" :size="16" />返回素材库</button><button type="button" class="btn primary" @click="uploadOpen = true"><VIcon name="upload" :size="16" />上传素材</button></PageHeader>
      <ContentTransition :view-key="detail?.asset.id ?? 'loading'">
        <div v-if="!detail" class="skeleton" style="height: 500px" />
      <div v-else class="cols">
        <div class="preview card">
          <img v-if="detail.asset.assetType === 'IMAGE' && detail.asset.url" :src="detail.asset.url" :alt="detail.asset.name" />
          <video v-else-if="detail.asset.assetType === 'VIDEO' && detail.asset.url" :src="detail.asset.url" controls />
          <audio v-else-if="detail.asset.assetType === 'AUDIO' && detail.asset.url" :src="detail.asset.url" controls />
          <textarea v-else v-model="text" class="input txt" aria-label="文本内容" />
        </div>
        <div class="form">
          <div class="f"><label for="an">名称</label><div class="inp"><input id="an" v-model="name" class="input" maxlength="100" /><small>{{ name.length }}/100</small></div></div>
          <div class="f"><label for="ad">素材说明</label><div class="inp"><textarea id="ad" v-model="description" class="input" rows="4" maxlength="500" /><small>{{ description.length }}/500</small></div></div>
          <div class="f"><span class="l">来源</span><span>{{ detail.asset.source === "UPLOAD" ? "自己上传" : "由作品库添加" }}</span></div>
          <div class="f"><span class="l">保留</span><span>永久</span></div>
          <div class="divider" />
          <div class="f"><span class="l">文件类型</span><span>{{ detail.asset.mimeType ?? "文本" }}</span></div>
          <div class="f"><span class="l">文件大小</span><span>{{ fileSize(detail.asset.sizeBytes) }}</span></div>
          <div class="f"><span class="l">上传时间</span><span>{{ dateTime(detail.asset.createdAt) }}</span></div>
          <div v-if="detail.asset.width" class="f"><span class="l">尺寸</span><span>{{ detail.asset.width }} × {{ detail.asset.height }}</span></div>
          <div v-if="detail.asset.durationMs" class="f"><span class="l">时长</span><span>{{ duration(detail.asset.durationMs) }}</span></div>
          <h3>使用中项目（{{ detail.references.length }}）</h3>
          <div v-if="!detail.references.length" class="muted">暂未被项目、镜头或资料引用</div>
          <button v-for="r in detail.references" :key="r.kind + r.refId" type="button" class="ref card"
                  @click="r.kind === 'PROFILE' ? router.push(`/assets/profiles/${r.refId}`) : undefined">
            <span class="tag gray">{{ r.kind === "PROJECT" ? "创作项目" : r.kind === "SHOT" ? "分镜镜头" : "人物／商品资料" }}</span><span class="grow">{{ r.label }}</span><VIcon name="chevron-right" /></button>
          <div class="acts">
            <button type="button" class="btn lg" @click="addToCreation"><VIcon name="play" />加入创作</button>
            <button v-if="detail.asset.url" type="button" class="btn lg" @click="download"><VIcon name="download" />下载</button>
            <button type="button" class="btn primary lg" :disabled="!dirty" @click="save"><VIcon name="file" />保存修改</button>
            <button type="button" class="btn danger lg" @click="removeOpen = true"><VIcon name="trash" />删除素材</button>
          </div>
        </div>
      </div>
      </ContentTransition>
    </div>
    <UploadPanel :open="uploadOpen" @close="uploadOpen = false" @uploaded="toast.success('上传完成')" />
    <ModalDialog :open="removeOpen" title="删除素材" @close="removeOpen = false">
      <p>删除后不可恢复。</p>
      <p v-if="detail?.references.length" class="warn">该素材正被 {{ detail.references.length }} 处引用：{{ detail.references.map((r) => r.label).join("、") }}。删除后这些方案需要重新选择素材。</p>
      <template #footer><button type="button" class="btn" @click="removeOpen = false">取消</button><button type="button" class="btn primary" @click="remove">确认删除</button></template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.layout { display: flex; height: 100%; }
.page { flex: 1; min-width: 0; }
.cols { display: grid; grid-template-columns: 372px 1fr; gap: 28px; }
.preview { height: 536px; overflow: hidden; display: grid; place-items: center; box-shadow: none; background: var(--surface-muted); }
.preview img, .preview video { width: 100%; height: 100%; object-fit: cover; }
.txt { width: 100%; height: 100%; border: 0; border-radius: 0; }
.form { display: flex; flex-direction: column; gap: 12px; }
.f { display: grid; grid-template-columns: 88px 1fr; align-items: start; gap: 10px; }
.f label, .l { color: var(--text-2); padding-top: 8px; }
.inp { position: relative; }
.inp small { position: absolute; right: 12px; bottom: 10px; color: var(--muted); font-size: 12px; }
h3 { font-size: 16px; margin: 12px 0 0; }
.ref { display: flex; align-items: center; gap: 12px; padding: 14px; box-shadow: none; text-align: left; }
.acts { display: flex; gap: 12px; justify-content: flex-end; margin-top: 18px; }
.warn { color: var(--warning); background: var(--warning-soft); padding: 10px; border-radius: 8px; }
</style>
