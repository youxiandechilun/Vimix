<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import VideoPlayer from "@/components/common/VideoPlayer.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { compileShotPrompt, canCarryPreviousTail, resolveShotAssetDefinitions } from "@/creation/algorithms";
import { resizeCreationShot, splitCreationShot } from "@/creation/shot-editing";
import type { CreationAsset, CreationShot } from "@/creation/types";
import type { CanvasCandidate } from "@/types/creative";
import type { StoryboardSettings } from "@/creation/studio-document";
import { videoSettings, setVideoReferenceMode, setVideoGenerationMethod, type LaomaVideoSettings } from "@/creation/laoma-video-settings";
import { useStoryboardViewport } from "@/composables/use-storyboard-viewport";
import { flatShotEditConflict } from "@/creation/shot-edit-conflict";
import { hasManualStudioFirstFrame } from "@/creation/studio-video-input";

const props = withDefaults(defineProps<{
  shots: CreationShot[]; assets: CreationAsset[]; visualStyle: string; durationSeconds: number;
  aspectRatio: "9:16" | "16:9"; valid: boolean; validationErrors: string[]; busy: boolean; stale: boolean;
  script?: string; scriptStale?: boolean; aiEnabled?: boolean; perShotGenerationEnabled?: boolean; originalWorkflowOnly?: boolean;
  maxShotDurationSeconds?: number; filmBusy?: boolean; composeReady?: boolean;
  targetDurationSeconds?:number|null; videoPrompts?:Record<string,string>; videoPromptErrors?:Record<string,string>;
  videoPromptOrigins?:Record<string,"manual"|"ai"|"original"|"legacy">;
  firstFrameModes?: Record<string,"PREVIOUS_TAIL"|"GENERATE"|"MANUAL">;
  generatedImages?: Record<string, CanvasCandidate>; generatedVideos?: Record<string, CanvasCandidate>;
  settings?: StoryboardSettings; hasBackup?: boolean;
  queueBusy?: boolean; queueCurrentShotId?: string; queueFailedIds?: string[]; queueStatus?: string; queueStage?: "image" | "video";
  queueFailure?: { shotId: string; stage: "image" | "video"; state: "VERIFYING" | "FAILED"; message: string; errorCode?: string | null } | null;
  queuePending?: boolean; queuedShotIds?: string[]; finishedFilm?: {url:string;title:string;workId?:number|null}|null;
  queueRecoverable?: boolean; queueRecovering?: boolean;
  calibrationCount?: number;
  nativePatch?: (shotId:string,patch:Partial<CreationShot>)=>void;
  nativeResize?: (shotId:string,durationSeconds:number)=>void;
  nativeDurationLimit?:number;
  nativeMove?: (shotId:string,offset:number)=>void;
  nativeSplit?: (shotId:string)=>string|void;
  nativeDelete?: (shotId:string)=>string|void;
}>(), { script: "", aiEnabled: false, perShotGenerationEnabled: false });
const emit = defineEmits<{
  "update:shots": [value: CreationShot[]]; "update:durationSeconds": [value: number];
  "update:aspectRatio": [value: "9:16" | "16:9"]; build: []; "ai-build": []; publish: []; back: [];
  "request-assets": []; "generate-shot": [shot: CreationShot, stage: "image" | "video"];
  "update:settings": [value: StoryboardSettings]; "ai-refine": [shotIds: string[]]; "ai-video-prompt": [shotIds:string[]];
  compose: []; "ai-one-click": []; "ai-split": []; "ai-detail": []; "ai-regenerate": [];
  "generate-range": [value: { stage: "image" | "video"; shotIds: string[]; skipExisting: boolean; retryFailed?: boolean }];
  "stop-queue": []; "resume-queue": []; "recover-queue": []; repair: []; "restore-backup": [];
  "upload-first-frame": [file: File, shotId: string]; "pick-first-frame": [shotId: string]; "clear-first-frame": [shotId: string];
  "calibrate-film": []; "export-calibration": []; "export-native-json": []; "restore-structure-prompt": [shotId:string];
}>();
const guideUrl = import.meta.env.BASE_URL + "studio/creative-workshop-guide.txt";
const selectedId = ref(""), pane = ref<"visual" | "timeline" | "prompt">("visual");
const filmstripTrack=ref<HTMLElement|null>(null),filmstripItems=new Map<string,HTMLElement>();
const filmstripDragging=ref(false);
let filmstripDrag:{pointerId:number;startX:number;startLeft:number;scale:number}|null=null;
let suppressFilmstripClick=false;
function bindFilmstripItem(id:string,element:unknown){
  if(element&&typeof element==="object"&&"getBoundingClientRect" in element)filmstripItems.set(id,element as HTMLElement);
  else filmstripItems.delete(id);
}
function scrollFilmstrip(event:WheelEvent){
  const track=filmstripTrack.value;
  if(!track||event.ctrlKey||Math.abs(event.deltaX)>Math.abs(event.deltaY)||!event.deltaY)return;
  const limit=track.scrollWidth-track.clientWidth;if(limit<=0)return;
  const unit=event.deltaMode===1?16:event.deltaMode===2?track.clientWidth:1;
  const left=Math.max(0,Math.min(limit,track.scrollLeft+event.deltaY*unit));
  if(left===track.scrollLeft)return;
  event.preventDefault();track.scrollLeft=left;
}
function startFilmstripDrag(event:PointerEvent){
  if(filmstripDrag)return;
  suppressFilmstripClick=false;
  if(event.pointerType!=="mouse"||event.button!==0)return;
  const track=filmstripTrack.value;if(!track||track.scrollWidth<=track.clientWidth)return;
  const width=track.getBoundingClientRect().width;
  filmstripDrag={pointerId:event.pointerId,startX:event.clientX,startLeft:track.scrollLeft,scale:width>0?track.clientWidth/width:1};
}
function moveFilmstripDrag(event:PointerEvent){
  const drag=filmstripDrag,track=filmstripTrack.value;
  if(!drag||!track||drag.pointerId!==event.pointerId)return;
  const distance=event.clientX-drag.startX;
  if(!filmstripDragging.value){
    if(Math.abs(distance)<5)return;
    filmstripDragging.value=true;suppressFilmstripClick=true;
    track.setPointerCapture(event.pointerId);
  }
  event.preventDefault();
  track.scrollLeft=Math.max(0,Math.min(track.scrollWidth-track.clientWidth,drag.startLeft-distance*drag.scale));
}
function endFilmstripDrag(event:PointerEvent){
  if(filmstripDrag?.pointerId!==event.pointerId)return;
  const track=filmstripTrack.value;filmstripDrag=null;filmstripDragging.value=false;
  if(track?.hasPointerCapture(event.pointerId))track.releasePointerCapture(event.pointerId);
}
function leaveFilmstrip(event:PointerEvent){if(!filmstripDragging.value)endFilmstripDrag(event);}
function filmstripClick(event:MouseEvent){
  if(!suppressFilmstripClick||event.detail===0)return;
  suppressFilmstripClick=false;event.preventDefault();event.stopPropagation();
}
function revealSelectedFilmstripItem(){
  const track=filmstripTrack.value,item=filmstripItems.get(selectedId.value);
  if(!track||!item||!track.clientWidth)return;
  const viewport=track.getBoundingClientRect(),bounds=item.getBoundingClientRect();
  const offset=bounds.left<viewport.left?bounds.left-viewport.left:bounds.right>viewport.right?bounds.right-viewport.right:0;
  if(offset)track.scrollLeft=Math.max(0,Math.min(track.scrollWidth-track.clientWidth,track.scrollLeft+offset));
}
watch([selectedId,()=>props.shots.map(item=>item.id).join("\0")],()=>{void nextTick(revealSelectedFilmstripItem);},{flush:"post"});
const leftPane = ref<"shots" | "script">("shots"), settingsPane = ref<"template" | "video">("template");
const previewChoice = ref<"image" | "video" | null>(null), deleteId = ref(""), error = ref(""), feedback = ref("");
const advanced = ref(false), viewingFilm = ref(false);
const filmShape = ref("9:16");
function filmMetadata(event:Event) { const video=event.target as HTMLVideoElement; if(video.videoWidth>0&&video.videoHeight>0)filmShape.value=video.videoWidth+" / "+video.videoHeight; }
const localAction = ref<"repair" | "restore" | null>(null), selection = ref<string[]>([]);
const rangeStart = ref(1), rangeEnd = ref(1), rangeMode = ref<"all" | "selected" | "range">("all");
const firstFrameInput = ref<HTMLInputElement | null>(null); let uploadTargetId = "";
const viewport=useStoryboardViewport(),panels=viewport.panels;
let editingMounted=true;onBeforeUnmount(()=>{editingMounted=false;});
const locked = computed(() => props.busy || props.queueBusy === true);
const selectedTemplate = computed(() => props.settings?.inference?.template ?? (props.shots.length ? "标准分镜" : "短剧专用15秒分镜"));
const video = computed(() => videoSettings(props.settings?.video));
function updateVideo(value: LaomaVideoSettings) { if (!locked.value) emit("update:settings", { ...props.settings, video: value }); }
const rangeIds = computed(() => props.shots.filter((item, index) => rangeMode.value === "all" || rangeMode.value === "selected"
  ? rangeMode.value === "all" || selection.value.includes(item.id) : index + 1 >= rangeStart.value && index + 1 <= rangeEnd.value).map(item => item.id));
const shot = computed(() => props.shots.find(s => s.id === selectedId.value));
const index = computed(() => props.shots.findIndex(s => s.id === selectedId.value));
const deleteTarget = computed(() => props.shots.find(s => s.id === deleteId.value));
const total = computed(() => props.shots.reduce((n,s) => n + s.durationSeconds, 0));
const durationMismatch=computed(()=>!!props.shots.length&&props.targetDurationSeconds!=null&&Math.abs(total.value-props.targetDurationSeconds)>.1000001);
const resolvedAssets = computed(() => { try { return shot.value ? resolveShotAssetDefinitions(shot.value, props.assets) : []; } catch { return []; } });
const reference = computed(() => resolvedAssets.value.find(asset => asset.imageUrl));
const limit = computed(() => Number.isFinite(props.maxShotDurationSeconds) && props.maxShotDurationSeconds! >= 1 ? Math.min(60, props.maxShotDurationSeconds!) : 60);
const overLimit = computed(() => props.shots.filter(item => item.durationSeconds > limit.value));
const currentOverLimit = computed(() => !!shot.value && shot.value.durationSeconds > limit.value);
const referenceError = computed(() => { if (!shot.value) return ""; try { resolveShotAssetDefinitions(shot.value, props.assets); return ""; } catch (cause) { return cause instanceof Error ? cause.message : "镜头素材关联无效"; } });
const bound = (id: string) => resolvedAssets.value.some(asset => asset.id === id);
const bindableAssets = computed(() => props.assets.filter(asset => asset.kind === "scene" || asset.kind === "prop"));
const targetDurations = computed(() => [...new Set([5, 10, 15, 30, Math.min(30, limit.value), props.durationSeconds])].sort((a,b) => a-b));
const templateDurations = [15, 30];
function generatedUrl(item: CreationShot, stage: "image" | "video"): string | undefined {
  if (stage === "image" && item.firstFrameAssetId && item.firstFrameUrl) return item.firstFrameUrl;
  const candidate = (stage === "image" ? props.generatedImages : props.generatedVideos)?.[item.id];
  if (candidate) return candidate.kind === (stage === "image" ? "IMAGE" : "VIDEO") && ["AVAILABLE", "SAVED"].includes(candidate.status)
    && (!(stage === "image" ? item.imageCandidateId : item.videoCandidateId) || candidate.candidateId === (stage === "image" ? item.imageCandidateId : item.videoCandidateId))
    ? candidate.previewUrl || undefined : undefined;
  return stage === "image" ? item.firstFrameUrl || item.imageUrl : item.videoUrl;
}
const imageUrl = computed(() => shot.value ? generatedUrl(shot.value, "image") : undefined);
const videoUrl = computed(() => shot.value ? generatedUrl(shot.value, "video") : undefined);
const previewMode = computed(() => previewChoice.value ?? (videoUrl.value ? "video" : "image"));
const boundFirstFrameUrl = computed(() => shot.value?.firstFrameAssetId ? shot.value.firstFrameUrl : undefined);
const firstFrameLabel = computed(() => {
  const current = shot.value;
  if (current?.firstFrameSource === "PREVIOUS_TAIL") return current.firstFrameSourceCandidateId ? "前镜实际末帧" : "承接首帧";
  if (current?.firstFrameSource === "GENERATED") return "本镜独立生成";
  return current && hasManualStudioFirstFrame(current) ? "手动指定" : "本镜首帧";
});
const authoredCut = computed(() => {
  const current = shot.value, previous = props.shots[index.value - 1];
  const scene = current?.sceneName.trim();
  if (!current || !previous || current.transition !== "rebuild" || !scene || ["未指定场景", "未标记场景"].includes(scene)
    || scene !== previous.sceneName.trim() || (current.episodeId ?? "") !== (previous.episodeId ?? "")) return null;
  const end = previous.endState.trim(), start = current.startState.trim();
  return end && start ? { end, start } : null;
});
const tailEligible = computed(() => index.value > 0 && !!shot.value && canCarryPreviousTail(props.shots[index.value - 1]!, { ...shot.value, transition: "continue" }));
const characters = computed(() => props.assets.filter(asset => asset.kind === "character"));
const prompt = computed(() => {
  if(!shot.value)return "";
  if(shot.value.promptOverride)return shot.value.prompt??"";
  if(shot.value.videoPrompt!==undefined)return shot.value.videoPrompt;
  if(props.videoPrompts?.[shot.value.id]!==undefined)return props.videoPrompts[shot.value.id]!;
  try{return compileShotPrompt(shot.value,props.assets,props.visualStyle);}catch{return shot.value.prompt??"";}
});
const promptError=computed(()=>{if(!shot.value)return "";if(props.videoPromptErrors?.[shot.value.id])return props.videoPromptErrors[shot.value.id]!;
  if(shot.value.videoPrompt!==undefined||props.videoPrompts?.[shot.value.id]!==undefined)return "";
  try{compileShotPrompt(shot.value,props.assets,props.visualStyle);return "";}catch(cause){return cause instanceof Error?cause.message:"提示词无法编译";}});
const promptOrigin=computed(()=>shot.value?props.videoPromptOrigins?.[shot.value.id]??(shot.value.promptOverride?"manual":shot.value.videoPrompt!==undefined?"ai":"legacy"):"legacy");
const promptTitle=computed(()=>({manual:"手动视频提示词",ai:"AI 视频提示词",original:"原始分镜提示词",legacy:"旧分镜描述"})[promptOrigin.value]);
const videoPromptSourceLabel = computed(() => ({
  manual: "手动编辑", ai: "AI 单独生成", original: "原始分镜", legacy: "旧分镜结构",
})[promptOrigin.value]);
const videoPrompt=computed(()=>shot.value?props.videoPrompts?.[shot.value.id]??"":"");
const videoPromptError=computed(()=>shot.value?props.videoPromptErrors?.[shot.value.id]??"":"");
const firstFrameDecisionLabels = { GENERATE: "独立首帧", PREVIOUS_TAIL: "承接前镜实际尾帧", MANUAL: "手动指定" };
const firstFrameMode = computed(() => {
  const current = shot.value;
  if (!current) return undefined;
  return props.firstFrameModes?.[current.id] ?? (current.firstFrameDecision?.mode === "PREVIOUS_TAIL" ? "PREVIOUS_TAIL"
    : hasManualStudioFirstFrame(current) ? "MANUAL" : "GENERATE");
});
const firstFrameReason = computed(() => {
  const decision = shot.value?.firstFrameDecision;
  return decision && decision.mode === firstFrameMode.value ? decision.reason : "";
});
const firstFrameDecisionStatus = computed(() => {
  if (promptOrigin.value === "ai" && videoPromptError.value) return "待按当前镜头重新判断";
  if (firstFrameMode.value === "PREVIOUS_TAIL") return "前一镜视频交付后，提取其实际尾帧作为本镜首帧。";
  if (firstFrameMode.value === "MANUAL") return "使用手动固定的首帧生成本镜视频。";
  if (firstFrameMode.value === "GENERATE") return "使用本镜首帧，缺少时自动生成。";
  return "";
});
const generatedCount = computed(() => props.shots.filter(item => generatedUrl(item, "image")).length);
const hasDeliveredVideo = (item: CreationShot) => !!item.videoAssetId || !!generatedUrl(item, "video");
const videoCount = computed(() => props.shots.filter(hasDeliveredVideo).length);
const missingVideoCount = computed(() => props.shots.length - videoCount.value);
const queueStatusText = computed(() => props.queueStatus === "全部镜头视频已交付" && (!props.shots.length || missingVideoCount.value) ? "" : props.queueStatus);
const queueFailureText = computed(() => {
  const failure = props.queueFailure;
  if (!failure) return "";
  const number = props.shots.findIndex(item => item.id === failure.shotId) + 1;
  if (!number) return "";
  const label = `第 ${String(number).padStart(2, "0")} 镜${failure.stage === "image" ? "首帧" : "视频"}`;
  if (failure.state === "VERIFYING") return `${label}正在核实原请求，已有片段保留。`;
  const reason = failure.errorCode === "MEDIA_RECONCILIATION_EXPIRED"
    ? "未交付，原请求已结束并释放积分"
    : failure.message || "未交付";
  return `${label}${reason.startsWith("未交付") ? "" : "未完成。"}${reason.replace(/[。！!]+$/u, "")}。已有片段保留。`;
});
const failedVideoIds = computed(() => props.shots.filter(item => props.queueFailedIds?.includes(item.id) && !hasDeliveredVideo(item)).map(item => item.id));
const currentQueued = computed(() => !!shot.value && props.queueBusy === true && !!props.queuedShotIds?.includes(shot.value.id));
const currentFailed = computed(() => !!shot.value && failedVideoIds.value.includes(shot.value.id));
function shotVideoState(item:CreationShot) {
  if(generatedUrl(item,"video"))return {label:"已生成",state:"done"};
  if(item.videoAssetId)return {label:"已交付",state:"done"};
  if(props.queueBusy && props.queueCurrentShotId===item.id)return {label:"生成中",state:"running"};
  if(props.queueBusy && props.queuedShotIds?.includes(item.id))return {label:"排队中",state:"queued"};
  if(props.queueFailedIds?.includes(item.id))return {label:props.queueRecoverable ? "待核实" : "待重试",state:"failed"};
  return {label:"未生成",state:"missing"};
}
function recoverQueue(){if(!props.busy&&!props.queueBusy&&!props.filmBusy&&!props.queueRecovering&&props.queueRecoverable)emit("recover-queue");}
function publishVideos(){if(!locked.value&&!props.filmBusy&&!props.queueRecovering&&!props.stale&&props.valid&&!durationMismatch.value&&missingVideoCount.value)emit("publish");}
const sourceLabel = (id: string) => /^beat-\d+$/.test(id) ? "原文第" + id.slice(5) + "段" : "原文片段";
const time = (value: number) => Number(value.toFixed(1)) + "s";
watch(() => props.shots, rows => {
  if (!rows.some(s => s.id === selectedId.value)) selectedId.value = rows[0]?.id || "";
  if (deleteId.value && !rows.some(s => s.id === deleteId.value)) deleteId.value = "";
  selection.value = selection.value.filter(id => rows.some(item => item.id === id));
  rangeStart.value = Math.max(1, Math.min(rangeStart.value, rows.length || 1));
  rangeEnd.value = Math.max(rangeStart.value, Math.min(rangeEnd.value, rows.length || 1));
}, { immediate: true });
watch(selectedId, () => { viewingFilm.value=false; error.value = ""; feedback.value = ""; previewChoice.value = null; }, { flush: "sync" });
function patch(update: Partial<CreationShot>):boolean {
  if (!shot.value||!editingMounted) return false;
  const changed=Object.fromEntries(Object.entries(update).filter(([key,value])=>JSON.stringify(shot.value![key as keyof CreationShot])!==JSON.stringify(value))) as Partial<CreationShot>;
  if(!Object.keys(changed).length)return true;
  if(props.nativePatch){try{props.nativePatch(shot.value.id,changed);error.value="";return true;}catch(cause){error.value=cause instanceof Error?cause.message:"原分镜修改未应用";return false;}}
  const conflict=flatShotEditConflict(shot.value,changed);if(conflict){error.value=conflict.message;return false;}
  const semanticChange = Object.keys(changed).some(key => key !== "title");
  let dependent = semanticChange;
  emit("update:shots", props.shots.map((s, position) => {
    if (s.id === selectedId.value) return { ...s, ...changed, ...(semanticChange ? {
      imageUrl: undefined, videoUrl: undefined, imageCandidateId: undefined, videoCandidateId: undefined,
      firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined,
      firstFrameSource: undefined, firstFrameSourceCandidateId: undefined } : {}) };
    if (position <= index.value) return s;
    dependent = dependent && s.transition === "continue";
    return dependent ? { ...s, videoUrl: undefined, videoCandidateId: undefined, ...(s.firstFrameSource === "PREVIOUS_TAIL" ? {
      firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined, firstFrameSource: undefined,
      firstFrameSourceCandidateId: undefined, imageUrl: undefined, imageCandidateId: undefined } : {}) } : s;
  }));
  error.value="";return true;
}
function editScope(id:string){return JSON.stringify({id,script:props.script,style:props.visualStyle,assets:props.assets,shot:props.shots.find(item=>item.id===id)});}
function scopedEdit(id:string,edit:(event:Event)=>void){const expected=editScope(id);return (event:Event)=>{if(!editingMounted)return;if(selectedId.value!==id||editScope(id)!==expected){error.value="分镜已变化，请重试编辑";return;}edit(event);};}
function structureInput(id:string,field:"sceneName"|"visual"|"shotSize"|"camera"|"cameraPosition",extra:Partial<CreationShot>={}){return scopedEdit(id,event=>{if(!patch({...extra,[field]:(event.target as HTMLInputElement).value}))(event.target as HTMLInputElement).value=String(shot.value?.[field]??"");});}
function resize(value: string):boolean {
  if (!shot.value) return false;
  if(props.nativeResize){try{props.nativeResize(shot.value.id,Number(value));error.value="";return true;}catch(cause){error.value=cause instanceof Error?cause.message:"镜头时长无效";return false;}}
  if(locked.value)return false;
  try { return patch(resizeCreationShot(shot.value, Number(value), limit.value)); }
  catch (cause) { error.value = cause instanceof Error ? cause.message : "镜头时长无效";return false; }
}
function resizeInput(event:Event){if(!resize((event.target as HTMLInputElement).value))(event.target as HTMLInputElement).value=String(shot.value?.durationSeconds??"");}
function toggleAsset(asset: CreationAsset) {
  if (!shot.value) return false;
  const linked = new Set(shot.value.linkedAssetIds ?? []), excluded = new Set(shot.value.excludedAssetIds ?? []);
  if (bound(asset.id)) { linked.delete(asset.id); excluded.add(asset.id); }
  else { linked.add(asset.id); excluded.delete(asset.id); }
  return patch({ linkedAssetIds: [...linked], excludedAssetIds: [...excluded], transition: "rebuild" });
}
function toggleCharacter(name: string) {
  if (!shot.value) return false;
  const names = shot.value.characters.includes(name) ? shot.value.characters.filter(value => value !== name) : [...shot.value.characters, name];
  const looks = Object.fromEntries(Object.entries(shot.value.characterLooks).filter(([character]) => names.includes(character)));
  return patch({ characters: names, characterLooks: looks, transition: "rebuild" });
}
function characterInput(event:Event,name:string){if(!toggleCharacter(name))(event.target as HTMLInputElement).checked=shot.value?.characters.includes(name)??false;}
function assetInput(event:Event,asset:CreationAsset){if(!toggleAsset(asset))(event.target as HTMLInputElement).checked=bound(asset.id);}
function renumber(rows: CreationShot[]): CreationShot[] {
  return rows.map((item, position) => {
    const previousIndex = props.shots.findIndex(old => old.id === item.id);
    const oldPrevious = props.shots[previousIndex - 1]?.id, newPrevious = rows[position - 1]?.id;
    const changedTail = item.transition === "continue" && oldPrevious !== newPrevious;
    return { ...item, order: position + 1, ...(changedTail ? { transition: "rebuild" as const, videoUrl: undefined, videoCandidateId: undefined,
      firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined, firstFrameSource: undefined,
      firstFrameSourceCandidateId: undefined, imageUrl: undefined, imageCandidateId: undefined } : {}) };
  });
}
function move(id: string, offset: number) {
  const rows = [...props.shots], from = rows.findIndex(item => item.id === id), to = from + offset;
  if (locked.value || from < 0 || to < 0 || to >= rows.length) return;
  if(props.nativePatch){
    if(!props.nativeMove){error.value="镜头快照尚未载入，请稍后重试排序";return;}
    try{props.nativeMove(id,offset);error.value="";feedback.value="已调整镜头顺序，请核对原文覆盖与镜头衔接。";}
    catch(cause){error.value=cause instanceof Error?cause.message:"镜头排序未应用";}return;
  }
  const [item] = rows.splice(from, 1); rows.splice(to, 0, item!);
  // Original i4 only swaps records. Existing files/task IDs remain available for review.
  emit("update:shots", rows.map((item,position)=>({...item,order:position+1}))); feedback.value = "已调整镜头顺序，请核对原文覆盖与镜头衔接。";
}
function editPrompt(event:Event){const value=(event.target as HTMLTextAreaElement).value;if(value.length>20000){error.value="完整分镜提示词不能超过20000字符";return;}patch({prompt:value,promptOverride:true});}
function editFirstFramePrompt(event:Event){const value=(event.target as HTMLTextAreaElement).value;if(value.length>2000){error.value="静态首帧提示词不能超过2000字符";return;}patch({firstFramePrompt:value});}
async function copyPrompt(){const id=shot.value?.id,text=prompt.value;if(!id||!text.trim())return;try{await navigator.clipboard.writeText(text);if(shot.value?.id===id)feedback.value="已复制本镜提示词";}catch{if(shot.value?.id===id)error.value="复制失败，请选中提示词后按 Ctrl+C 复制";}}
function addShot() {
  if (!shot.value || locked.value) return;
  if (props.shots.length >= 300) { error.value = "最多保留 300 个分镜"; return; }
  if(props.nativePatch){
    if(!props.nativeSplit){error.value="镜头快照尚未载入，请稍后重试新增";return;}
    try{const selected=props.nativeSplit(shot.value.id);if(selected)selectedId.value=selected;error.value="";feedback.value="已按兼容分镜流程拆分镜头，请核对原文与镜头衔接。";}
    catch(cause){error.value=cause instanceof Error?cause.message:"当前镜头无法拆分";}return;
  }
  try {
    const pair = splitCreationShot(shot.value), rows = [...props.shots];
    const conflict=flatShotEditConflict(shot.value,{timeline:pair[0].timeline});if(conflict){error.value=conflict.message;return;}
    rows.splice(index.value, 1, ...pair);
    emit("update:shots", rows.map((item, position) => ({ ...item, order: position + 1 })));
    selectedId.value = pair[1].id; feedback.value = "已从当前时间轴拆分新增一镜，原文与总时长保持一致；拆分镜头需重新生成。"; error.value = "";
  } catch (cause) { error.value = cause instanceof Error ? cause.message : "当前镜头无法拆分"; }
}
function removeShot() {
  if (!deleteTarget.value || locked.value) return;
  if(props.nativePatch){
    if(!props.nativeDelete){error.value="镜头快照尚未载入，请稍后重试删除";return;}
    try{const selected=props.nativeDelete(deleteTarget.value.id);if(selected)selectedId.value=selected;deleteId.value="";error.value="";feedback.value="已删除镜头。请检查原文覆盖，必要时重新编排。";}
    catch(cause){error.value=cause instanceof Error?cause.message:"镜头删除未应用";}return;
  }
  const position = props.shots.findIndex(item => item.id === deleteId.value);
  const rows = renumber(props.shots.filter(item => item.id !== deleteId.value));
  emit("update:shots", rows); selectedId.value = rows[Math.min(position, rows.length - 1)]?.id || ""; deleteId.value = "";
  feedback.value = "已删除镜头。请检查原文覆盖，必要时重新编排。";
}
function generate(stage: "image" | "video") {
  if(stage==="video"&&props.queueRecoverable&&!videoUrl.value){recoverQueue();return;}
  if(stage==="video"&&durationMismatch.value){error.value="当前分镜总时长与剧本目标不一致，请先重新编排";return;}
  if (shot.value && props.perShotGenerationEnabled && !props.queueRecovering && !(stage === "video" ? props.busy || currentQueued.value : locked.value) && !props.stale && (stage === "image" || !currentOverLimit.value) && !referenceError.value) {
    const target = stage === "image" ? independentFirstFrames([shot.value.id]).find(item => item.id === shot.value!.id)! : shot.value;
    emit("generate-shot", target, stage);
  }
}
/** A user-selected still starts this shot; a previous tail remains a separate continuation mode. */
function independentFirstFrames(ids: string[]): CreationShot[] {
  const chosen = new Set(ids); let changed = false, dependent = false;
  const rows = props.shots.map(item => {
    if (chosen.has(item.id) && (item.transition === "continue" || item.firstFrameSource === "PREVIOUS_TAIL")) {
      changed = true; dependent = true;
      return { ...item, transition: "rebuild" as const, imageUrl: undefined, videoUrl: undefined, imageCandidateId: undefined,
        videoCandidateId: undefined, firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined,
        firstFrameSource: undefined, firstFrameSourceCandidateId: undefined };
    }
    dependent = dependent && item.transition === "continue";
    if (dependent) return { ...item, videoUrl: undefined, videoCandidateId: undefined, ...(item.firstFrameSource === "PREVIOUS_TAIL" ? {
      firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined, firstFrameSignatureVersion: undefined, firstFrameSource: undefined,
      firstFrameSourceCandidateId: undefined, imageUrl: undefined, imageCandidateId: undefined } : {}) };
    return item;
  });
  if (changed) emit("update:shots", rows);
  return rows;
}
function template(seconds: 15 | 30) {
  if (locked.value) return;
  const inference = { ...props.settings?.inference, template: seconds === 15 ? "短剧专用15秒分镜" as const : "短剧专用30秒分镜" as const,
    preferredDuration: seconds, timingMode: "fixed" as const, density: "relaxed" as const,
    stateReviewMode: props.settings?.inference?.stateReviewMode ?? "fast" as const, promptTemplateRevision: 4 as const };
  delete inference.speechRate;
  emit("update:settings", { ...props.settings, inference, storyboardTemplate: seconds === 15 ? "FIXED_15" : "FIXED_30", storyboardDensity: "RELAXED", directorRevision: 4 });
  emit("update:durationSeconds", seconds);
}
function toggleSelection(id: string) {
  selection.value = selection.value.includes(id) ? selection.value.filter(value => value !== id) : [...selection.value, id];
}
function batch(stage: "image" | "video", missing = false, retryFailed = false) {
  if (locked.value || props.stale || props.queueRecovering || retryFailed && props.queueRecoverable) return;
  if(stage==="video"&&durationMismatch.value){error.value="当前分镜总时长与剧本目标不一致，请先重新编排";return;}
  const failed = new Set(props.queueFailedIds ?? []);
  const ids = props.shots.filter(item => (retryFailed ? failed.has(item.id) : missing || rangeIds.value.includes(item.id))
    && (!missing || !(stage === "video" ? hasDeliveredVideo(item) : generatedUrl(item, "image")))).map(item => item.id);
  if (!ids.length) { error.value = retryFailed ? "当前没有失败镜头" : "当前范围没有待生成镜头"; return; }
  if (stage === "video" && props.shots.some(item => ids.includes(item.id) && item.durationSeconds > limit.value)) {
    error.value = `当前范围有镜头超过${limit.value}秒，请先调整时长或拆分`; return;
  }
  if (stage === "image") independentFirstFrames(ids);
  emit("generate-range", { stage, shotIds: ids, skipExisting: missing, ...(retryFailed ? { retryFailed: true } : {}) }); error.value = "";
}
function refine(ids: string[]) { if (!locked.value && !props.scriptStale && ids.length) emit("ai-refine", ids); }
function applyLocalAction() {
  if (locked.value) return;
  if (localAction.value === "repair") emit("repair"); else if (localAction.value === "restore") emit("restore-backup");
  localAction.value = null;
}
function uploadFirstFrame() {
  if (!shot.value || locked.value) return;
  uploadTargetId = shot.value.id; firstFrameInput.value?.click();
}
function receiveFirstFrame(event: Event) {
  const input = event.target as HTMLInputElement, file = input.files?.[0];
  if (file && uploadTargetId && !locked.value && props.shots.some(item => item.id === uploadTargetId)) {
    independentFirstFrames([uploadTargetId]); emit("upload-first-frame", file, uploadTargetId);
  }
  input.value = ""; uploadTargetId = "";
}
function pickFirstFrame() {
  if (!shot.value || locked.value) return;
  const id = shot.value.id; independentFirstFrames([id]); emit("pick-first-frame", id);
}
</script>

<template>
  <ContentTransition class="storyboard-layout" :view-key="`${selectedId}:${pane}:${leftPane}:${settingsPane}:${previewMode}`" preserve fill>
  <div class="storyboard-studio">
    <div class="simple-toolbar">
      <div class="simple-progress"><strong>分镜视频</strong><span>{{ videoCount }} / {{ shots.length }} 镜已生成</span><span v-if="failedVideoIds.length" class="failed-count">{{ failedVideoIds.length }} 镜{{ queueRecoverable ? '待核实' : '待重试' }}</span><span v-if="queueBusy" role="status">正在生成</span></div>
      <button v-if="aiEnabled" class="btn sm" :class="{primary:!shots.length}" :disabled="locked || filmBusy || scriptStale || !script.trim()" :title="shots.length ? '根据当前剧本重新安排分镜，已有结果保留在原任务中' : '先安排分镜，再根据已完成镜头独立生成视频提示词'" @click="emit('ai-one-click')"><VIcon name="sparkle" :size="15" />AI 一键生成分镜</button>
      <button v-if="aiEnabled && shots.length" class="btn sm" :disabled="locked || filmBusy || scriptStale" @click="emit('ai-video-prompt',shots.filter(item=>!item.promptOverride).map(item=>item.id))">AI 生成视频提示词</button>
      <button v-if="shots.length && videoCount < shots.length" class="btn primary sm" :disabled="locked || filmBusy || queueRecovering || stale || !valid || durationMismatch" @click="publishVideos"><VIcon name="play" :size="15" />{{ filmBusy ? '正在制作…' : videoCount ? `继续生成剩余 ${missingVideoCount} 镜` : '一键生成视频' }}</button>
      <button v-if="queueRecoverable" class="btn sm" :disabled="busy || queueBusy || filmBusy || queueRecovering" @click="recoverQueue"><VIcon name="refresh" :size="15" />{{ queueRecovering ? '正在核实原结果…' : '核实并找回结果' }}</button>
      <button v-else-if="failedVideoIds.length" class="btn sm" :disabled="locked || filmBusy || queueRecovering || stale" @click="batch(queueStage || 'video',true,true)"><VIcon name="refresh" :size="15" />重试失败镜头 {{ failedVideoIds.length }}</button>
      <button class="btn sm" :disabled="locked || filmBusy || !shots.length || videoCount < shots.length || composeReady === false || stale || durationMismatch" :title="composeReady === false ? '请先补齐所有镜头的视频' : '按镜头顺序合成，不重新生成视频'" @click="emit('compose')"><VIcon name="film" :size="15" />合成全部视频</button><button class="btn sm" :disabled="!finishedFilm?.url" :aria-pressed="viewingFilm" @click="viewingFilm=!viewingFilm"><VIcon name="play" :size="15" />{{ viewingFilm ? '返回分镜' : '查看正片' }}</button>
      <button class="btn ghost sm" @click="emit('request-assets')">修改人物与场景</button>
      <button class="btn ghost sm advanced-toggle" :aria-expanded="advanced" @click="advanced=!advanced; pane='visual'">{{ advanced ? '收起高级编辑' : '高级编辑' }}</button>
    </div>
    <p v-if="queueFailureText" class="queue-issue" role="status">{{ queueFailureText }}</p>
    <p class="simple-help">{{ queueRecoverable ? '部分镜头的原任务结果待核实，可免费核实并找回；已有片段保留。' : videoCount === shots.length && shots.length ? '镜头视频已齐全，可按当前顺序合成完整视频。' : videoCount ? `还缺 ${missingVideoCount} 个镜头视频，继续生成会跳过已完成片段，全部完成后自动合成。` : '先根据分镜生成视频提示词，再制作视频，完成后自动合成。' }}
      <template v-if="!queueRecoverable && missingVideoCount">每个镜头都从首帧图生成。续接镜头使用前一镜交付视频的实际尾帧，独立镜头使用本镜首帧。新建首帧会增加图片任务。</template>
      合成只拼接已有片段，不重新生成镜头。
    </p>
    <div class="advanced-toolbar" v-if="advanced"><div class="toolbar-actions"><button v-if="aiEnabled" class="btn primary sm" :disabled="locked || scriptStale" @click="emit('ai-build')"><VIcon name="sparkle" :size="15" />AI 编排分镜</button><button class="btn sm" :disabled="locked" @click="emit('build')"><VIcon name="layers" :size="15" />{{ shots.length ? '本地重新编排' : '本地编排分镜' }}</button><button class="btn ghost sm" @click="emit('request-assets')"><VIcon name="users" :size="15" />补充参考素材</button>
      <details class="toolbar-more"><summary>更多高级操作<VIcon name="chevron-down" :size="14" /></summary><div class="toolbar-menu"><button v-if="aiEnabled" class="btn sm" :disabled="locked || scriptStale" @click="emit('ai-split')">AI 拆镜</button><button v-if="aiEnabled" class="btn sm" :disabled="locked || stale || !shots.length" @click="emit('ai-detail')">AI 细化分镜</button><button v-if="aiEnabled" class="btn sm" :disabled="locked || scriptStale" @click="emit('ai-regenerate')">AI 重新编排</button><button v-if="aiEnabled" class="btn sm" :disabled="locked || scriptStale" @click="emit('calibrate-film')">校准全片素材与场景</button><button class="btn ghost sm" :disabled="locked || !(calibrationCount && calibrationCount>0)" @click="emit('export-calibration')">导出校准记录</button><button class="btn ghost sm" :disabled="locked || !shots.length" @click="emit('repair')">重新分配动作与对白时间</button><button v-if="nativePatch" class="btn ghost sm" :disabled="!shots.length" @click="emit('export-native-json')">导出分镜 JSON</button><button class="btn ghost sm" :disabled="locked || !hasBackup" @click="localAction='restore'">恢复分镜备份</button><button class="btn ghost sm" :disabled="locked || !shot" title="从当前镜头的原文时间轴拆分新增，保留对白与总时长" @click="addShot"><VIcon name="plus" :size="15" />新增分镜</button></div></details>
      <a class="btn ghost sm" :href="guideUrl" download="创作工坊使用说明.txt">使用说明</a>
    </div><span class="validation" :class="{invalid:!valid || stale}"><VIcon :name="valid && !stale ? 'check-circle' : 'alert'" :size="14" />{{ stale ? scriptStale ? '剧本待重新识别' : '分镜待重新编排' : valid ? '原文校验通过' : '原文需要校对' }}</span></div>
    <p v-if="durationMismatch" class="duration-warning" role="status">目标 {{ time(targetDurationSeconds!) }}，当前分镜 {{ time(total) }}。请按剧本目标重新编排，已有视频仍可查看。</p>
    <div class="story-canvas" aria-label="可缩放分镜画布"><div ref="panels" class="story-panels viewport-grid" :style="{zoom:viewport.zoom.value,gridTemplateColumns:advanced ? viewport.layout.value.columns : 'minmax(230px, 32%) 8px minmax(0,1fr)'}">
      <aside class="shot-list">
        <div class="list-tabs" role="tablist" aria-label="分镜资料"><button role="tab" :aria-selected="leftPane==='shots'" @click="leftPane='shots'">镜头列表 <small>{{ shots.length }}</small></button><button role="tab" :aria-selected="leftPane==='script'" @click="leftPane='script'">本集剧本</button></div>
        <div class="list-summary"><span>全文 {{ shots.length }} 镜 · {{ time(total) }}<template v-if="targetDurationSeconds != null"> · 目标 {{ time(targetDurationSeconds) }}</template></span><span>图片 {{ generatedCount }} · 视频 {{ videoCount }}</span></div>
        <div v-if="advanced" class="canvas-zoom" role="group" aria-label="分镜画布缩放"><button class="icon-action" aria-label="缩小画布" @click="viewport.zoomOut">−</button><span>{{ Math.round(viewport.zoom.value*100) }}%</span><button class="icon-action" aria-label="放大画布" @click="viewport.zoomIn">＋</button><button class="link-btn" aria-label="复位画布" @click="viewport.resetZoom">复位</button></div>
        <div v-if="advanced" class="batch-tools">
          <select class="input" v-model="rangeMode" aria-label="批量镜头范围" :disabled="locked"><option value="all">全部镜头</option><option value="selected">已选镜头</option><option value="range">镜头编号范围</option></select>
          <div v-if="rangeMode==='range'" class="range-inputs"><input class="input" type="number" min="1" :max="shots.length || 1" v-model.number="rangeStart" aria-label="开始镜头编号" :disabled="locked" /><span>至</span><input class="input" type="number" :min="rangeStart" :max="shots.length || 1" v-model.number="rangeEnd" aria-label="结束镜头编号" :disabled="locked" /></div>
          <button class="btn sm" :disabled="locked || stale || !rangeIds.length" @click="batch('image')">生成所选镜头图片</button>
          <button class="btn sm" :disabled="locked || stale || !shots.length" @click="batch('image',true)">补齐缺少的镜头图片</button>
          <button class="btn sm" :disabled="locked || stale || !rangeIds.length" @click="batch('video')">生成所选镜头视频</button>
          <button v-if="aiEnabled" class="btn sm" :disabled="locked || scriptStale || !selection.length" @click="refine(selection)">AI 优化所选</button>
          <button v-if="queueFailedIds?.length && !queueRecoverable" class="btn sm" :disabled="locked || queueRecovering || stale" @click="batch(queueStage || previewMode,false,true)">重试失败{{ (queueStage || previewMode)==='video' ? '视频' : '首帧' }} {{ queueFailedIds.length }}</button>
        </div>
        <div v-if="queueBusy || queueStatusText || queuePending" class="queue-state" role="status"><span v-if="queueBusy" class="queue-spinner" /><span>{{ queueStatusText || (queueBusy ? '正在生成' : '待继续原队列') }}</span><button v-if="queueBusy" class="link-btn" @click="emit('stop-queue')">停止后续队列</button><template v-else-if="queuePending"><button class="btn sm" :disabled="busy" @click="emit('resume-queue')">继续原队列</button><button class="link-btn" :disabled="busy" @click="emit('stop-queue')">清除后续队列</button></template></div>
        <div v-if="leftPane==='script'" class="source-script"><textarea class="input" :value="script" readonly rows="18" aria-label="分镜原始剧本" placeholder="先在剧本输入页添加原文…" /><button class="btn sm" @click="emit('back')"><VIcon name="edit" :size="14" />编辑剧本</button></div>
        <template v-else>
          <details v-if="advanced" class="generation-options"><summary>参考与生成方式<span>{{ video.referenceMode==='all' ? '首帧＋设定图' : '仅首帧' }}</span><VIcon name="chevron-down" :size="13" /></summary><div>
          <label class="field"><span>视频参考图</span><select class="input" :disabled="locked" :value="video.referenceMode==='all' ? 'all' : 'first'" aria-label="参考模式" @change="updateVideo(setVideoReferenceMode(video,($event.target as HTMLSelectElement).value as LaomaVideoSettings['referenceMode']))"><option value="all">首帧＋设定图</option><option value="first">仅首帧</option></select></label>
          <label class="field"><span>旧分镜衔接方式</span><select class="input" :disabled="locked" :value="video.carryTail?'continuous':'parallel'" aria-label="旧分镜衔接方式" @change="updateVideo(setVideoGenerationMethod(video,($event.target as HTMLSelectElement).value==='continuous'))"><option value="parallel">使用本镜设置</option><option value="continuous">尝试承接前镜尾帧</option></select></label>
</div></details>
          <article v-for="(item,position) in shots" :key="item.id" class="shot-card" :class="{selected:!viewingFilm && item.id===selectedId, 'over-limit':item.durationSeconds>limit}">
            <button class="shot-select" :aria-label="'选择分镜 '+item.order" @click="viewingFilm=false; selectedId=item.id"><span class="shot-no">{{ String(item.order).padStart(2,'0') }}</span><div><strong>{{ item.title || item.sceneName || '未命名分镜' }}</strong><p>{{ item.visual }}</p><small>{{ time(item.durationSeconds) }} · {{ item.sceneName || '待设置场景' }}</small></div></button>
            <div class="card-footer"><label class="select-shot"><input type="checkbox" :checked="selection.includes(item.id)" :aria-label="'批量选择分镜 '+item.order" :disabled="locked" @change="toggleSelection(item.id)" /></label><span>{{ item.characters.join(' / ') || '空镜或动作' }}</span><small class="shot-generation-state" :data-state="shotVideoState(item).state">{{ shotVideoState(item).label }}</small><div><button class="icon-action" :aria-label="'上移分镜 '+item.order" :disabled="locked || position===0" @click="move(item.id,-1)"><VIcon name="chevron-up" :size="13" /></button><button class="icon-action" :aria-label="'下移分镜 '+item.order" :disabled="locked || position===shots.length-1" @click="move(item.id,1)"><VIcon name="chevron-down" :size="13" /></button><button class="icon-action" :aria-label="'删除分镜 '+item.order" :disabled="locked" @click="deleteId=item.id"><VIcon name="trash" :size="13" /></button></div></div>
          </article>
          <div v-if="!shots.length" class="list-empty"><VIcon name="text" :size="26" /><strong>暂无分镜</strong><p>先从剧本编排，再编辑每个镜头。</p><button class="btn sm" @click="leftPane='script'">查看本集剧本</button></div>
        </template>
      </aside>
      <div class="pane-divider" role="separator" aria-label="调整分镜编辑区宽度" aria-orientation="vertical" :aria-valuenow="Math.round(viewport.layout.value.left)" :aria-valuemin="Math.round(viewport.layout.value.leftMin)" :aria-valuemax="Math.round(viewport.layout.value.leftMax)" :aria-valuetext="Math.round(viewport.layout.value.left)+' 像素'" title="拖动调整宽度，双击恢复；也可用左右方向键" tabindex="0" @pointerdown="viewport.start($event,'left')" @keydown="viewport.key($event,'left')" @dblclick="viewport.reset" />
      <section class="shot-editor">
        <header v-if="!viewingFilm">
          <div><span class="eyebrow">{{ shot ? 'SHOT '+String(shot.order).padStart(2,'0') : 'CURRENT SHOT' }}</span><h2>{{ shot ? shot.title || '当前分镜' : '从故事到画面' }}</h2></div>
          <div class="media-switch" role="tablist" aria-label="当前分镜媒体">
            <button role="tab" :aria-selected="previewMode==='image'" aria-label="显示分镜图" @click="previewChoice='image'"><VIcon name="image" :size="17" />{{ boundFirstFrameUrl ? '首帧图' : '分镜图' }}</button>
            <button role="tab" :aria-selected="previewMode==='video'" aria-label="显示分镜视频" @click="previewChoice='video'"><VIcon name="film" :size="17" />镜头视频</button>
          </div>
        </header>
        <div v-if="viewingFilm && finishedFilm" class="finished-film-player" aria-label="完整正片播放区">
          <header><div><span class="eyebrow">FINAL FILM</span><h2>完整正片</h2></div><button class="btn sm" @click="viewingFilm=false">返回分镜</button></header>
          <div class="full-film-stage"><video :key="finishedFilm.url" :src="finishedFilm.url" controls preload="metadata" aria-label="完整正片" :style="{aspectRatio:filmShape}" @loadedmetadata="filmMetadata" /></div>
          <footer><span>{{ finishedFilm.title || '完整视频' }}</span><RouterLink v-if="finishedFilm.workId" class="btn sm" :to="'/works/'+finishedFilm.workId">查看与下载</RouterLink></footer>
        </div>
        <template v-else-if="shot">
          <div v-if="advanced" class="pane-tabs" role="tablist" aria-label="镜头内容"><button v-for="tab in [{id:'visual',label:'画面'},{id:'timeline',label:'时间轴'},{id:'prompt',label:'提示词'}]" :key="tab.id" role="tab" :aria-selected="pane===tab.id" @click="pane=tab.id as typeof pane">{{ tab.label }}</button></div>
          <div v-if="pane==='timeline'" class="timeline-editor"><article v-for="(beat,i) in shot.timeline" :key="i"><div><span>{{ time(beat.startSeconds) }} — {{ time(beat.endSeconds) }}</span><small>{{ sourceLabel(beat.sourceBeatId) }}</small></div><strong>{{ beat.speaker || (beat.actionContinuation ? '动作延续' : '动作') }}</strong><p>{{ beat.dialogue || beat.action }}</p><small v-if="beat.actionContinuation">承接动作状态，不重复执行原动作</small></article></div>
          <div v-else :class="pane==='visual' ? 'visual-editor' : 'prompt-editor'">
            <template v-if="pane==='visual'">
            <figure class="shot-preview-card" :class="{landscape:aspectRatio==='16:9'}" aria-label="当前镜头预览">
              <div class="shot-preview">
                <VideoPlayer v-if="previewMode==='video' && videoUrl" class="shot-preview-video" :src="videoUrl" :label="shot.title" :fit-container="true" />
                <img v-else-if="previewMode==='image' && imageUrl" :src="imageUrl" :alt="`${shot.title} · ${boundFirstFrameUrl ? '本镜绑定首帧' : '分镜图'}`" />
                <div v-else class="preview-empty"><VIcon :name="previewMode==='video' ? 'film' : 'image'" :size="34" /><span>{{ previewMode==='video' ? shot.videoAssetId ? '本镜视频已交付，暂无预览' : '尚未生成本镜视频' : '尚未生成本镜图片' }}</span><p>{{ shot.sceneName }}</p></div>
              </div>
              <figcaption v-if="shot.firstFrameAssetId || previewMode==='video' && videoUrl || queueBusy && queueCurrentShotId===shot.id" class="preview-caption">
                <span v-if="previewMode==='video' && videoUrl">本镜生成视频 · 回放</span>
                <span v-if="shot.firstFrameAssetId">首帧来源 · {{ firstFrameLabel }}</span>
                <span v-if="queueBusy && queueCurrentShotId===shot.id" class="preview-progress" role="status"><span class="queue-spinner" aria-hidden="true" />{{ queueStatusText || '正在生成' }}</span>
              </figcaption>
            </figure>
            <div v-if="!imageUrl && reference?.imageUrl && previewMode==='image'" class="shot-reference"><img :src="reference.imageUrl" :alt="reference.name+'参考素材'" /><span>{{ reference.name }} · 参考素材 · 非生成结果</span></div>
            <div class="preview-actions"><span>{{ time(shot.durationSeconds) }} · {{ aspectRatio }} · {{ shot.characters.join(' / ') || '空镜或动作' }}</span><button v-if="perShotGenerationEnabled" class="btn primary sm" :disabled="busy || queueRecovering || stale || currentOverLimit || !!referenceError || currentQueued || durationMismatch" @click="generate('video')"><VIcon name="play" :size="14" />{{ currentQueued ? '已加入任务队列' : queueRecoverable && !videoUrl ? '核实本镜头结果' : currentFailed ? '重试本镜头视频' : '生成本镜头视频' }}</button><button v-if="advanced && perShotGenerationEnabled" class="btn sm" :disabled="locked || stale || !!referenceError" @click="generate('image')">生成本镜头图片</button></div>
            <div v-if="advanced" class="first-frame-input">
              <span>{{ firstFrameMode==='PREVIOUS_TAIL' ? '制作时自动采用前镜实际尾帧' : firstFrameLabel }}</span>
              <img v-if="shot.firstFrameUrl" :src="shot.firstFrameUrl" :alt="shot.title+'首帧'" />
              <div>
                <template v-if="firstFrameMode!=='PREVIOUS_TAIL'">
                  <button class="btn sm" :disabled="locked" @click="uploadFirstFrame">上传首帧</button>
                  <button class="btn sm" :disabled="locked" @click="pickFirstFrame">素材库首帧</button>
                  <button v-if="shot.firstFrameAssetId" class="btn ghost sm" :disabled="locked" @click="emit('clear-first-frame',shot.id)">移除首帧</button>
                </template>
                <button v-if="aiEnabled" class="btn sm" :disabled="locked || scriptStale" @click="refine([shot.id])">AI 优化本镜</button>
              </div>
            </div>
            <input ref="firstFrameInput" type="file" accept="image/*" class="sr-only" aria-label="上传本镜首帧文件" @change="receiveFirstFrame" />
            <label class="field"><span>镜头标题</span><input class="input" :value="shot.title" maxlength="120" aria-label="镜头标题" :onInput="scopedEdit(shot.id,event=>patch({title:(event.target as HTMLInputElement).value}))" /></label>
            <label class="field"><span>画面摘要</span><textarea class="input" :value="shot.visual" maxlength="1000" rows="4" aria-label="分镜画面描述" :onInput="structureInput(shot.id,'visual')" /></label>
            <div v-if="firstFrameMode || advanced && authoredCut" class="first-frame-decision">
              <template v-if="firstFrameMode">
                <strong>{{ firstFrameReason ? 'AI 首帧策略' : '首帧策略' }} · {{ firstFrameDecisionLabels[firstFrameMode] }}</strong>
                <span v-if="firstFrameReason">{{ firstFrameReason }}</span>
              </template>
              <strong v-else>本镜首帧</strong>
              <small v-if="firstFrameDecisionStatus">{{ firstFrameDecisionStatus }}</small>
              <details v-if="advanced && authoredCut" class="authored-cut"><summary>查看同场前后镜的分镜状态</summary><dl><div><dt>前一镜结束</dt><dd>{{ authoredCut.end }}</dd></div><div><dt>本镜起始</dt><dd>{{ authoredCut.start }}</dd></div></dl></details>
            </div>
            </template>
            <template v-else>
              <div class="prompt-heading"><span>{{ promptTitle }}</span><button v-if="aiEnabled" class="btn sm" :disabled="locked || scriptStale || shot.promptOverride" @click="emit('ai-video-prompt',[shot.id])">{{ shot.videoPrompt ? 'AI 优化视频提示词' : 'AI 生成视频提示词' }}</button><button v-if="shot.promptOverride" class="btn ghost sm" @click="emit('restore-structure-prompt',shot.id)">恢复结构提示词</button><button class="btn ghost sm" :disabled="!prompt.trim()" @click="copyPrompt">复制提示词</button></div>
              <textarea class="input full-prompt" :value="prompt" maxlength="20000" rows="18" aria-label="分镜完整提示词" placeholder="AI细化当前分镜后会在这里显示本镜专属视频提示词，也可手动编辑全文…" :onInput="scopedEdit(shot.id,editPrompt)" />
              <small>{{ prompt.length.toLocaleString('zh-CN') }} / 20,000 字</small>
              <p v-if="promptOrigin==='legacy'" class="feedback">该镜头尚无 AI 专属视频提示词，可根据已完成的分镜单独生成。</p>
            </template>
            <details v-if="videoPrompt || (pane==='visual' && (videoPrompts || videoPromptError))" :key="shot.id+':'+pane" class="submitted-prompt">
              <summary>查看实际视频提示词</summary>
              <template v-if="videoPrompt">
                <small>当前提示词来源 · {{ videoPromptSourceLabel }}</small>
                <textarea class="input" :class="{'full-prompt':pane==='prompt'}" :value="videoPrompt" readonly :rows="pane==='visual' ? 8 : 18" aria-label="实际视频提示词" />
                <small>{{ videoPrompt.length.toLocaleString('zh-CN') }} / 20,000 字</small>
              </template>
              <p v-else-if="!videoPromptError" class="feedback">暂无可提交的视频提示词</p>
              <p v-if="pane==='visual' && videoPromptError" class="errors" role="alert">{{ videoPromptError }}</p>
            </details>
            <template v-if="pane==='visual'">
              <label v-if="shot.firstFramePrompt !== undefined" class="field"><span>静态首帧提示词</span><textarea class="input" :value="shot.firstFramePrompt" maxlength="2000" rows="6" aria-label="静态首帧提示词" :onInput="scopedEdit(shot.id,editFirstFramePrompt)" /><small>描述第 0 秒的人物、环境、光线与构图；动作过程保留在完整分镜提示词中。</small></label>
              <div v-if="shot.dialogue" class="dialogue-block"><span>本镜原文对白</span><p>{{ shot.dialogue }}</p><small>对白在剧本中编辑</small></div>
            </template>
            <p v-else-if="promptError" class="errors" role="alert">{{ promptError }}</p>
          </div>
        </template>
        <div v-else class="story-empty"><VIcon name="film" :size="48" /><h3>暂无分镜</h3><button class="btn primary" :disabled="locked || stale" @click="emit('build')">开始编排<VIcon name="arrow-right" :size="16" /></button><button class="btn ghost sm" @click="emit('back')">返回完善剧本</button></div>
        <p v-if="error" class="errors" role="alert">{{ error }}</p><p v-if="feedback" class="feedback" role="status">{{ feedback }}</p>
      </section>
      <div v-show="advanced" class="pane-divider" role="separator" aria-label="调整生成面板宽度" aria-orientation="vertical" :aria-valuenow="Math.round(viewport.layout.value.right)" :aria-valuemin="Math.round(viewport.layout.value.rightMin)" :aria-valuemax="Math.round(viewport.layout.value.rightMax)" :aria-valuetext="Math.round(viewport.layout.value.right)+' 像素'" title="拖动调整宽度，双击恢复；也可用左右方向键" tabindex="0" @pointerdown="viewport.start($event,'right')" @keydown="viewport.key($event,'right')" @dblclick="viewport.reset" />
      <aside v-show="advanced" class="shot-settings">
        <div class="settings-tabs" role="tablist" aria-label="分镜制作设置"><button role="tab" :aria-selected="settingsPane==='template'" @click="settingsPane='template'">模板</button><button role="tab" :aria-selected="settingsPane==='video'" @click="settingsPane='video'">生视频</button></div>
        <template v-if="settingsPane==='template'">
          <div class="setting-heading"><span>分镜模板</span><strong>{{ selectedTemplate }}</strong></div>
          <div class="template-grid"><button v-for="seconds in [15,30] as const" :key="seconds" :class="{active:selectedTemplate===`短剧专用${seconds}秒分镜`}" :aria-pressed="selectedTemplate===`短剧专用${seconds}秒分镜`" :disabled="locked" @click="template(seconds)"><VIcon name="film" :size="19" /><strong>短剧专用{{ seconds }}秒分镜</strong></button></div>
          <label class="field"><span>项目画面风格</span><div class="readonly-value">{{ visualStyle || '未设置' }}</div></label>
        </template>
        <template v-else>
          <label class="field"><span>视频画幅</span><select class="input" :value="aspectRatio" aria-label="分镜视频画幅" @change="emit('update:aspectRatio',($event.target as HTMLSelectElement).value as '9:16'|'16:9')"><option value="9:16">9:16 · 竖屏</option><option value="16:9">16:9 · 横屏</option></select></label>
        </template>
          <div v-if="shot" class="current-shot"><h3>当前镜头</h3><label class="field"><span>场景</span><input class="input" :value="shot.sceneName" maxlength="100" aria-label="分镜场景" :onInput="structureInput(shot.id,'sceneName',{transition:'rebuild'})" /></label>
            <label class="field"><span>镜头时长（秒）</span><input class="input" type="number" min="1" :max="nativeDurationLimit??(nativeResize?300:limit)" :step="nativeResize?1:0.1" :value="shot.durationSeconds" :disabled="locked" aria-label="当前镜头时长" :onChange="scopedEdit(shot.id,resizeInput)" /></label>
            <label class="field"><span>景别</span><input class="input" :value="shot.shotSize || ''" maxlength="160" list="story-shot-sizes" aria-label="当前镜头景别" placeholder="选择或输入景别" :onInput="structureInput(shot.id,'shotSize',{transition:'rebuild'})" /><datalist id="story-shot-sizes"><option v-for="value in ['大远景','远景','全景','中景','近景','特写','大特写']" :key="value" :value="value" /></datalist></label>
            <label class="field"><span>运镜</span><input class="input" :value="shot.camera || ''" maxlength="160" list="story-camera-movements" aria-label="当前镜头运镜" placeholder="选择或输入运镜" :onInput="structureInput(shot.id,'camera')" /><datalist id="story-camera-movements"><option v-for="value in ['固定','缓慢推近','拉远','横移','跟随','摇镜','环绕']" :key="value" :value="value" /></datalist></label>
            <label class="field"><span>机位</span><input class="input" :value="shot.cameraPosition || ''" maxlength="160" list="story-camera-positions" aria-label="当前镜头机位" placeholder="选择或输入机位" :onInput="structureInput(shot.id,'cameraPosition',{transition:'rebuild'})" /><datalist id="story-camera-positions"><option v-for="value in ['平视','俯拍','仰拍','正面','侧面','背面','过肩','主观视角']" :key="value" :value="value" /></datalist></label>
            <fieldset v-if="characters.length" class="cast-selection"><legend>出镜人物</legend><label v-for="character in characters" :key="character.id"><input type="checkbox" :checked="shot.characters.includes(character.name)" :aria-label="'出镜人物 '+character.name" :onChange="scopedEdit(shot.id,event=>characterInput(event,character.name))" /><span>{{ character.name }}</span></label></fieldset>
            <fieldset v-for="kind in ['scene','prop']" :key="kind" v-show="bindableAssets.some(asset=>asset.kind===kind)" class="cast-selection"><legend>{{ kind==='scene' ? '场景素材' : '物品素材' }}</legend><label v-for="asset in bindableAssets.filter(item=>item.kind===kind)" :key="asset.id"><input type="checkbox" :checked="bound(asset.id)" :aria-label="(kind==='scene' ? '关联场景 ' : '关联物品 ')+asset.name" :disabled="locked" :onChange="scopedEdit(shot.id,event=>assetInput(event,asset))" /><span>{{ asset.name }}</span></label></fieldset>

            <label class="field"><span>动作开始状态</span><textarea class="input" rows="2" :value="shot.startState" maxlength="500" @input="patch({startState:($event.target as HTMLTextAreaElement).value})" /></label><label class="field"><span>动作结束状态</span><textarea class="input" rows="2" :value="shot.endState" maxlength="500" @input="patch({endState:($event.target as HTMLTextAreaElement).value})" /></label>
          </div>
        <div v-if="validationErrors.length || stale" class="errors" role="alert"><p v-if="stale">剧本已改变，需要重新识别与编排。</p><p v-for="message in validationErrors.slice(0,4)" :key="message">{{ message }}</p></div>
        <div v-if="overLimit.length" class="errors" role="alert">镜头 {{ overLimit.map(item=>item.order).join('、') }} 超过当前模型 {{ limit }} 秒上限，请调整时长或拆分镜头。</div>
        <div v-if="referenceError" class="errors" role="alert">{{ referenceError }}</div>
        <div class="publish"><button class="btn primary" :disabled="locked || !shots.length || !valid || stale || !!overLimit.length || !!referenceError" @click="emit('publish')"><VIcon name="play-fill" :size="15" />生成视频</button></div>
      </aside>
    </div></div>
    <div class="filmstrip"><div class="strip-label"><VIcon :name="previewMode==='image' ? 'image' : 'film'" :size="15" /><span>{{ previewMode==='image' ? '分镜图' : '分镜视频' }}</span></div><div ref="filmstripTrack" class="strip-shots" :class="{dragging:filmstripDragging}" role="group" aria-label="分镜缩略列表" tabindex="0" @wheel="scrollFilmstrip" @pointerdown="startFilmstripDrag" @pointermove="moveFilmstripDrag" @pointerup="endFilmstripDrag" @pointercancel="endFilmstripDrag" @pointerleave="leaveFilmstrip" @lostpointercapture="endFilmstripDrag" @click.capture="filmstripClick" @dragstart.prevent><button v-for="item in shots" :key="item.id" :ref="element=>bindFilmstripItem(item.id,element)" :data-shot-id="item.id" :class="{active:item.id===selectedId}" :aria-current="item.id===selectedId?'true':undefined" :aria-label="'缩略分镜 '+item.order" @click="viewingFilm=false; selectedId=item.id"><img v-if="generatedUrl(item,'image')" :src="generatedUrl(item,'image')" :alt="'分镜 '+item.order+'生成图片'" /><VIcon v-else name="film" :size="20" /><span>{{ String(item.order).padStart(2,'0') }}</span><small>{{ time(item.durationSeconds) }}</small><i v-if="generatedUrl(item,'video')" title="已有生成视频"><VIcon name="play-fill" :size="10" /></i></button><span v-if="!shots.length" class="strip-empty">编排后在这里快速切换镜头</span></div></div>
    <ModalDialog :open="!!localAction" :title="localAction==='repair'?'校准并修复分镜':'恢复分镜备份'" @close="localAction=null"><p>{{ localAction==='repair' ? '将按当前原文和导演设置校准镜头结构，保留未变化的镜头；变化镜头的旧生成关联会清除。当前分镜会先保留为备份。' : '将使用备份替换当前分镜编辑。当前分镜会先保留，可再次恢复；剧本、素材和已提交任务保留。' }}</p><template #footer><button class="btn" :disabled="locked" @click="localAction=null">取消</button><button class="btn primary" :disabled="locked" @click="applyLocalAction">{{ localAction==='repair'?'校准并修复':'恢复备份' }}</button></template></ModalDialog>
    <ModalDialog :open="!!deleteTarget" title="删除分镜" @close="deleteId=''"><p>将从当前项目移除“{{ deleteTarget?.title }}”（分镜 {{ deleteTarget?.order }}）。剧本原文、素材、已生成文件、服务器任务及计费记录保留。缺失的对白与动作会在校验中提示，后续生成前需补全或重新编排。</p><template #footer><button class="btn" @click="deleteId=''">取消</button><button class="btn primary" :disabled="locked" @click="removeShot">删除分镜</button></template></ModalDialog>
  </div>
  </ContentTransition>
</template>

<style scoped>
.queue-issue { margin:0;padding:0 22px 8px;color:var(--warning);font-size:12px;line-height:1.6; }
.submitted-prompt{margin:16px 0}
.submitted-prompt>summary{cursor:pointer;font-size:12px;margin-bottom:12px}
.submitted-prompt>small{display:block;margin:6px 0;font-size:10px;color:var(--faint)}
.submitted-prompt textarea{width:100%;resize:vertical;font-size:12px;line-height:1.9}
.first-frame-decision{display:grid;gap:4px;margin:0 0 14px;font-size:12px;line-height:1.6;color:var(--muted)}
.first-frame-decision>strong{font-weight:550;color:var(--text)}
.first-frame-decision>small{font-size:11px;color:var(--faint)}
/* Set both bounds before mounting media so its intrinsic size cannot expand the grid track. */
.shot-preview-card {
  --preview-height: clamp(240px, 55dvh, 452px);
  --preview-ratio: 9 / 16;
  width: min(100%, calc(var(--preview-height) * var(--preview-ratio)));
  margin: 0 auto;
}
.shot-preview-card.landscape { --preview-ratio: 16 / 9; }
.shot-preview {
  position: relative;
  display: grid;
  grid-template: minmax(0, 1fr) / minmax(0, 1fr);
  place-items: center;
  width: 100%;
  aspect-ratio: var(--preview-ratio);
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface-soft);
}
.shot-preview > img,
.shot-preview > .shot-preview-video:not(:fullscreen) {
  position: absolute;
  inset: 0;
  display: block;
  width: 100%;
  height: 100%;
}
.shot-preview > img { object-fit: contain; }
.shot-preview > .shot-preview-video:not(:fullscreen) { display: flex; }
.preview-caption {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 10px;
  padding: 8px 0 2px;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.5;
}
.preview-progress { display: inline-flex; align-items: center; gap: 6px; }
.shot-editor > header { flex-wrap: wrap; }
.shot-editor > header > div:first-child { min-width: 0; overflow-wrap: anywhere; }
.authored-cut summary{cursor:pointer}.authored-cut dl{display:grid;gap:6px;margin:6px 0 0}.authored-cut dl>div{display:grid;grid-template-columns:max-content minmax(0,1fr);gap:8px}.authored-cut dd{margin:0;white-space:pre-wrap}
.duration-warning{flex:none;margin:0;padding:10px 22px;color:var(--warning);border-bottom:1px solid var(--border);font-size:12px;line-height:1.7}.simple-progress{flex-wrap:wrap}.simple-progress>.failed-count{color:var(--warning)}.shot-generation-state{font-size:10px;white-space:nowrap;color:var(--muted);padding:2px 6px;border:1px solid var(--border);border-radius:4px;line-height:1.5}.shot-generation-state[data-state=failed]{color:var(--warning)}.shot-generation-state[data-state=running]{color:var(--text);background:var(--primary-soft)}
.finished-film-player { height:100%;min-height:0;display:flex;flex-direction:column;gap:16px; }.finished-film-player>header,.finished-film-player>footer { display:flex;align-items:center;justify-content:space-between;gap:12px; }.finished-film-player>footer { font-size:12px;color:var(--muted); }.full-film-stage { flex:1;min-height:180px;display:flex;align-items:center;justify-content:center;overflow:hidden;border:1px solid var(--border);border-radius:10px;background:var(--surface-soft); }.full-film-stage video { display:block;width:auto;height:auto;max-width:100%;max-height:100%;object-fit:contain; }

.simple-toolbar { display:flex;align-items:center;gap:10px;padding:14px 22px 8px;flex-wrap:wrap; }.simple-progress { display:flex;align-items:center;gap:10px;margin-right:auto;font-size:14px; }.simple-progress>span { color:var(--muted);font-size:12px; }.simple-help { margin:0;padding:0 22px 12px;color:var(--muted);font-size:12px;line-height:1.6;border-bottom:1px solid var(--border); }.advanced-toolbar { display:flex;align-items:center;gap:12px;padding:10px 22px;border-bottom:1px solid var(--border);flex-wrap:wrap; }

.media-switch button { display: inline-flex !important; align-items: center; gap: 5px; white-space: nowrap; }
.batch-tools{display:flex;flex-wrap:wrap;gap:6px;padding-bottom:12px}.batch-tools>.input{width:100%;font-size:11px;height:30px}.batch-tools .btn{font-size:10px;padding:7px 9px}.range-inputs{width:100%;display:flex;align-items:center;gap:8px;font-size:11px}.range-inputs input{min-width:0;width:calc(50% - 15px);height:30px;font-size:11px}.queue-state{display:flex;align-items:center;flex-wrap:wrap;gap:8px;font-size:11px;color:var(--muted);padding:0 0 14px;line-height:1.7}.queue-spinner{display:inline-block;flex:none;width:14px;height:14px;border:2px solid var(--border);border-top-color:var(--text);border-radius:50%;animation:story-spin 1s linear infinite}.first-frame-input{display:flex;gap:10px;flex-wrap:wrap;align-items:center;padding-bottom:18px;font-size:11px;color:var(--muted)}.first-frame-input>div{display:flex;gap:6px;flex-wrap:wrap}.first-frame-input>img{width:48px;height:48px;object-fit:contain;border:1px solid var(--border);border-radius:5px}.select-shot{display:flex;align-items:center}.select-shot input{margin:0}@keyframes story-spin{to{transform:rotate(360deg)}}@media(prefers-reduced-motion:reduce){.queue-spinner{animation:none}}.shot-card.over-limit{border-color:var(--warning)}
.storyboard-studio{height:100%;display:flex;flex-direction:column;min-height:0;background:var(--surface)}.story-toolbar{display:flex;align-items:center;justify-content:space-between;gap:16px;border-bottom:1px solid var(--border);padding:12px 18px;flex:none}.toolbar-actions{display:flex;gap:6px;flex-wrap:wrap}.toolbar-actions .btn{font-size:11px}.validation{display:flex;align-items:center;gap:5px;color:var(--muted);font-size:10px;white-space:nowrap}.validation.invalid{color:var(--warning)}.story-panels{display:grid;grid-template-columns:minmax(0,1.4fr) minmax(300px,1fr) 270px;flex:1;min-height:0}
.shot-list{overflow:auto;padding:0 13px 20px;border-right:1px solid var(--border);min-width:0}.list-tabs,.settings-tabs{display:flex;border-bottom:1px solid var(--border)}.list-tabs{position:sticky;top:0;background:var(--surface);z-index:1}.list-tabs>button,.settings-tabs>button{background:none;border:0;border-bottom:2px solid transparent;flex:1;padding:17px 5px;font-size:12px;color:var(--faint)}.list-tabs>button[aria-selected=true],.settings-tabs>button[aria-selected=true]{border-bottom-color:var(--text);color:var(--text)}.list-tabs small{font-size:10px;margin-left:5px}.list-summary{display:flex;justify-content:space-between;gap:8px;flex-wrap:wrap;color:var(--faint);font-size:10px;line-height:1.8;padding:14px 2px}.shot-card{border:1px solid var(--border);background:var(--surface);border-radius:9px;margin-bottom:10px;overflow:hidden}.shot-card.selected{background:var(--primary-soft);border-color:var(--border-strong)}.shot-select{width:100%;display:flex;gap:12px;text-align:left;padding:13px 12px;background:none;border:0;min-width:0}.shot-no{font-size:16px;line-height:1.3;font-weight:500;color:var(--faint);flex:none}.shot-select>div{min-width:0}.shot-select strong{font-size:12px;line-height:1.7;font-weight:500;display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.shot-select p{font-size:11px;line-height:1.9;color:var(--muted);display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden;margin:7px 0}.shot-select small{font-size:10px;color:var(--faint)}.card-footer{display:flex;justify-content:space-between;align-items:center;gap:10px;padding:4px 10px 9px 40px}.card-footer>span{font-size:9px;color:var(--faint);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.card-footer>div{display:flex;gap:1px;flex:none}.icon-action{display:grid;place-items:center;background:none;border:0;border-radius:4px;padding:4px;color:var(--faint)}.icon-action:hover:not(:disabled){background:var(--bg-mint);color:var(--text)}.icon-action:disabled{cursor:default;color:var(--border-strong)}.source-script{padding-top:4px}.source-script textarea{font-size:12px;line-height:2;resize:vertical;min-height:250px}.source-script p{font-size:10px;line-height:1.9;color:var(--faint)}.list-empty{display:flex;flex-direction:column;align-items:center;padding:50px 10px;gap:15px;color:var(--faint);text-align:center}.list-empty strong{font-size:12px;font-weight:400}.list-empty p{font-size:11px;line-height:1.9;margin:0}
.shot-editor{min-width:0;overflow:auto;padding:19px 22px}.shot-editor>header{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:17px}.eyebrow{font-size:10px;letter-spacing:1.4px;color:var(--faint)}h2{font-size:17px;font-weight:550;margin:6px 0 0}.media-switch{display:flex;border:1px solid var(--border);border-radius:8px;padding:3px;gap:3px}.media-switch button{display:grid;place-items:center;padding:6px;border:0;background:none;border-radius:5px;color:var(--faint)}.media-switch button[aria-selected=true]{background:var(--primary-soft);color:var(--text)}.pane-tabs{display:flex;gap:3px;margin-bottom:15px;border-bottom:1px solid var(--border)}.pane-tabs button{font-size:11px;border:0;border-bottom:2px solid transparent;background:none;padding:8px 14px;color:var(--faint)}.pane-tabs button[aria-selected=true]{border-bottom-color:var(--text);color:var(--text)}.preview-empty{display:flex;flex-direction:column;align-items:center;gap:17px;color:var(--faint);font-size:12px;padding:25px}.preview-empty p{font-size:11px;margin:0}.preview-actions{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin:12px 0 21px}.preview-actions>span{font-size:10px;color:var(--faint)}.visual-editor>.field{margin-bottom:17px}.field{font-size:11px;color:var(--muted);gap:7px}.field>.input{font-size:12px;line-height:1.9}.field>small{font-size:10px;line-height:1.8;color:var(--faint)}.dialogue-block{margin-top:20px;border-left:2px solid var(--border-strong);padding-left:14px}.dialogue-block>span{font-size:10px;color:var(--faint)}.dialogue-block p{white-space:pre-wrap;font-size:12px;line-height:1.9}.dialogue-block small{font-size:10px;line-height:1.8;color:var(--faint)}.timeline-editor article{padding:16px;border:1px solid var(--border);border-radius:9px;margin-bottom:11px}.timeline-editor article>div{display:flex;justify-content:space-between;font-size:11px;color:var(--faint);margin-bottom:12px;gap:10px}.timeline-editor strong{font-size:12px;font-weight:500}.timeline-editor p{font-size:12px;line-height:1.9;white-space:pre-wrap}.timeline-editor small,.prompt-editor small{font-size:10px;color:var(--faint)}.prompt-editor>p{font-size:11px;color:var(--muted);line-height:1.9}.prompt-editor textarea{font-size:12px;line-height:1.9}.prompt-editor>small{display:block;margin:8px 0;text-align:right}.story-empty{min-height:480px;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:18px;color:var(--faint);text-align:center}.story-empty h3{font-size:15px;font-weight:500;margin:5px 0 0}.story-empty p{font-size:11px;line-height:2;margin:0 0 7px}.feedback{font-size:11px;line-height:1.9;color:var(--muted)}
.shot-settings{border-left:1px solid var(--border);overflow:auto;display:flex;flex-direction:column;gap:20px;padding:0 18px 20px;min-width:0}.settings-tabs{flex:none;margin-bottom:2px}.setting-heading>span{font-size:11px;color:var(--faint);display:block;margin-bottom:9px}.setting-heading strong{font-size:12px;font-weight:500}.setting-heading p,.setting-note{font-size:10px;color:var(--faint);line-height:1.9;margin:9px 0 0}.template-grid{display:grid;grid-template-columns:1fr 1fr;gap:8px}.template-grid button{display:flex;flex-direction:column;align-items:flex-start;gap:11px;text-align:left;padding:14px 11px;border:1px solid var(--border);border-radius:9px;background:none;color:var(--muted)}.template-grid button.active{background:var(--primary-soft);border-color:var(--border-strong);color:var(--text)}.template-grid strong{font-size:11px;font-weight:500}.template-grid small{font-size:9px;line-height:1.8;color:var(--faint)}.readonly-value{font-size:12px;border:1px solid var(--border);border-radius:8px;padding:11px 12px;color:var(--muted)}.template-note{display:flex;gap:7px;color:var(--faint);font-size:10px;line-height:1.9}.template-note svg{margin-top:3px}.template-note p{margin:0}.current-shot{border-top:1px solid var(--border);padding-top:19px;display:flex;flex-direction:column;gap:17px}h3{font-size:13px;font-weight:550;margin:0}.cast-selection{border:0;margin:0;padding:0;display:flex;flex-wrap:wrap;gap:8px 12px}.cast-selection legend{font-size:11px;color:var(--muted);margin-bottom:10px}.cast-selection label{display:flex;align-items:center;gap:5px;font-size:11px}.cast-selection input{accent-color:var(--primary);margin:0}.cast-selection small{flex-basis:100%;font-size:10px;color:var(--faint);line-height:1.8}.publish{margin-top:auto;padding-top:15px}.publish>.btn{width:100%;font-size:11px;justify-content:center}.publish p{font-size:10px;color:var(--faint);line-height:1.9;margin:11px 0 0}.errors{font-size:11px;color:var(--warning);line-height:1.9}
.filmstrip{display:flex;align-items:center;gap:9px;overflow:hidden;min-width:0;max-width:100%;padding:12px 18px;border-top:1px solid var(--border);flex:none;min-height:85px}.strip-shots{display:flex;align-items:center;gap:9px;flex:1;min-width:0;max-width:100%;overflow-x:auto;overflow-y:hidden;overscroll-behavior-x:contain;scrollbar-width:none;padding:2px}.strip-shots{cursor:grab;touch-action:pan-x;user-select:none}.strip-shots.dragging{cursor:grabbing}.strip-shots::-webkit-scrollbar{display:none}.strip-label{display:flex;flex-direction:column;align-items:center;gap:7px;color:var(--faint);font-size:10px;flex:none;padding-right:12px;border-right:1px solid var(--border);margin-right:4px}.strip-shots>button{display:flex;position:relative;gap:9px;align-items:center;padding:7px 10px;border:1px solid var(--border);background:var(--surface);border-radius:7px;flex:none;font-size:11px;min-height:54px}.strip-shots>button.active{background:var(--primary-soft);border-color:var(--border-strong)}.filmstrip img{width:60px;height:38px;object-fit:contain;border-radius:3px}.filmstrip small{font-size:10px;color:var(--faint)}.filmstrip i{position:absolute;top:3px;left:3px;border:1px solid var(--border);border-radius:3px;display:grid;place-items:center;width:15px;height:15px;background:var(--surface)}.strip-empty{font-size:11px;color:var(--faint);margin-left:10px}
@media(max-width:1300px){.story-panels{grid-template-columns:225px minmax(260px,1fr) 235px}.shot-editor{padding:18px 15px}.shot-settings{padding:0 14px 18px}.validation{display:none}.toolbar-actions .btn{font-size:10px}}
@media(max-width:1000px){.story-panels{grid-template-columns:205px minmax(0,1fr);overflow:auto}.shot-settings{grid-column:1/-1;border-top:1px solid var(--border);border-left:0;display:grid;grid-template-columns:1fr 1fr;gap:20px;padding:0 18px 20px;overflow:visible}.settings-tabs{grid-column:1/-1}.publish,.errors,.current-shot{grid-column:1/-1}.shot-editor,.shot-list{overflow:visible}.story-toolbar{padding:10px 12px}.filmstrip{padding:10px 12px}}
@media(max-width:650px){.story-panels{grid-template-columns:minmax(0,1fr)}.shot-list{border-right:0;border-bottom:1px solid var(--border);max-height:330px;overflow:auto}.shot-settings{display:flex}.source-script textarea{min-height:180px}.story-empty{min-height:300px}.story-toolbar .btn{padding:7px 8px}}

.storyboard-layout{height:100%;overflow:hidden}.storyboard-studio{height:100%;overflow:hidden}.story-canvas{min-height:0;overflow:auto;scrollbar-width:none}.story-panels.viewport-grid{min-height:0;height:100%;grid-template-rows:minmax(0,1fr)}.viewport-grid>.shot-list,.viewport-grid>.shot-editor,.viewport-grid>.shot-settings{min-height:0;overscroll-behavior-y:contain;scrollbar-width:none}
.storyboard-layout :deep(*::-webkit-scrollbar){display:none}.storyboard-layout :deep(*){scrollbar-width:none}
.story-toolbar{padding:10px 18px;min-height:56px;gap:12px}.toolbar-actions{align-items:center;gap:8px;flex-wrap:wrap}.toolbar-actions .btn{min-height:32px;padding:7px 11px;border-radius:7px;font-size:11px;text-decoration:none}.toolbar-more{position:relative}.toolbar-more>summary{display:flex;align-items:center;gap:7px;padding:8px 10px;cursor:pointer;font-size:11px;color:var(--muted);list-style:none;border-radius:7px}.toolbar-more>summary::-webkit-details-marker{display:none}.toolbar-more[open]>summary{background:var(--primary-soft);color:var(--text)}.toolbar-menu{position:absolute;z-index:15;top:calc(100% + 5px);left:0;width:230px;padding:6px;display:flex;flex-direction:column;gap:2px;border:1px solid var(--border);border-radius:10px;background:var(--surface);box-shadow:var(--shadow-lg)}.toolbar-menu>.btn{justify-content:flex-start;width:100%;text-align:left;border:0;background:none;white-space:normal;min-height:35px;padding:8px 11px}.toolbar-menu>.btn:hover:not(:disabled){background:var(--primary-soft)}
.batch-tools{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:7px;padding-bottom:14px}.batch-tools>select,.batch-tools>.range-inputs{grid-column:1/-1}.batch-tools>.btn{font-size:11px;min-height:33px;line-height:1.45;padding:7px 9px;white-space:normal;justify-content:center}
.shot-list .input,.shot-settings .input{min-height:36px;font-size:12px;line-height:1.6;border-radius:8px;padding:8px 10px}.shot-list select.input,.shot-settings select.input{height:36px;cursor:pointer;background-color:var(--surface)}.shot-list .input:focus-visible,.shot-settings .input:focus-visible{outline:2px solid var(--border-strong);outline-offset:2px}.shot-settings .field{gap:7px}.shot-settings .field>input[type=number]{height:36px}
.generation-options{border:1px solid var(--border);border-radius:8px;margin:0 0 13px}.generation-options>summary{display:flex;align-items:center;flex-wrap:wrap;gap:5px;padding:10px 11px;cursor:pointer;font-size:11px;list-style:none}.generation-options>summary::-webkit-details-marker{display:none}.generation-options>summary>span{font-size:10px;color:var(--muted);flex:1;min-width:70px}.generation-options>div{display:grid;gap:12px;padding:2px 11px 12px}
.shot-reference{display:flex;align-items:center;gap:9px;margin:10px 0;font-size:10px;color:var(--muted)}.shot-reference img{width:46px;height:38px;object-fit:contain;border:1px solid var(--border);border-radius:5px}.card-footer .icon-action{width:28px;height:28px}.shot-select{padding:14px}.shot-select p{-webkit-line-clamp:2}
@media(max-width:1000px){.viewport-grid>.shot-settings{overflow:auto;min-height:0}.story-toolbar{padding:8px 12px}.toolbar-actions{gap:5px}.toolbar-actions .btn{padding:7px 8px}}
</style>

<style scoped>
.finished-film-player { height:100%;min-height:0;display:flex;flex-direction:column;gap:16px; }.finished-film-player>header,.finished-film-player>footer { display:flex;align-items:center;justify-content:space-between;gap:12px; }.finished-film-player>footer { font-size:12px;color:var(--muted); }.full-film-stage { flex:1;min-height:180px;display:flex;align-items:center;justify-content:center;overflow:hidden;border:1px solid var(--border);border-radius:10px;background:var(--surface-soft); }.full-film-stage video { display:block;width:auto;height:auto;max-width:100%;max-height:100%;object-fit:contain; }

.simple-toolbar { display:flex;align-items:center;gap:10px;padding:14px 22px 8px;flex-wrap:wrap; }.simple-progress { display:flex;align-items:center;gap:10px;margin-right:auto;font-size:14px; }.simple-progress>span { color:var(--muted);font-size:12px; }.simple-help { margin:0;padding:0 22px 12px;color:var(--muted);font-size:12px;line-height:1.6;border-bottom:1px solid var(--border); }.advanced-toolbar { display:flex;align-items:center;gap:12px;padding:10px 22px;border-bottom:1px solid var(--border);flex-wrap:wrap; }

.story-canvas{flex:1;min-height:0;overflow:auto}.story-panels.viewport-grid{height:100%;min-height:380px;gap:0;overflow:hidden}.viewport-grid>.shot-list{grid-column:1;grid-row:1;max-height:none;overflow:auto;border-right:0;border-bottom:0}.viewport-grid>.shot-editor{grid-column:3;grid-row:1;overflow:auto}.viewport-grid>.shot-settings{grid-column:5;grid-row:1;display:flex;flex-direction:column;overflow:auto;border-left:0;border-top:0}.pane-divider{grid-row:1;position:relative;cursor:col-resize;touch-action:none;outline:none;min-height:100%;-webkit-app-region:no-drag}.pane-divider::after{content:"";position:absolute;top:0;bottom:0;width:1px;left:3px;background:var(--border)}.pane-divider:hover,.pane-divider:focus-visible{background:var(--primary-soft)}.pane-divider:focus-visible::after{background:var(--text)}.canvas-zoom{display:flex;align-items:center;justify-content:flex-end;gap:8px;padding:0 0 13px;font-size:11px;color:var(--muted)}.canvas-zoom>span{min-width:36px;text-align:center;font-variant-numeric:tabular-nums}.canvas-zoom .icon-action{font-size:17px;width:24px;height:24px}.canvas-zoom .link-btn{font-size:11px}.prompt-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;font-size:12px;color:var(--muted);margin-bottom:10px}.full-prompt{width:100%;height:360px;min-height:280px;resize:vertical;line-height:1.9}
</style>
