<script setup lang="ts">
import { useStudioFinishedFilm } from "@/composables/use-studio-finished-film";
import { reconcileScriptAssets,reconcileRecognizedAssets } from "@/creation/script-assets";
import StudioTaskProgress from "@/components/studio/StudioTaskProgress.vue";
import { assetImageInputIssue, hasAssetImage, isUnnamedAssetDraft, missingAssetImages } from "@/creation/asset-workflow";
import { originalStoryboardJson, originalCalibrationRecord } from "@/creation/native-storyboard-export";
import { buildCompatibleStoryboard } from "@/creation/compatible-storyboard";
import { resizeCreationShot } from "@/creation/shot-editing";
import { patchCompatibleStudioShot,moveCompatibleStudioShot,splitCompatibleStudioShot,deleteCompatibleStudioShot,replaceCompatibleStudioShots,restoreCompatibleStudioPrompt } from "@/creation/compatible-shot-edit";
import type { FrozenOriginalCalibrationRequest } from "@/creation/studio-original-calibration";
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import ScriptCreatorStudio from "@/components/studio/ScriptCreatorStudio.vue";
import { defaultScriptCreationBrief, validatedScriptCreationBrief, type ScriptCreationBrief } from "@/creation/script-creation";
import ScriptStudio from "@/components/studio/ScriptStudio.vue";
import CastStudio from "@/components/studio/CastStudio.vue";
import StoryboardStudio from "@/components/studio/StoryboardStudio.vue";
import MediaStudio from "@/components/studio/MediaStudio.vue";
import StudioOverview from "@/components/studio/StudioOverview.vue";
import StudioAiPanel from "@/components/studio/StudioAiPanel.vue";
import StudioReferencePicker from "@/components/studio/StudioReferencePicker.vue";
import StudioLocalProjectsDialog from "@/components/studio/StudioLocalProjectsDialog.vue";
import { useStudioLocalProjects } from "@/composables/use-studio-local-projects";
import { originalProjectionCurrent } from "@/creation/original-storyboard-state";
import { repairOriginalStudioDocument } from "@/creation/original-repair-workflow";
import { patchOriginalStudioShot,resizeOriginalStudioShot,type OriginalStudioShotPatch } from "@/creation/original-shot-edit";
import { studioAiTransport, useStudioAi } from "@/composables/use-studio-ai";
import { useStudioGeneration } from "@/composables/use-studio-generation";
import { useStudioStoryboardResults } from "@/composables/use-studio-storyboard-results";
import { useStudioShotGeneration } from "@/composables/use-studio-shot-generation";
import { studioFilmSource, useStudioFilm } from "@/composables/use-studio-film";
import { studioTargetDurationSeconds } from "@/creation/studio-target-duration";
import { studioFirstFrameMode, studioVideoPrompt, studioVideoPromptOrigin, type StudioVideoPromptOrigin } from "@/creation/studio-video-input";
import { useStudioAssetPipeline } from "@/composables/use-studio-asset-pipeline";
import { useStudioSetupFlow } from "@/composables/use-studio-setup-flow";
import { useStudioVideoPromptFlow } from "@/composables/use-studio-video-prompt-flow";
import { assertStudioTargetDuration } from "@/creation/studio-target-duration";
import { buildDirectedStoryboards, repairStoryboards, restoreStoryboardBackup, withStoryboardBackup } from "@/creation/storyboard-workflow";
import { resolvedFailedStudioStoryboard, type StudioAiOperation } from "@/creation/studio-ai-result";
import { migrateNewMediaDrafts, type MediaStudioSeed } from "@/components/studio/use-media-studio";
import { useSession } from "@/stores/session";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import { useStudioDocument } from "@/composables/use-studio-document";
import { assetGenerationOrder, buildStoryboards, parseScreenplay, validateDialogueCoverage, compileFirstFramePrompt, resolveShotAssets } from "@/creation/algorithms";
import { readStudio, studioPlanDraft, type StudioDocument } from "@/creation/studio-document";
import type { CreationAsset, CreationShot } from "@/creation/types";
import type { PlanDetail } from "@/types/content";
import type { CanvasCandidate } from "@/types/creative";
import { assetApi, modelApi, workbenchApi } from "@/api/modules";
import { downloadBinary, errorMessage, getToken, http } from "@/api/http";
import { generationGuardText, unfinishedTask } from "@/utils/generation-guard";
import { definiteStudioSubmissionFailure, readStudioSubmission, studioSubmissionFromQuote, submitStudioPlan, type StudioPlanSubmission } from "@/utils/studio-plan-submission";

defineOptions({name:"StudioPage"});
const route=useRoute(), router=useRouter(), session=useSession(), library=useLibrary(), toast=useToast();
const projectId=computed(()=>{const id=Number(route.params.projectId);return Number.isSafeInteger(id)&&id>0?id:null;});
const ownerId=computed(()=>session.profile?.id ?? null);
const scopeKey=computed(()=>`${ownerId.value ?? 'anonymous'}:${projectId.value ?? 'new'}`);
const studio=useStudioDocument(projectId,ownerId);
const document=studio.document;
const firstFrameModes=computed(()=>Object.fromEntries(document.value.shots.map(shot=>[shot.id,studioFirstFrameMode(document.value,shot)??"MANUAL"] as const)));
const submittedVideoPrompts=computed(()=>{
  const prompts:Record<string,string>={},errors:Record<string,string>={},origins:Record<string,StudioVideoPromptOrigin>={};
  for(const shot of document.value.shots){origins[shot.id]=studioVideoPromptOrigin(document.value,shot);try{prompts[shot.id]=studioVideoPrompt(document.value,shot);}catch(cause){errors[shot.id]=errorMessage(cause);}}
  return {prompts,errors,origins};
});
const tabs=[{id:"image",label:"图片创作",icon:"image",detail:"让灵感成为画面"},{id:"video",label:"视频创作",icon:"video",detail:"从一个镜头开始"},{id:"write",label:"创作剧本",icon:"edit",detail:"从一个想法开始"},{id:"script",label:"剧本编辑",icon:"text",detail:"故事的起点"},{id:"cast",label:"角色与场景",icon:"users",detail:"建立视觉档案"},{id:"storyboard",label:"分镜制作",icon:"film",detail:"从故事到银幕"}] as const;
type Tab=typeof tabs[number]["id"];
type Workshop="creative"|"media";
const section=computed<Workshop|"overview">(()=>{
  if(["overview","creative","media"].includes(String(route.query.section)))return route.query.section as Workshop|"overview";
  return route.query.tab ? ["image","video"].includes(String(route.query.tab)) ? "media" : "creative" : "overview";
});
const activeTabs=computed(()=>section.value==="media"?tabs.slice(0,2):tabs.slice(2));
const tab=computed<Tab>(()=>activeTabs.value.some(t=>t.id===route.query.tab)?route.query.tab as Tab:section.value==="media"?"image":document.value.script?"script":"write");
const sectionTitle=computed(()=>section.value==="overview"?"创作总览":section.value==="media"?"影像工坊":"创作工坊");
const newProjectSection=ref<Workshop>("creative");
const projectSections=ref<Record<number,Workshop[]>>({});
watch(ownerId,()=>{try{const raw:unknown=JSON.parse(localStorage.getItem(`vimix.studio.sections:${ownerId.value}`)||"{}");
  projectSections.value=raw&&typeof raw==="object"&&!Array.isArray(raw)?Object.fromEntries(Object.entries(raw).filter(([id,values])=>Number.isSafeInteger(Number(id))&&Number(id)>0&&Array.isArray(values)).map(([id,values])=>[id,[...new Set((values as unknown[]).filter((value):value is Workshop=>value==="creative"||value==="media"))]])):{};
}catch{projectSections.value={};}},{immediate:true});
watch([projectId,section],()=>{if(!ownerId.value||!projectId.value||section.value==="overview")return;
  const values=projectSections.value[projectId.value]||[];
  if(!values.includes(section.value)){projectSections.value={...projectSections.value,[projectId.value]:[...values,section.value]};
    try{localStorage.setItem(`vimix.studio.sections:${ownerId.value}`,JSON.stringify(projectSections.value));}catch{/* Current view remains usable without visit metadata. */}}
},{immediate:true});
// The sidebar keeps only recent projects; an older project opened from the
// management directory must still retain its real title and selected option.
const openedProject=ref<import("@/types/content").Project|null>(null);
let projectLookupVersion=0;
watch([projectId,ownerId],async([id,owner])=>{
  const version=++projectLookupVersion,token=getToken();openedProject.value=null;
  if(!id||!owner)return;
  try{const detail=await workbenchApi.get(id);if(version===projectLookupVersion&&token===getToken()&&projectId.value===id&&ownerId.value===owner&&detail.project.id===id)openedProject.value=detail.project;}catch{/* Project content reports its own loading errors. */}
},{immediate:true,flush:"sync"});
onBeforeUnmount(()=>{projectLookupVersion++;pageMounted=false;pageRevision++;});
const workspaceMismatch=computed(()=>openedProject.value?.workspace==="WORKBENCH");
const currentProject=computed(()=>library.studioProjects.find(p=>p.id===projectId.value)||(!workspaceMismatch.value?openedProject.value:null));
const title=computed(()=>currentProject.value?.title || "未命名创作");
const localProjectsOpen=ref(false),localProjectsPane=ref<"projects"|"settings">("projects");
const localProjects=useStudioLocalProjects({projectId,ownerId,title,document,revision:studio.revision,updatedAt:studio.updatedAt,ready:studio.ready,save:studio.save,
  selectedMedia:async()=>{
    if(shotGeneration.storageBlocked.value||boardResults.storageBlocked.value)throw Error("媒体关联记录无法读取，未保存不完整的项目备份");
    const [board,individual]=await Promise.all([boardResults.resolveBackupMedia(),shotGeneration.resolveBackupMedia()]);
    const merge=new Map<string,{shotId:string;imageCandidateId?:number;videoCandidateId?:number}>();
    for(const item of [...board,...individual]){const previous=merge.get(item.shotId);merge.set(item.shotId,{shotId:item.shotId,
      imageCandidateId:Math.max(previous?.imageCandidateId??0,item.imageCandidateId??0)||undefined,
      videoCandidateId:Math.max(previous?.videoCandidateId??0,item.videoCandidateId??0)||undefined});}
    return document.value.shots.map(shot=>({shotId:shot.id,imageCandidateId:merge.get(shot.id)?.imageCandidateId??shot.imageCandidateId,videoCandidateId:merge.get(shot.id)?.videoCandidateId??shot.videoCandidateId}));
  }});
function openLocalProjects(pane:"projects"|"settings"="projects"){localProjectsPane.value=pane;localProjectsOpen.value=true;}
const warnings=ref<string[]>([]), busy=ref(false), error=ref("");
const createOpen=ref(false), createTitle=ref("未命名创作"), creating=ref(false);
const replaceAction=ref<"sample"|"build"|"import"|null>(null), imported=ref<StudioDocument|null>(null), importer=ref<HTMLInputElement|null>(null);
const mediaSeed=ref<MediaStudioSeed|undefined>(), pendingAssetId=ref<string|null>(null),pendingShotId=ref<string|null>(null);
const conflictOpen=ref(false);
const exportingProject=ref(false);let projectExportController:AbortController|null=null;
onBeforeUnmount(()=>projectExportController?.abort());
let adoption:{id:number;ownerId:number;document:StudioDocument;publish:boolean;assetIds:string[];setup?:boolean;scriptCreate?:"SCRIPT"|"RECOMMEND"}|null=null, publishAfterCreate=false,setupAfterCreate=false,scriptAfterCreate:false|"SCRIPT"|"RECOMMEND"=false;
let pageRevision=0, seedSequence=0, pageMounted=true, generateAfterCreate:string[]=[];
const maxShotDurationSeconds=ref<number|undefined>();
const selectedVideoCapabilities=ref<import("@/types/api").ModelOption["videoInputCapabilities"]>();
const maxFirstFrameReferences=ref<number>();
let capabilityVersion=0, capabilityRequest:Promise<void>|null=null, capabilityController:AbortController|null=null;
function refreshVideoCapability():Promise<void>{
  const version=++capabilityVersion,scope=scopeKey.value,token=getToken();
  capabilityController?.abort();capabilityController=new AbortController();maxShotDurationSeconds.value=undefined;
  selectedVideoCapabilities.value=undefined;maxFirstFrameReferences.value=undefined;
  if(!ownerId.value)return Promise.resolve();
  const request=modelApi.preferences(capabilityController.signal).then(preferences=>{
    if(!pageMounted||version!==capabilityVersion||scope!==scopeKey.value||token!==getToken())return;
    const video=preferences.find(item=>item.kind==="VIDEO"&&item.status==="OK")?.effective;
    selectedVideoCapabilities.value=video?.videoInputCapabilities;
    maxFirstFrameReferences.value=preferences.find(item=>item.kind==="IMAGE"&&item.status==="OK")?.effective?.maxImageInputImages;
    const seconds=video?.maxDurationSeconds;
    if(typeof seconds==="number"&&Number.isFinite(seconds)&&seconds>=1)maxShotDurationSeconds.value=Math.min(60,Math.floor(seconds));
  }).catch(()=>{/* Generation still validates the current model on the server. */});
  capabilityRequest=request;return request;
}
watch([ownerId,projectId,tab,section],()=>{void refreshVideoCapability();},{immediate:true});
onBeforeUnmount(()=>{capabilityVersion++;capabilityController?.abort();});
const boardResults=useStudioStoryboardResults({ownerId,projectId,document,ready:studio.ready,onError:message=>error.value=message});
const shotGeneration=useStudioShotGeneration({ownerId,projectId,document,ready:studio.ready,revision:studio.revision,maxDurationSeconds:maxShotDurationSeconds,
  videoCapabilities:selectedVideoCapabilities,maxImageInputImages:maxFirstFrameReferences,save:studio.save,onError:message=>error.value=message,
  onErrorCleared:previous=>{if(error.value===previous)error.value="";},onChanged:library.refresh,externalVideos:()=>shotVideos.value});
function newestShotResults(first:Record<string,CanvasCandidate>,second:Record<string,CanvasCandidate>){const merged={...first};for(const[id,item]of Object.entries(second))if(!merged[id]||merged[id]!.candidateId<item.candidateId)merged[id]=item;return merged;}
const shotImages=computed(()=>newestShotResults(boardResults.generatedImages.value,shotGeneration.generatedImages.value));
const shotVideos=computed(()=>newestShotResults(boardResults.generatedVideos.value,shotGeneration.generatedVideos.value));
const film=useStudioFilm({ownerId,projectId,document,revision:studio.revision,ready:studio.ready,videos:shotVideos,save:studio.save,
  generate:()=>shotGeneration.start({stage:"video",shotIds:document.value.shots.map(shot=>shot.id),skipExisting:true}),
  refresh:shotGeneration.refreshResults,onError:message=>error.value=message});
const savedFilm=useStudioFinishedFilm(projectId,ownerId);
watch(()=>document.value.shots.length>0&&document.value.shots.every(shot=>!!shotVideos.value[shot.id]||!!shot.videoAssetId),complete=>{if(complete)void savedFilm.refresh();});
const finishedFilm=computed(()=>film.result.value?.url ? {url:film.result.value.url,title:film.result.value.title} : savedFilm.result.value);
const firstFramePicker=ref<string|null>(null);
const boardSubmission=ref<StudioPlanSubmission|null>(null), boardStorageBlocked=ref(false);
const boardStorageKey=computed(()=>ownerId.value&&projectId.value?`vimix.studio.board-submission.v1:${ownerId.value}:${projectId.value}`:null);
const scriptStale=computed(()=>!!document.value.beats.length && document.value.script!==document.value.analysedScript);
const stale=computed(()=>scriptStale.value || !!document.value.shots.length && document.value.storyboardSourceScript!==document.value.script);
const currentStoryboard=computed(()=>{
  if(!document.value.shots.length||stale.value)return false;
  try{assertStudioTargetDuration(document.value);return true;}catch{return false;}
});
const validation=computed(()=>{try{return originalProjectionCurrent(document.value)?{valid:true,errors:[]}:validateDialogueCoverage(document.value.beats,document.value.shots);}catch{return {valid:false,errors:["分镜结构需要重新编排"]};}});
const characterCount=computed(()=>document.value.assets.filter(a=>a.kind==="character").length);
const namedSettings=computed(()=>document.value.assets.filter(asset=>!isUnnamedAssetDraft(asset)));
const missingSettings=computed(()=>missingAssetImages(document.value.assets));
const showAssetQueue=computed(()=>!studio.ready.value||assetPipeline.inputsCurrent.value||assetPipeline.running.value
  ||generation.hasPendingSubmission.value||generation.generatingIds.value.length>0||generation.recoverable.value);
const missingScriptCharacter=computed(()=>{
  const nameKey=(name:string)=>name.normalize("NFKC").trim().toLowerCase();
  const names=new Set(namedSettings.value.filter(asset=>asset.kind==="character").map(asset=>nameKey(asset.name)));
  return parseScreenplay(document.value.script).assets.find(asset=>asset.kind==="character"&&!names.has(nameKey(asset.name)));
});
const settingsReady=computed(()=>!missingSettings.value.length);
const preparingStoryboard=ref(false);
const storyboardActionLabel=computed(()=>missingSettings.value.length
  ? `生成 ${missingSettings.value.length} 项设定图并${currentStoryboard.value?'进入':'生成'}分镜`
  : currentStoryboard.value ? '下一步：进入分镜' : '下一步：生成分镜');
const missingSettingNames=computed(()=>missingSettings.value.map(asset=>asset.name||'未命名设定').join('、'));
const sceneCount=computed(()=>document.value.assets.filter(a=>a.kind==="scene").length);
const sample="【场景：雨夜的咖啡店】\n林夏：你真的决定离开了吗？\n陈默：等雨停了，我就走。\n林夏从包里取出一封信，轻轻放在桌上。\n林夏：这是三年前，你留给我的。\n陈默：我以为，你早就扔掉了。\n\n【场景：清晨的车站】\n林夏站在站台上，攥着那封信。\n旁白：有些告别，直到多年以后，才真正开始。";

async function selectTab(value:Tab){await router.replace({path:route.path,query:{...route.query,section:["image","video"].includes(value)?"media":"creative",tab:value}});}
function createStudioProject(value:Workshop){newProjectSection.value=value;createTitle.value=value==="media"?"未命名影像项目":"未命名创作项目";publishAfterCreate=false;setupAfterCreate=false;scriptAfterCreate=false;generateAfterCreate=[];createOpen.value=true;}
function navigateStudioSection(value:Workshop){void router.push({path:route.path,query:{section:value,tab:value==="media"?"image":"write"}});}
function openStudioProject(id:number,value:Workshop){void router.push({path:`/studio/${id}`,query:{section:value,tab:value==="media"?"image":"script"}});}
async function showAi(operation:StudioAiOperation,target?:string|string[]){
  if(!projectId.value){createStudioProject("creative");error.value="请先保存为项目，再选择AI模型识别。";return;}
  if(setupFlow.running.value||assetPipeline.running.value||shotGeneration.running.value){error.value="请先停止后续队列，再执行其他AI操作";return;}
  const scope=scopeKey.value;
  await studioAi.show(operation,target,{background:true});
  if(scope!==scopeKey.value)return;
  if(studioAi.activeJob.value)return;
  if(studioAi.canStart.value)await studioAi.start();
  else studioAi.reveal();
}
watch([projectId,ownerId,studio.ready],()=>{if(adoption && adoption.id===projectId.value && adoption.ownerId===ownerId.value && studio.ready.value){const next=adoption;adoption=null;studio.replace(next.document);if(next.scriptCreate)void createScreenplay(next.document.scriptBrief!,next.scriptCreate==="RECOMMEND");else if(next.setup)void setupFlow.start();else if(next.publish)void generateFilmVideos();else if(next.assetIds.length)void generateAssets(document.value.assets.filter(asset=>next.assetIds.includes(asset.id)));}},{flush:"post"});
watch(scopeKey,()=>{pageRevision++;projectExportController?.abort();exportingProject.value=false;pendingAssetId.value=null;pendingShotId.value=null;mediaSeed.value=undefined;warnings.value=[];error.value="";replaceAction.value=null;imported.value=null;createOpen.value=false;publishAfterCreate=false;setupAfterCreate=false;scriptAfterCreate=false;scriptUsePending.value=null;firstFramePicker.value=null;generateAfterCreate=[];busy.value=false;creating.value=false;preparingStoryboard.value=false;
  if(adoption && (adoption.id!==projectId.value || adoption.ownerId!==ownerId.value))adoption=null;
},{flush:"sync"});
watch(boardStorageKey,()=>{boardSubmission.value=null;boardStorageBlocked.value=false;
  if(!boardStorageKey.value)return;
  try{const raw=localStorage.getItem(boardStorageKey.value);if(!raw)return;const saved=readStudioSubmission(JSON.parse(raw));
    if(!saved||saved.stage!=="SMART")throw Error("分镜提交记录无法读取，请先处理本机存储。");boardSubmission.value=saved;
  }catch(cause){boardStorageBlocked.value=true;error.value=errorMessage(cause);}
},{immediate:true,flush:"sync"});
watch(tab,(value,previous)=>{if(["image","video"].includes(previous)&&!["image","video"].includes(value)){pendingAssetId.value=null;pendingShotId.value=null;mediaSeed.value=undefined;}});
watch(studio.conflict,value=>{conflictOpen.value=!!value;});

async function changeProject(event:Event){const id=Number((event.target as HTMLSelectElement).value),version=pageRevision,scope=scopeKey.value,token=getToken();await studio.save();if(version!==pageRevision||scope!==scopeKey.value||token!==getToken())return;await router.push({path:id?`/studio/${id}`:"/studio",query:{section:section.value,tab:tab.value}});}
function closeCreate(){if(creating.value)return;createOpen.value=false;publishAfterCreate=false;setupAfterCreate=false;scriptAfterCreate=false;generateAfterCreate=[];}
async function createProject(){if(creating.value)return;creating.value=true;error.value="";
  const version=pageRevision,scope=scopeKey.value,token=getToken(),owner=ownerId.value;
  const current=()=>version===pageRevision&&scope===scopeKey.value&&token===getToken()&&owner===ownerId.value;
  const promotingDraft=projectId.value===null;
  const destination=promotingDraft&&section.value!=="overview"
    ? {section:section.value,tab:tab.value}
    : {section:newProjectSection.value,tab:newProjectSection.value==="media"?"image":"write"};
  try{if(!owner)throw Error("请先登录后创建项目");
    if(!promotingDraft&&studio.dirty.value&&!await studio.save())throw Error(studio.error.value||"请先保存当前项目草稿");
    if(!current())return;
    const carry=promotingDraft ? JSON.parse(JSON.stringify(document.value)) as StudioDocument : null;
    const result=await workbenchApi.create({creatorId:null,mode:"SAME_STYLE",replaceMode:"NONE",title:createTitle.value.trim()||"未命名创作",workspace:"STUDIO"});
    if(!current())return;
    if(carry){
      const migrated=migrateNewMediaDrafts(owner,result.project.id);
      if(migrated.failed.length)toast.error("项目已创建，但部分图片或视频草稿未能带入。原本机草稿仍保留，请返回本机新草稿查看并导出备份。");
      adoption={id:result.project.id,ownerId:owner,document:carry,publish:publishAfterCreate,assetIds:[...generateAfterCreate],setup:setupAfterCreate,scriptCreate:scriptAfterCreate||undefined};
    }
    publishAfterCreate=false;setupAfterCreate=false;scriptAfterCreate=false;generateAfterCreate=[];createOpen.value=false;
    await library.refresh();if(current())await router.push({path:`/studio/${result.project.id}`,query:destination});
  }catch(cause){if(current())error.value=errorMessage(cause);}finally{if(current())creating.value=false;}
}
async function analyse(){
  const version=pageRevision,scope=scopeKey.value,token=getToken(),source=document.value.script;
  const samePage=()=>pageMounted&&version===pageRevision&&scope===scopeKey.value&&token===getToken();
  const current=()=>samePage()&&source===document.value.script;
  if(busy.value)return;
  busy.value=true;error.value="";
  try{
    const synced=reconcileScriptAssets(document.value);
    if(setupFlow.running.value)setupFlow.stop();
    if(assetPipeline.running.value)assetPipeline.stop();
    document.value={...document.value,beats:synced.beats,assets:synced.assets,assetScope:synced.assetScope,analysedScript:source};
    warnings.value=synced.warnings;
    if(!await studio.save())throw Error(studio.error.value||"当前剧本尚未保存，请稍后重试");
    if(!current())return;
    toast.success(synced.removed.length? "已按当前剧本同步设定，移除"+synced.removed.length+"项无关设定":"已按当前剧本同步角色、场景与物品");
    await selectTab("cast");
  }catch(cause){if(current())error.value=errorMessage(cause);}finally{if(samePage())busy.value=false;}
}
function calibrateFilm(){void showAi("ORIGINAL_STORYBOARD_CALIBRATION");}
function build(){if(document.value.shots.length){replaceAction.value="build";return;}void buildNow();}
async function buildNow(){const version=pageRevision,scope=scopeKey.value,token=getToken(),signature=JSON.stringify(document.value);
  try{await capabilityRequest;if(!pageMounted||version!==pageRevision||scope!==scopeKey.value||token!==getToken())return;
  if(signature!==JSON.stringify(document.value))throw Error("草稿已更新，请按当前内容重新编排");
  if(document.value.script!==document.value.analysedScript || !document.value.beats.length)throw Error("请先识别当前剧本的角色与场景");
  assetGenerationOrder(document.value.assets);
  const result=buildCompatibleStoryboard(document.value,{sourceRevision:Math.max(1,studio.revision.value),operation:"LOCAL_BUILD",maxShotDurationSeconds:maxShotDurationSeconds.value??30});
  const shots=result.shots;
  const checked=validateDialogueCoverage(document.value.beats,shots);if(!checked.valid)throw Error(checked.errors[0]);
  document.value={...withStoryboardBackup(document.value),shots,beats:result.beats,originalStoryboard:result.originalStoryboard,storyboardGroups:result.storyboardGroups,storyboardSourceScript:document.value.script};replaceAction.value=null;toast.success(`已编排 ${shots.length} 个分镜，原文校验通过`);void selectTab("storyboard");
}catch(cause){error.value=errorMessage(cause);replaceAction.value=null;}}
function setSample(){if(document.value.script.trim()){replaceAction.value="sample";return;}document.value.script=sample;}
function applyReplacement(){if(replaceAction.value==="build"){buildNow();return;}if(replaceAction.value==="sample")document.value.script=sample;
  if(replaceAction.value==="import"&&imported.value){studio.replace(imported.value);imported.value=null;toast.success("已导入创作项目");}replaceAction.value=null;}
async function importDocument(event:Event){const input=event.target as HTMLInputElement,file=input.files?.[0];if(!file)return;const version=pageRevision,scope=scopeKey.value,token=getToken(),current=()=>version===pageRevision&&scope===scopeKey.value&&token===getToken();
  try{if(file.size>5*1024*1024)throw Error("创作项目文件不能超过 5 MiB");const value=readStudio(JSON.parse(await file.text()));if(!current())return;imported.value=value;replaceAction.value="import";}catch(cause){if(current())error.value=errorMessage(cause);}finally{input.value="";}}
function exportNativeStoryboard(){try{const result=originalStoryboardJson(document.value,projectId.value||1,title.value);saveExport(new Blob([JSON.stringify(result.payload,null,2)],{type:"application/json"}),result.filename);}catch(cause){error.value=errorMessage(cause);}}
function exportDocument(){const blob=new Blob([JSON.stringify(document.value,null,2)],{type:"application/json;charset=utf-8"});const url=URL.createObjectURL(blob),link=window.document.createElement("a");link.href=url;link.download=`${title.value.replace(/[\\/:*?"<>|]/g,"_")}-创作项目.json`;link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}
function saveExport(blob:Blob,name:string){const url=URL.createObjectURL(blob),link=window.document.createElement("a");link.href=url;link.download=name.replace(/[\\/:*?"<>|]/g,"_");link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}
async function exportProject(){if(exportingProject.value||!projectId.value)return;const version=pageRevision,scope=scopeKey.value,token=getToken(),id=projectId.value;
  const current=()=>pageMounted&&version===pageRevision&&scope===scopeKey.value&&token===getToken();
  exportingProject.value=true;projectExportController?.abort();projectExportController=new AbortController();
  try{if(!await studio.save())throw Error("请先保存当前项目再导出");if(!current())return;
    if(window.vimixDesktop?.exportProject&&token){const result=await window.vimixDesktop.exportProject(id,token,`${title.value}-完整项目.zip`,session.settings?.downloadDir);if(current()){if(!result.ok)throw Error(result.message||"项目导出失败");toast.success(`项目已导出到 ${result.path}`);}return;}
    const blob=await downloadBinary(`/api/v1/projects/${id}/studio/export`,projectExportController.signal);if(current())saveExport(blob,`${title.value}-完整项目.zip`);}
  catch(cause){if(current())error.value=errorMessage(cause);}finally{if(current())exportingProject.value=false;}}
async function exportCalibration(){const id=projectId.value,scope=scopeKey.value,token=getToken(),records=JSON.parse(JSON.stringify(document.value.calibrationRecords||[]));if(!id||!records.length)return;
  const controller=new AbortController();try{const tasks=await Promise.allSettled(records.map((record:{taskId:number})=>studioAiTransport.get(id,record.taskId,controller.signal)));
    if(scope!==scopeKey.value||token!==getToken()||!pageMounted)return;
    const original = tasks.flatMap(result=>result.status==="fulfilled"&&result.value.operation==="ORIGINAL_STORYBOARD_CALIBRATION"&&result.value.originalRequest&&result.value.result?.originalResponse?[result.value]:[]).sort((a,b)=>b.taskId-a.taskId)[0];
    if(original){
      const result=await originalCalibrationRecord(original.originalRequest as FrozenOriginalCalibrationRequest,original.result!.originalResponse!,id);
      if(scope!==scopeKey.value||token!==getToken()||!pageMounted)return;
      saveExport(new Blob([JSON.stringify(result.payload,null,2)],{type:"application/json"}),result.filename);return;
    }
    saveExport(new Blob([JSON.stringify({version:1,projectId:id,records,tasks:tasks.map((result,index)=>result.status==="fulfilled"?result.value:{taskId:records[index].taskId,unavailable:errorMessage(result.reason)})},null,2)],{type:"application/json;charset=utf-8"}),`${title.value}-全片校准记录.json`);
  }catch(cause){if(scope===scopeKey.value)error.value=errorMessage(cause);}}

function clearBoardSubmission(submission:StudioPlanSubmission,key:string):void{
  try{const raw=localStorage.getItem(key);if(raw&&readStudioSubmission(JSON.parse(raw))?.key===submission.key)localStorage.removeItem(key);
    if(boardStorageKey.value===key&&boardSubmission.value?.key===submission.key)boardSubmission.value=null;
  }catch{if(pageMounted&&boardStorageKey.value===key){boardStorageBlocked.value=true;error.value="提交记录未能更新，请恢复本机存储后核实原请求。";}}
}
async function sendBoardSubmission(submission:StudioPlanSubmission,key:string,current:()=>boolean):Promise<void>{
  try{await submitStudioPlan(submission);clearBoardSubmission(submission,key);
    if(current()){toast.success("已开始生成");void library.refresh().catch(()=>{});}
  }catch(cause){if(definiteStudioSubmissionFailure(cause))clearBoardSubmission(submission,key);if(current())error.value=errorMessage(cause);}
}
async function retryBoardSubmission():Promise<void>{
  if(busy.value||!boardSubmission.value||!boardStorageKey.value)return;
  const submission=boardSubmission.value,key=boardStorageKey.value,version=pageRevision,scope=scopeKey.value,token=getToken();
  const current=()=>pageMounted&&version===pageRevision&&scope===scopeKey.value&&token===getToken();
  busy.value=true;error.value="";
  try{await sendBoardSubmission(submission,key,current);}finally{if(current())busy.value=false;}
}
async function publish(){if(busy.value)return;if(boardSubmission.value){await retryBoardSubmission();return;}
  if(shotGeneration.running.value||assetPipeline.running.value||setupFlow.running.value){error.value="请先完成或停止后续生成队列";return;}
  if(boardStorageBlocked.value){error.value="请先恢复本机提交记录。";return;}
  if(!projectId.value){publishAfterCreate=true;generateAfterCreate=[];createOpen.value=true;return;}
  busy.value=true;error.value="";
  const version=pageRevision,scope=scopeKey.value,token=getToken(),id=projectId.value,signature=JSON.stringify(document.value),key=boardStorageKey.value!;
  const current=()=>pageMounted&&version===pageRevision&&scope===scopeKey.value&&token===getToken();
  try{await capabilityRequest;if(!current())return;if(!await shotGeneration.verifyFirstFrames()||!current())return;
    const source=JSON.parse(signature) as StudioDocument;
    const draft=studioPlanDraft(source,title.value,{maxShotDurationSeconds:maxShotDurationSeconds.value});
    const messages=await workbenchApi.studioMessages(id);if(!current())return;
    const pending=unfinishedTask(messages);if(pending)throw Error(generationGuardText(pending));
    if(generation.hasPendingSubmission.value)throw Error("请先核实原请求。");
    if(!await studio.save())throw Error(studio.error.value||"请先解决项目同步问题");
    if(!current())return;if(signature!==JSON.stringify(document.value))throw Error("保存期间草稿已更新，请按当前内容重新生成");const expectedRevision=studio.revision.value;
    const plan=await http.post<PlanDetail>(`/api/v1/projects/${id}/studio/plan`,{expectedRevision,draft});
    if(!current())return;if(signature!==JSON.stringify(document.value))throw Error("草稿已更新，请按当前内容重新生成");if(plan.plan.projectId!==id)throw Error("返回方案不属于当前项目，请刷新后重试");
    if(!await boardResults.register(plan,source))throw Error(boardResults.error.value||"分镜生成记录未能保存，请先核实原请求。");
    if(!current())return;if(signature!==JSON.stringify(document.value))throw Error("草稿已更新，请按当前内容重新生成");
    const quote=await workbenchApi.quote(plan.plan.id,"SMART");
    if(!current())return;if(signature!==JSON.stringify(document.value))throw Error("草稿已更新，请按当前内容重新生成");
    const submission=studioSubmissionFromQuote(quote,plan.plan.id,"SMART");
    try{localStorage.setItem(key,JSON.stringify(submission));}catch{boardStorageBlocked.value=true;throw Error("无法保存生成记录，请先恢复本机存储。");}
    boardSubmission.value=submission;await sendBoardSubmission(submission,key,current);
  }catch(cause){if(current())error.value=errorMessage(cause);}finally{if(current())busy.value=false;}}
async function generateAssets(assets:CreationAsset[]):Promise<void>{
  if(!assets.length)return;
  const issue=assets.map(assetImageInputIssue).find(Boolean);
  if(issue){error.value=issue;return;}
  if(!projectId.value){generateAfterCreate=assets.map(asset=>asset.id);publishAfterCreate=false;newProjectSection.value="creative";createOpen.value=true;return;}
  if(assets.every(asset=>!hasAssetImage(asset))) {
    const scope=scopeKey.value;
    if(!await clearStaleAssetQueue()||scope!==scopeKey.value)return;
    if(await assetPipeline.enqueue(assets))toast.success(assetPipeline.running.value ? "已加入设定图制作队列" : "设定图已完成");
  } else await generation.prepare(assets);
}
async function generateAsset(asset:CreationAsset):Promise<void>{await generateAssets([asset]);}
async function generateFilmVideos(){
  if(busy.value||generation.busy.value||assetPipeline.running.value||setupFlow.running.value||studioAi.locked.value||videoPromptFlow.running.value)return;
  error.value="";
  if(boardStorageBlocked.value){error.value="本机生成记录需先恢复，不能开始新任务";return;}
  if(boardSubmission.value){await retryBoardSubmission();return;}
  if(generation.hasPendingSubmission.value){await generation.retryPendingSubmission();return;}
  if(!projectId.value){publishAfterCreate=true;generateAfterCreate=[];newProjectSection.value="creative";createOpen.value=true;return;}
  // An earlier media receipt owns recovery. Do not rewrite its semantic input
  // or purchase new prose while the original video outcome is still pending.
  if(shotGeneration.recoverable.value){await recoverVideoResults();return;}
  if(shotGeneration.pending.value&&shotGeneration.hasPendingSubmission.value){const scope=scopeKey.value,token=getToken(),completed=await shotGeneration.resume();if(completed&&scope===scopeKey.value&&token===getToken())await film.start();return;}
  const scope=scopeKey.value,token=getToken();
  try{
    await capabilityRequest;if(scope!==scopeKey.value||token!==getToken())return;
    assertStudioTargetDuration(document.value);
    const missing=document.value.shots.filter(shot=>!shotVideos.value[shot.id]?.candidateId&&!shot.videoAssetId).map(shot=>shot.id);
    if(missing.length&&!await videoPromptFlow.prepare(missing))return;
    if(scope===scopeKey.value&&token===getToken())await film.start();
  }catch(cause){if(scope===scopeKey.value)error.value=errorMessage(cause);}
}
async function recoverVideoResults(){
  if(busy.value||generation.busy.value||assetPipeline.running.value||setupFlow.running.value||studioAi.locked.value||shotGeneration.running.value||shotGeneration.recovering.value||film.running.value)return;
  const scope=scopeKey.value,token=getToken();error.value="";
  await shotGeneration.recoverResults();
  if(scope!==scopeKey.value||token!==getToken())return;
  if(document.value.shots.length&&document.value.shots.every(shot=>!!shotVideos.value[shot.id]?.candidateId||!!shot.videoAssetId))await film.composeOnly();
}
function nativeShotPatch(id:string,update:Partial<CreationShot>){
  if(document.value.originalStoryboard?.provenance==="VIMIX_COMPAT"||Object.keys(update).some(key=>!["promptOverride","transition","title","sceneName","visual","dialogue","prompt"].includes(key))){document.value=patchCompatibleStudioShot(document.value,id,update);return;}
  const {promptOverride:_override,transition:_transition,...patch}=update;
  const result=patchOriginalStudioShot(document.value,id,patch as OriginalStudioShotPatch);
  document.value={...document.value,shots:result.shots,originalStoryboard:result.originalState};
}
function nativeShotResize(id:string,seconds:number){
  if(document.value.originalStoryboard?.provenance==="VIMIX_COMPAT"){
    if(!Number.isSafeInteger(seconds))throw Error("镜头时长须为整数秒");
    const old=document.value.shots.find(shot=>shot.id===id);if(!old)throw Error("当前镜头已不存在");
    const next=resizeCreationShot(old,seconds,Math.min(30,maxShotDurationSeconds.value??30));
    document.value=patchCompatibleStudioShot(document.value,id,{durationSeconds:next.durationSeconds,timeline:next.timeline});return;
  }
  const result=resizeOriginalStudioShot(document.value,id,seconds);
  document.value={...document.value,shots:result.shots,originalStoryboard:result.originalState};
}
function structuralEditReady(){if(busy.value||generation.busy.value||studioAi.locked.value||shotGeneration.running.value||shotGeneration.pending.value)throw Error("请先完成或核实当前生成任务，再调整镜头结构");}
function restoreShotPrompt(id:string){try{const source=document.value,next=restoreCompatibleStudioPrompt(source,id);document.value={...withStoryboardBackup(source),shots:next.shots,originalStoryboard:next.originalStoryboard,storyboardGroups:next.storyboardGroups};toast.success("已恢复结构提示词，手写内容保留在分镜备份");}catch(cause){error.value=errorMessage(cause);}}
function nativeShotMove(id:string,offset:number){structuralEditReady();document.value=moveCompatibleStudioShot(document.value,id,offset);}
function nativeShotSplit(id:string){structuralEditReady();const result=splitCompatibleStudioShot(document.value,id);document.value=result.document;return result.selectedId;}
function nativeShotDelete(id:string){structuralEditReady();const result=deleteCompatibleStudioShot(document.value,id);document.value=result.document;return result.selectedId;}
function updateStoryShots(shots:CreationShot[]){
  if(document.value.originalStoryboard)document.value=replaceCompatibleStudioShots(document.value,shots);
  else document.value={...document.value,shots};
}
function useResult(asset:{id:number;url:string|null;name:string}){if(pendingShotId.value){const shotId=pendingShotId.value;
  document.value.shots=document.value.shots.map(shot=>shot.id===shotId?{...shot,imageUrl:asset.url||undefined}:shot);pendingShotId.value=null;mediaSeed.value=undefined;toast.success("已关联到当前分镜");void selectTab("storyboard");return;}const target=pendingAssetId.value;if(!target){toast.success("已保存到素材库");return;}
  if(!document.value.assets.some(a=>a.id===target)){pendingAssetId.value=null;mediaSeed.value=undefined;toast.success("已保存到素材库，原设定已不在当前草稿中");return;}
  document.value.assets=document.value.assets.map(a=>a.id===target?{...a,assetId:asset.id,imageUrl:asset.url||undefined}:a);pendingAssetId.value=null;mediaSeed.value=undefined;toast.success("已关联到素材设定");void selectTab("cast");}

const studioAi=useStudioAi({viewCurrentStoryboard:()=>router.replace({path:route.path,query:{...route.query,tab:"storyboard",aiTask:undefined}}),preferOriginalAssets:true,originalWorkflowOnly:true,ownerId,projectId,revision:studio.revision,document,save:studio.save,apply:async(application,job)=>{
  if(application.operation==="SCRIPT_RECOMMEND"){
    if(projectId.value!==job.projectId||!application.scriptRecommendation)throw Error("推荐设定与当前项目不一致");
    const brief=validatedScriptCreationBrief(application.scriptRecommendation);
    document.value={...document.value,scriptBrief:brief,scriptRecommendationIdea:brief.idea,
      calibrationRecords:[...(document.value.calibrationRecords||[]).filter(record=>record.taskId!==job.taskId),
        {taskId:job.taskId,operation:job.operation,createdAt:job.updatedAt,sourceScript:job.sourceScript,warnings:application.warnings}].slice(-3)};
    if(!await studio.save())throw Error(studio.error.value||"推荐设定尚未同步，请先核实保存状态");
    toast.success("已推荐人物、场景和物品，可调整后生成剧本");await selectTab("write");return;
  }
  if(application.operation==="SCRIPT_CREATE"){
    if(projectId.value!==job.projectId||!application.screenplay)throw Error("剧本创作结果与当前项目不一致");
    document.value={...document.value,scriptDraft:application.screenplay,
      calibrationRecords:[...(document.value.calibrationRecords||[]).filter(record=>record.taskId!==job.taskId),
        {taskId:job.taskId,operation:job.operation,createdAt:job.updatedAt,sourceScript:job.sourceScript,warnings:application.warnings}].slice(-3)};
    if(!await studio.save())throw Error(studio.error.value||"剧本草稿尚未同步，请先核实保存状态");
    toast.success("剧本草稿已生成，可编辑后使用");await selectTab("write");return;
  }
  const originalDescription=application.operation==="ORIGINAL_ASSET_DESCRIPTION";
  if(projectId.value!==job.projectId||!originalDescription&&document.value.script!==application.sourceScript)throw Error("项目或剧本已变化，请重新核对任务结果");
  if(application.operation==="ORIGINAL_STORYBOARD_REORDER"){
    const version=pageRevision,scope=scopeKey.value,token=getToken(),snapshot=JSON.stringify(document.value);
    if(!localProjects.supported.value||!await localProjects.saveLocal())throw Error(localProjects.error.value||"完整本地项目与媒体备份未完成，原分镜未替换");
    if(version!==pageRevision||scope!==scopeKey.value||token!==getToken()||snapshot!==JSON.stringify(document.value))throw Error("备份期间项目或镜头已变化，原分镜未替换");
  }
  if(["ASSET_DESCRIPTION","ORIGINAL_ASSET_DESCRIPTION"].includes(application.operation)&&application.assetDescription){
    const result=application.assetDescription;
    if(originalDescription){
      const source=job.targetAsset,target=document.value.assets.find(asset=>asset.id===source?.id);
      if(!source||!target||target.kind!==source.kind||target.name!==source.name||target.description!==source.description
        ||result.id!==source.id||result.kind!==source.kind||result.name!==source.name)throw Error("目标设定已变化，优化结果保留");
    }
    document.value={...document.value,assets:document.value.assets.map(asset=>asset.id===result.id?{...asset,description:result.description}:asset)};
  }else if(application.operation==="VIDEO_PROMPT"){
    const prompts=new Map(application.videoPrompts?.map(item=>[item.id,item]));
    document.value={...document.value,shots:document.value.shots.map(shot=>{
      const body=prompts.get(shot.id);
      return body?{...shot,videoPrompt:body.videoPrompt,videoPromptSourceKey:body.videoPromptSourceKey,firstFrameDecision:body.firstFrameDecision}:shot;
    })};
  }else {
    const recognition=["ASSETS","ORIGINAL_ASSETS","ASSET_AUDIT","ORIGINAL_ASSET_COVERAGE"].includes(application.operation);
    const frozen=job.originalRequest as {sourceAssets?:CreationAsset[]}|undefined;
    const synced=recognition?reconcileRecognizedAssets(document.value,application.assets,Array.isArray(frozen?.sourceAssets)?frozen.sourceAssets:document.value.assets):null;
    document.value={...(application.shots&&application.operation!=="ORIGINAL_STORYBOARD_CALIBRATION"?withStoryboardBackup(document.value):document.value),assets:synced?.assets??application.assets,...(synced?{assetScope:synced.assetScope}:{}),beats:application.beats,analysedScript:application.sourceScript,
      ...(application.shots?{shots:application.shots,storyboardSourceScript:application.sourceScript,originalStoryboard:application.originalStoryboard,storyboardGroups:application.storyboardGroups}:{})};
  }
  warnings.value=application.warnings;
  if(application.operation==="VIDEO_PROMPT"||["ASSET_AUDIT","ORIGINAL_ASSET_COVERAGE"].includes(application.operation)||application.operation.startsWith("STORYBOARD")||application.operation.startsWith("ORIGINAL_STORYBOARD")){
    const record={taskId:job.taskId,operation:application.operation,createdAt:job.updatedAt,sourceScript:job.sourceScript,warnings:[...application.warnings],
      ...(job.status==="FAILED"&&job.result?.recoveryCandidate?.kind==="legacy-single-json-v1"?{applicationSource:"RECOVERED_RESULT" as const}:{}),
      ...(["ASSET_AUDIT","ORIGINAL_ASSET_COVERAGE"].includes(application.operation)?{assets:application.assets.map(({id,kind,name,description})=>({id,kind,name,description}))}:{}),
      ...(application.shots?{shots:application.shots.map(shot=>({id:shot.id,title:shot.title,sceneName:shot.sceneName,sourceQuotes:[...new Set(shot.timeline.map(piece=>{const beat=application.beats.find(item=>item.id===piece.sourceBeatId);return beat?.text.slice(piece.sourceStart,piece.sourceEnd)||beat?.text||"";}).filter(Boolean))]}))}:{})};
    document.value.calibrationRecords=[...(document.value.calibrationRecords||[]).filter(item=>item.taskId!==job.taskId),record].slice(-3);
  }
  if(!await studio.save())throw Error(studio.error.value||"结果已留在本机，请先处理保存冲突");
  toast.success(application.operation==="VIDEO_PROMPT"?"AI视频提示词已应用，镜头结构保持原稿":["ASSET_DESCRIPTION","ORIGINAL_ASSET_DESCRIPTION"].includes(application.operation)?"AI描述已应用":["ASSETS","ORIGINAL_ASSETS"].includes(application.operation)?"已从剧本识别角色、场景与物品":["ASSET_AUDIT","ORIGINAL_ASSET_COVERAGE"].includes(application.operation)?"素材完整性校对已应用":"AI分镜已应用，原文校验通过");
  await selectTab(application.operation==="VIDEO_PROMPT"||application.operation.startsWith("STORYBOARD")||application.operation.startsWith("ORIGINAL_STORYBOARD")?"storyboard":"cast");
}});
const scriptDraftWarnings=computed(()=>{
  const {scriptDraft,scriptBrief}=document.value;
  if(!scriptDraft||!scriptBrief)return [];
  const job=[studioAi.activeJob.value,...studioAi.recentJobs.value].find(job=>job?.operation==="SCRIPT_CREATE"
    &&job.status==="SUCCEEDED"&&job.projectId===projectId.value&&job.result?.screenplay===scriptDraft
    &&job.scriptBrief?.durationSeconds===scriptBrief.durationSeconds);
  return job?.result?.warnings??[];
});
const videoPromptFlow=useStudioVideoPromptFlow({ownerId,projectId,document,ai:studioAi,maxDurationSeconds:maxShotDurationSeconds,
  videos:()=>shotVideos.value,onError:message=>error.value=message});
let openedAiTask="";
watch([()=>route.query.aiTask,studio.ready,projectId],async([raw,ready,id])=>{
  const taskId=Number(raw),key=`${ownerId.value}:${id}:${taskId}`;
  if(!ready||!id||!Number.isSafeInteger(taskId)||taskId<=0||key===openedAiTask)return;
  openedAiTask=key;await studioAi.show("ASSETS",undefined,{background:true});
  if(projectId.value===id&&Number(route.query.aiTask)===taskId){await studioAi.resume(taskId,{history:true});if(projectId.value===id)studioAi.reveal();}
},{immediate:true});
const generation=useStudioGeneration({ownerId,projectId,document,revision:studio.revision,save:studio.save,onError:message=>error.value=message,onChanged:library.refresh});
const assetPipeline=useStudioAssetPipeline({ownerId,projectId,document,ready:computed(()=>studio.ready.value&&!studio.dirty.value&&!studio.saving.value&&!studio.conflict.value),generation,autoFill:true,autoLock:true,save:studio.save,onError:message=>error.value=message,onErrorCleared:previous=>{if(error.value===previous)error.value="";}});
const restorationReady=computed(()=>studio.ready.value&&!studio.dirty.value&&!studio.saving.value&&!studio.conflict.value);
const setupFlow=useStudioSetupFlow({ownerId,projectId,document,ready:studio.ready,restorationReady,ai:studioAi,images:assetPipeline,onError:message=>error.value=message,onErrorCleared:previous=>{if(error.value===previous)error.value="";},onReady:()=>selectTab(setupFlow.destination.value)});
const resolvedStoryboardFailure=computed(()=>!!projectId.value&&studio.ready.value&&studioAi.activeJob.value?.projectId===projectId.value
  &&resolvedFailedStudioStoryboard(studioAi.activeJob.value,document.value));
watch([ownerId,projectId,restorationReady],()=>{if(restorationReady.value)void setupFlow.restorePending();},{immediate:true,flush:"post"});
const pageError=computed(()=>{
  const message=error.value||studio.error.value;
  // Task errors have a single home beside their progress and retry action.
  if(section.value==="creative"&&tab.value==="storyboard"&&!workspaceMismatch.value
    &&message&&message===shotGeneration.queueFailure.value?.message)return "";
  if(section.value==="creative"&&!workspaceMismatch.value&&message&&
    [studioAi.activeJob.value?.errorMessage,studioAi.error.value,studioAi.resultError.value].some(value=>value?.trim()===message.trim()))return "";
  return message;
});
const scriptUsePending=ref<{script:string;draft:string;scope:string}|null>(null);
async function createScreenplay(brief:ScriptCreationBrief,recommend=false){
  if(busy.value||generation.busy.value||assetPipeline.running.value||shotGeneration.running.value||film.running.value){error.value="请先完成当前制作任务";return;}
  if(studioAi.locked.value&&!setupFlow.pending.value){error.value="请先完成或核实当前AI任务";return;}
  error.value="";
  try{
    document.value.scriptBrief=validatedScriptCreationBrief(brief);
    if(!projectId.value){scriptAfterCreate=recommend?"RECOMMEND":"SCRIPT";newProjectSection.value="creative";createTitle.value=brief.idea.trim().slice(0,30)||"剧本创作";await createProject();return;}
    const scope=scopeKey.value,token=getToken();if(!await studio.save()||scope!==scopeKey.value||token!==getToken())return;
    if(recommend)await setupFlow.recommendScript();else await setupFlow.startScript();
  }catch(cause){error.value=errorMessage(cause);}
}
async function useCreatedScript(){
  const draft=document.value.scriptDraft?.trim();if(!draft||setupFlow.running.value)return;
  if(document.value.script.trim()&&document.value.script!==draft){scriptUsePending.value={script:document.value.script,draft,scope:scopeKey.value};return;}
  await applyCreatedScript(draft);
}
async function applyCreatedScript(draft?:string){
  const pending=scriptUsePending.value;
  if(pending&&(pending.scope!==scopeKey.value||pending.script!==document.value.script||pending.draft!==document.value.scriptDraft?.trim())){scriptUsePending.value=null;error.value="剧本已有修改，请重新选择使用";return;}
  const value=draft??pending?.draft;if(!value)return;
  const old=document.value.script;scriptUsePending.value=null;
  let brief:ScriptCreationBrief;try{brief=validatedScriptCreationBrief(document.value.scriptBrief);}catch(cause){error.value=errorMessage(cause);return;}
  document.value={...document.value,script:value,settings:{...document.value.settings,targetDurationSeconds:brief.durationSeconds,targetDurationSourceScript:value},...(old.trim()&&old!==value?{scriptBackup:{script:old,createdAt:new Date().toISOString()}}:{})};
  const scope=scopeKey.value;if(await studio.save()&&scope===scopeKey.value)await selectTab("script");
}
async function startSetup(){
  if(!projectId.value){createStudioProject("creative");setupAfterCreate=true;return;}
  if(setupFlow.running.value||assetPipeline.running.value)return;
  const scope=scopeKey.value;
  if(!await generation.refreshResults()){if(scope===scopeKey.value)error.value=generation.error.value||"原制作状态暂不可读取，请稍后重试";return;}
  if(scope!==scopeKey.value)return;
  await assetPipeline.fillCompleted();
  if(scope!==scopeKey.value)return;
  if(generation.hasPendingSubmission.value||generation.generatingIds.value.length||generation.recoverable.value){error.value="正在核实原设定图任务，请继续原制作";return;}
  if(assetPipeline.hasPending.value&&assetPipeline.inputsCurrent.value){if(setupFlow.pending.value)await setupFlow.resume();else await assetPipeline.resume();return;}
  if(assetPipeline.hasPending.value){if(!assetPipeline.discard())return;}
  if(setupFlow.pending.value&&!setupFlow.discard()){await setupFlow.resume();return;}
  await setupFlow.start();
}
async function clearStaleAssetQueue(resultsChecked=false):Promise<boolean>{
  if(!assetPipeline.hasPending.value||assetPipeline.inputsCurrent.value)return true;
  const scope=scopeKey.value;
  if(!resultsChecked){
    if(!await generation.refreshResults()){if(scope===scopeKey.value)error.value=generation.error.value||"原制作状态暂不可读取，请稍后重试";return false;}
    if(scope!==scopeKey.value)return false;
    await assetPipeline.fillCompleted();
    if(scope!==scopeKey.value)return false;
  }
  if(generation.hasPendingSubmission.value||generation.generatingIds.value.length||generation.recoverable.value){
    error.value="正在核实原设定图任务，请继续原制作";return false;
  }
  if(!assetPipeline.hasPending.value||assetPipeline.inputsCurrent.value)return true;
  return assetPipeline.discard();
}
async function makeSettings() {
  if(setupFlow.running.value && !assetPipeline.running.value)return;
  if(!projectId.value){await startSetup();return;}
  if(!namedSettings.value.length||missingScriptCharacter.value||document.value.script!==document.value.analysedScript){await startSetup();return;}
  const issue=missingSettings.value.map(assetImageInputIssue).find(Boolean);
  if(issue){error.value=issue;return;}
  if(!missingSettings.value.length){toast.success("所有设定图已回填，可直接生成分镜");return;}
  error.value="";
  const scope=scopeKey.value;
  if(!await clearStaleAssetQueue()||scope!==scopeKey.value)return;
  if(setupFlow.pending.value && !assetPipeline.running.value && !setupFlow.discard()){await setupFlow.resume();return;}
  await assetPipeline.enqueue(missingSettings.value);
}
async function resumeSettings() {
  if(busy.value||preparingStoryboard.value||setupFlow.running.value||assetPipeline.running.value)return;
  error.value="";
  if(assetPipeline.hasPending.value&&!assetPipeline.inputsCurrent.value){await makeSettings();return;}
  if(setupFlow.pending.value)await setupFlow.resume();
  else if(assetPipeline.hasPending.value)await assetPipeline.resume();
}
async function verifySettings(){
  if(generation.refreshing.value)return;
  const scope=scopeKey.value,token=getToken();error.value="";
  if(!await generation.refreshResults())return;
  if(scope===scopeKey.value&&token===getToken())await assetPipeline.fillCompleted();
}
async function recoverSettings(){
  if(generation.busy.value||generation.recovering.value)return;
  const scope=scopeKey.value,token=getToken();error.value="";
  await generation.recoverMissingResults();
  if(scope===scopeKey.value&&token===getToken())await assetPipeline.fillCompleted();
}
async function optimizeDescription(asset:CreationAsset){
  if(!projectId.value){error.value="请先保存当前项目";return;}
  if(setupFlow.running.value||shotGeneration.running.value){error.value="当前剧本任务结束后可优化描述";return;}
  const scope=scopeKey.value;
  await studioAi.show("ASSET_DESCRIPTION",asset.id,{background:true});
  if(scope!==scopeKey.value)return;
  if(studioAi.activeJob.value){
    if(studioAi.activeJob.value.targetAsset?.id!==asset.id)error.value="正在处理其他设定，可在任务进度中查看";
    return;
  }
  if(studioAi.canStart.value)await studioAi.start();
  else error.value=studioAi.error.value||"请在任务设置中选择可用文字模型";
}
async function oneClickStoryboard(){
  if(busy.value||generation.busy.value||setupFlow.running.value||assetPipeline.running.value||studioAi.locked.value||shotGeneration.running.value||shotGeneration.pending.value||film.running.value){error.value="请先完成或核实当前制作任务";return;}
  if(!projectId.value){createStudioProject("creative");error.value="请先保存为项目，再生成AI分镜";return;}
  error.value="";
  const scope=scopeKey.value,token=getToken();
  if(!await studio.save()||scope!==scopeKey.value||token!==getToken())return;
  await setupFlow.startStoryboard({regenerate:true,planOnly:true});
}
async function retryStoryboard(){
  const job=studioAi.activeJob.value;
  if(!job||!["STORYBOARD","STORYBOARD_REGENERATE","ORIGINAL_STORYBOARD"].includes(job.operation)
    ||!["FAILED","CANCELLED"].includes(job.status)||studioAi.loading.value||studioAi.applying.value||studioAi.receiptBlocked.value||resolvedStoryboardFailure.value)return;
  await oneClickStoryboard();
}
async function continueStoryboardPrompts(){
  if(!setupFlow.awaitingPrompts.value||timingLocked.value)return;
  studioAi.close();
  await setupFlow.resume();
}
const timingEditable=computed(()=>tab.value!=="script"&&!!projectId.value&&studio.ready.value&&!studio.conflict.value
  &&studioAi.activeJob.value?.projectId===projectId.value&&studioAi.activeJob.value.sourceScript===document.value.script);
const timingLocked=computed(()=>busy.value||studio.saving.value||!!studio.conflict.value||setupFlow.running.value||studioAi.locked.value
  ||generation.busy.value||assetPipeline.running.value||shotGeneration.running.value||film.running.value||videoPromptFlow.running.value);
function editStoryboardTiming(){
  if(!timingEditable.value||timingLocked.value)return;
  studioAi.close();
  void selectTab("script");
}
async function saveTargetDuration(seconds:number){
  if(timingLocked.value||!document.value.script.trim()||!Number.isFinite(seconds)||seconds<1||seconds>3600)return;
  const scope=scopeKey.value;
  document.value.settings={...document.value.settings,targetDurationSeconds:seconds,targetDurationSourceScript:document.value.script};
  if(await studio.save()&&scope===scopeKey.value)toast.success(`全片目标时长已保存为 ${seconds} 秒`);
}
async function nextStoryboard(){
  if(preparingStoryboard.value||busy.value||generation.busy.value||setupFlow.running.value||assetPipeline.running.value||shotGeneration.running.value)return;
  if(scriptStale.value||!document.value.beats.length){error.value="请先按当前剧本完成角色与场景整理，再进入分镜";return;}
  if(missingScriptCharacter.value){error.value=`当前剧本缺少“${missingScriptCharacter.value.name}”的角色设定，请先重新识别角色`;return;}
  if(studioAi.locked.value||shotGeneration.pending.value||boardSubmission.value||boardStorageBlocked.value){error.value="请先完成或核实原AI与分镜生成任务，再进入分镜";return;}
  const version=pageRevision,scope=scopeKey.value,token=getToken();
  const current=()=>pageMounted&&version===pageRevision&&scope===scopeKey.value&&token===getToken();
  const sourceSignature=()=>JSON.stringify({script:document.value.script,analysedScript:document.value.analysedScript,beats:document.value.beats,
    assets:document.value.assets.map(({id,kind,name,description,identityId,lookStage,lookEvidence,voiceDescription,layoutStyle,imageAspectRatio,imagePrompt,mainReferenceAssetId,mainReferenceImageUrl,referenceAssetIds,referenceImages,assetId,imageUrl,imageSource,identityLocked})=>
      ({id,kind,name,description,identityId,lookStage,lookEvidence,voiceDescription,layoutStyle,imageAspectRatio,imagePrompt,mainReferenceAssetId,mainReferenceImageUrl,referenceAssetIds,referenceImages,
        manualImage:imageSource==='UPLOAD'||imageSource==='LIBRARY'||imageSource!=='GENERATED'&&identityLocked?{assetId,imageUrl,imageSource}:null})),
    shots:document.value.shots,settings:document.value.settings});
  const source=sourceSignature();
  const assertSource=()=>{if(source!==sourceSignature())throw Error("剧本或设定已变化，请按当前内容重新点击下一步");};
  preparingStoryboard.value=true;error.value="";
  try {
    if(!await generation.refreshResults()){if(current())error.value=generation.error.value||"原制作状态暂不可读取，请稍后重试";return;}
    if(!current())return;
    assertSource();
    await assetPipeline.fillCompleted();
    if(!current())return;
    assertSource();
    if(generation.hasPendingSubmission.value||generation.generatingIds.value.length){error.value="正在核实原设定图任务，请继续原制作，结果确认后再进入分镜";return;}
    if(!await clearStaleAssetQueue(true)||!current())return;
    if(!await studio.save()||!current())return;
    assertSource();
    if(!settingsReady.value||setupFlow.pending.value)await setupFlow.startStoryboard({generateMissingImages:true});
    else {
      await selectTab("storyboard");
      if(current()&&!currentStoryboard.value)await setupFlow.startStoryboard();
    }
  } catch(cause) {if(current())error.value=errorMessage(cause);}
  finally {if(current())preparingStoryboard.value=false;}
}
async function repairBoard(){
  if(busy.value||shotGeneration.running.value||assetPipeline.running.value||setupFlow.running.value)return;
  const version=pageRevision,scope=scopeKey.value,token=getToken(),snapshot=JSON.stringify(document.value);
  const current=()=>version===pageRevision&&scope===scopeKey.value&&token===getToken();
  busy.value=true;error.value="";
  try{
    if(document.value.originalStoryboard?.provenance==="VIMIX_COMPAT"){
      await capabilityRequest;if(!current())return;
      const messages=await shotGeneration.refreshResults();if(!current())return;
      const task=unfinishedTask(messages);if(task)throw Error(generationGuardText(task));
      if(snapshot!==JSON.stringify(document.value))throw Error("镜头已变化，请按当前内容重新分配时间");
      const source=readStudio(JSON.parse(snapshot)),repaired=repairStoryboards(source,maxShotDurationSeconds.value??30);
      if(JSON.stringify(source.shots)===JSON.stringify(repaired.shots)){toast.success("当前镜头时间无需调整，已有视频保留");return;}
      const next=replaceCompatibleStudioShots(source,repaired.shots,"LOCAL_REPAIR");
      document.value={...withStoryboardBackup(source),shots:next.shots,originalStoryboard:next.originalStoryboard,storyboardGroups:next.storyboardGroups};
      if(!await studio.save())throw Error(studio.error.value||"分镜已保留在本机，请完成同步");
      if(current())toast.success("已重新分配动作与对白时间");return;
    }
    if(!localProjects.supported.value)throw Error("请在桌面客户端重新分配时间，以便先保存完整项目和视频备份");
    const messages=await shotGeneration.refreshResults();if(!current())return;
    const task=unfinishedTask(messages);if(task)throw Error(generationGuardText(task));
    if(snapshot!==JSON.stringify(document.value))throw Error("镜头已变化，原分镜未修改");
    const source=readStudio(JSON.parse(snapshot)),result=repairOriginalStudioDocument(source);
    if(!result.changed){toast.success("当前镜头时间无需调整，已有视频保留");return;}
    if(!await localProjects.saveLocal())throw Error(localProjects.error.value||"完整本地备份未完成，原分镜未替换");
    if(!current())return;
    if(snapshot!==JSON.stringify(document.value))throw Error("备份期间分镜已变化，原分镜未替换");
    document.value={...withStoryboardBackup(source),shots:result.shots,originalStoryboard:result.originalState};
    if(!await studio.save())throw Error(studio.error.value||"分镜已保留在本机，请完成同步");
    if(current())toast.success("已重新分配动作与对白时间");
  }catch(cause){if(current())error.value=errorMessage(cause);}finally{if(current())busy.value=false;}
}
function restoreBoard(){try{document.value=restoreStoryboardBackup(document.value);toast.success("已恢复分镜备份");}catch(cause){error.value=errorMessage(cause);}}
async function adoptGeneratedAsset(target:CreationAsset){const id=projectId.value,scope=scopeKey.value;
  const asset=await generation.adoptResult(target);
  if(!asset||scope!==scopeKey.value||id!==projectId.value)return;
  if(!document.value.assets.some(item=>item.id===target.id)){toast.success("设定已移除，生成图片已保存在素材库");return;}
  document.value.assets=document.value.assets.map(item=>item.id===target.id?{...item,assetId:asset.id,imageUrl:asset.url||undefined,identityLocked:true,imageSource:"GENERATED"}:item);
  if(await studio.save())toast.success("已固定设定图，后续分镜将使用此素材");
}
async function generateShot(shot:CreationShot,stage:"image"|"video"){
  if(videoPromptFlow.running.value)return;
  if(stage==="video"&&shotGeneration.recoverable.value){await recoverVideoResults();return;}
  if(stage==="video"&&shotGeneration.pending.value&&shotGeneration.hasPendingSubmission.value&&!shotGeneration.running.value){await shotGeneration.resume();return;}
  const version=pageRevision,scope=scopeKey.value,token=getToken(),signature=studioFilmSource(document.value);
  error.value="";
  try{await capabilityRequest;if(!pageMounted||version!==pageRevision||scope!==scopeKey.value||token!==getToken())return;
    if(signature!==studioFilmSource(document.value))throw Error("草稿已更新，请按当前内容重新生成");
    if(stage==="video"&&shot.durationSeconds>(maxShotDurationSeconds.value??30))throw Error(`当前视频模型每镜最多${maxShotDurationSeconds.value??30}秒，请先调整镜长或拆分镜头`);
    if(stage==="video"){
      assertStudioTargetDuration(document.value);
      if(!await videoPromptFlow.prepare([shot.id]))return;
      if(!pageMounted||version!==pageRevision||scope!==scopeKey.value||token!==getToken())return;
    }
    const current=document.value.shots.find(item=>item.id===shot.id);if(!current)throw Error("当前镜头已移除");
    const prompt=stage==="image"?compileFirstFramePrompt(current,document.value.assets,document.value.settings.visualStyle):studioVideoPrompt(document.value,current);
    if(prompt.length>(stage==="image"?2000:20000))throw Error(`本镜提示词超过${stage==="image"?2000:20000}字，请先精简或拆分镜头`);
    await shotGeneration.enqueue({stage,shotIds:[shot.id],skipExisting:false});
  }catch(cause){error.value=errorMessage(cause);}
}
async function generateShotRange(request:{stage:"image"|"video";shotIds:string[];skipExisting:boolean;retryFailed?:boolean}){
  if(videoPromptFlow.running.value)return;
  if(request.stage==="image"||request.retryFailed){await (request.retryFailed?shotGeneration.retryFailed(request.shotIds,request.stage):shotGeneration.start(request));return;}
  if(shotGeneration.recoverable.value){await recoverVideoResults();return;}
  if(shotGeneration.pending.value&&shotGeneration.hasPendingSubmission.value){await shotGeneration.resume();return;}
  const scope=scopeKey.value,token=getToken();
  try{await capabilityRequest;if(scope!==scopeKey.value||token!==getToken())return;assertStudioTargetDuration(document.value);
    const ids=request.shotIds.filter(id=>!request.skipExisting||!shotVideos.value[id]?.candidateId&&!document.value.shots.find(shot=>shot.id===id)?.videoAssetId);
    if(ids.length&&!await videoPromptFlow.prepare(ids))return;
    if(scope===scopeKey.value&&token===getToken())await shotGeneration.start(request);
  }catch(cause){if(scope===scopeKey.value)error.value=errorMessage(cause);}
}
async function optimizeVideoPrompts(ids:string[]){
  if(busy.value||generation.busy.value||setupFlow.running.value||assetPipeline.running.value||shotGeneration.running.value||videoPromptFlow.running.value||studioAi.locked.value)return;
  if(shotGeneration.hasPendingSubmission.value||shotGeneration.recoverable.value){error.value="请先继续或核实原视频任务，再优化提示词";return;}
  await videoPromptFlow.prepare(ids,{force:true,forVideo:false});
}
async function uploadShotFrame(file:File,shotId:string){const version=pageRevision,scope=scopeKey.value,token=getToken(),signature=JSON.stringify(document.value);
  try{if(shotGeneration.running.value)throw Error("本镜生成进行中，请稍后更换首帧");if(!file.type.startsWith("image/"))throw Error("请选择图片首帧");
    const uploaded=await assetApi.upload("IMAGE",file);if(!pageMounted||version!==pageRevision||scope!==scopeKey.value||token!==getToken())return;
    if(signature!==JSON.stringify(document.value))throw Error("上传期间镜头已变化，图片已保存在素材库，请重新选择");
    if(!await shotGeneration.bindFirstFrame(shotId,uploaded.asset))throw Error("镜头已变化，请重新选择首帧");
  }catch(cause){if(pageMounted&&version===pageRevision)error.value=errorMessage(cause);}}
async function pickShotFrame(ids:number[]){const shotId=firstFramePicker.value,scope=scopeKey.value,token=getToken(),signature=JSON.stringify(document.value);if(!shotId||!ids[0])return;
  try{if(shotGeneration.running.value)throw Error("请先停止生成队列再更换首帧");const selected=await assetApi.get(ids[0]);if(!pageMounted||scope!==scopeKey.value||token!==getToken())return;
    if(signature!==JSON.stringify(document.value)||shotGeneration.running.value)throw Error("选择期间镜头已变化，请重新选择首帧");
    if(!await shotGeneration.bindFirstFrame(shotId,selected.asset))throw Error("镜头已变化，请重新选择首帧");firstFramePicker.value=null;}catch(cause){if(pageMounted&&scope===scopeKey.value&&token===getToken())error.value=errorMessage(cause);}}
function clearShotFrame(id:string){if(shotGeneration.running.value)return;document.value.shots=document.value.shots.map(shot=>shot.id===id?{...shot,firstFrameAssetId:undefined,firstFrameUrl:undefined,firstFrameSignature:undefined,firstFrameSignatureVersion:undefined,firstFrameSource:undefined,firstFrameSourceCandidateId:undefined,imageUrl:undefined,videoUrl:undefined,videoCandidateId:undefined}:shot);}
</script>

<template>
  <div class="studio-page">
    <header class="studio-header"><div class="studio-heading"><span class="studio-symbol"><VIcon name="layers" :size="21" /></span><div><div class="heading-line"><h1>{{ sectionTitle }}</h1><span class="workspace-tag">STUDIO</span></div></div></div><div v-if="section!=='overview'" class="project-controls"><select aria-label="当前创作项目" :value="projectId || 0" :disabled="studio.loading.value || creating || studio.saving.value" @change="changeProject"><option :value="0">本机新草稿</option><option v-if="currentProject && !library.studioProjects.some(p=>p.id===currentProject?.id)" :value="currentProject.id">{{ currentProject.title }}</option><option v-for="project in library.studioProjects" :key="project.id" :value="project.id">{{ project.title }}</option></select><button class="btn sm" @click="createStudioProject(section==='media'?'media':'creative')"><VIcon name="plus" :size="15" />新建项目</button><template v-if="localProjects.supported.value"><button class="btn sm" :disabled="!projectId || localProjects.saving.value" @click="localProjects.saveLocal()">{{localProjects.saving.value ? '正在保存…' : '保存项目到本地'}}</button><button class="btn sm" @click="openLocalProjects('projects')">本地作品</button></template><details class="project-menu"><summary aria-label="项目更多操作"><VIcon name="more" :size="20" /></summary><div><button v-if="localProjects.supported.value" @click="openLocalProjects('settings')">本地保存设置</button><button :disabled="exportingProject || !projectId" @click="exportProject">{{ exportingProject ? '正在打包…' : '导出完整项目与媒体' }}</button><button @click="exportDocument">导出项目 JSON</button><button @click="importer?.click()">导入项目 JSON</button></div></details><input ref="importer" type="file" accept=".json,application/json" class="sr-only" @change="importDocument" /></div></header>
    <div v-if="section!=='overview' && !workspaceMismatch" class="module-bar" :class="{'creative-steps':section==='creative'}"><nav class="module-tabs" role="tablist" aria-label="创作模块"><button v-for="(item,index) in activeTabs" :key="item.id" role="tab" :aria-selected="tab===item.id" :class="{active:tab===item.id}" @click="selectTab(item.id)"><b v-if="section==='creative'" class="step-number">{{ index+1 }}</b><VIcon v-else :name="item.icon" :size="17" /><span>{{ item.id==='script'?'编辑剧本':item.id==='storyboard'?'分镜生成':item.label }}</span><i v-if="(item.id==='cast'&&document.assets.length)||(item.id==='storyboard'&&document.shots.length)">{{ item.id==='cast'?document.assets.length:document.shots.length }}</i></button></nav><div class="save-state" role="status"><span :class="{dirty:studio.dirty.value}" />{{ studio.status.value }}<button v-if="studio.error.value" class="link-btn" @click="studio.save">重试</button><button v-if="studio.conflict.value" class="link-btn" @click="conflictOpen=true">处理版本冲突</button></div></div>
    <div v-if="pageError" class="studio-error" role="alert"><VIcon name="alert" :size="16" /><span>{{ pageError }}</span><button class="btn ghost icon sm" aria-label="收起提示" @click="error='';studio.error.value=''"><VIcon name="close" :size="14" /></button></div>
    <button v-if="!workspaceMismatch && (boardSubmission || generation.hasPendingSubmission.value)" type="button" class="btn sm pending-submission" :disabled="busy || generation.busy.value" @click="boardSubmission ? retryBoardSubmission() : generation.retryPendingSubmission()">核实原请求</button>
    <ContentTransition :view-key="`${scopeKey}:${section}:${tab}`" :pending="studio.loading.value" preserve fill>
    <StudioTaskProgress v-if="section==='creative' && !workspaceMismatch" :ai="studioAi" :activity="showAssetQueue ? assetPipeline.activity.value : []"
      :pipeline-running="assetPipeline.running.value" :pipeline-status="showAssetQueue ? assetPipeline.status.value : ''"
      :pipeline-pending="showAssetQueue && assetPipeline.hasPending.value" :pipeline-recoverable="generation.recoverable.value" :pipeline-recovering="generation.recovering.value"
      :pipeline-status-details="showAssetQueue ? generation.resultStatus.value : ''" @verify-assets="verifySettings" @recover-assets="recoverSettings" @retry-assets="resumeSettings"
      :flow-status="setupFlow.running.value || setupFlow.awaitingPrompts.value ? setupFlow.status.value : videoPromptFlow.running.value ? videoPromptFlow.status.value : ''" :timing-editable="timingEditable" :resolved-storyboard="resolvedStoryboardFailure" :continue-prompts="setupFlow.awaitingPrompts.value" @edit-timing="editStoryboardTiming" @resume-prompts="continueStoryboardPrompts" @retry-storyboard="retryStoryboard" />
    <StudioAiPanel v-if="section==='creative' && !workspaceMismatch" :controller="studioAi" :timing-editable="timingEditable" :resolved-storyboard="resolvedStoryboardFailure" :continue-prompts="setupFlow.awaitingPrompts.value" @edit-timing="editStoryboardTiming" @resume-prompts="continueStoryboardPrompts" />
    <section v-if="section==='creative' && !workspaceMismatch && film.running.value && film.status.value" class="studio-film-result" aria-label="完整视频生成进度">
      <p role="status">{{ film.status.value }}</p>
    </section>
    <div class="studio-content" :aria-busy="studio.loading.value"><div v-if="workspaceMismatch" class="workspace-mismatch" role="alert"><p>此会话属于工作台，请在工作台中查看。</p><RouterLink class="btn" :to="`/workbench/${projectId}`">打开工作台</RouterLink></div><StudioOverview v-else-if="section==='overview'" :projects="library.studioProjects" :nickname="session.profile?.nickname" :loading="!library.loaded" :project-sections="projectSections" :focus-project-id="projectId" @create="createStudioProject" @open="openStudioProject" @navigate="navigateStudioSection" /><MediaStudio v-else-if="tab==='image'||tab==='video'" :key="`${ownerId}:${tab}`" :mode="tab" :project-id="projectId" :seed="mediaSeed" @request-project="createOpen=true" @changed="library.refresh" @use-result="useResult" />
      <div v-else-if="studio.loading.value" class="loading"><span class="spinner" />正在读取创作项目…</div>
      <ScriptCreatorStudio v-else-if="tab==='write'" :recommended="!!document.scriptRecommendationIdea && document.scriptRecommendationIdea===document.scriptBrief?.idea.trim()" :recommending="setupFlow.running.value && studioAi.operation.value==='SCRIPT_RECOMMEND'" @recommend="createScreenplay($event,true)" :key="`${ownerId}:${projectId}:write`" :model-value="document.scriptDraft??''" :brief="document.scriptBrief??defaultScriptCreationBrief()" :warnings="scriptDraftWarnings" :busy="setupFlow.running.value || studioAi.locked.value" :disabled="busy || creating || generation.busy.value || shotGeneration.running.value" :status="setupFlow.status.value" :error="error" @update:model-value="document.scriptDraft=$event" @update:brief="document.scriptBrief=$event" @create="createScreenplay" @next="useCreatedScript" @use-existing="selectTab('script')" />
      <ScriptStudio v-else-if="tab==='script'" :key="`${ownerId}:${projectId}:script`" v-model:script="document.script" v-model:visual-style="document.settings.visualStyle" :beat-count="document.beats.length" :character-count="characterCount" :scene-count="sceneCount" :warnings="warnings" :stale="scriptStale" :ai-enabled="true" :ai-busy="studioAi.starting.value" :setup-running="setupFlow.running.value || busy" :setup-pending="setupFlow.pending.value" :setup-status="setupFlow.status.value" :target-duration-seconds="studioTargetDurationSeconds(document)" :timing-locked="timingLocked" @save-target-duration="saveTargetDuration" @setup="startSetup" @setup-resume="setupFlow.resume" @setup-stop="setupFlow.stop" @ai-analyse="showAi('ASSETS')" @analyse="analyse" @sample="setSample" @next="analyse" />
      <CastStudio v-else-if="tab==='cast'" :key="`${ownerId}:${projectId}:cast`" v-model="document.assets" :visual-style="document.settings.visualStyle" :identification-enabled="true" :identifying="studioAi.starting.value || setupFlow.running.value && !assetPipeline.running.value" :auto-fill="true" :pipeline-running="assetPipeline.running.value || setupFlow.running.value" :pipeline-pending="showAssetQueue && (assetPipeline.hasPending.value || setupFlow.pending.value)" :pipeline-resume-label="setupFlow.resumeLabel.value" :pipeline-status="showAssetQueue ? (assetPipeline.running.value || assetPipeline.hasPending.value ? assetPipeline.status.value : setupFlow.status.value || assetPipeline.status.value) : undefined" @make="makeSettings" @generate-missing="makeSettings" @pipeline-resume="resumeSettings" @pipeline-stop="setupFlow.stop" @pipeline-discard="assetPipeline.discard" @ai-audit="showAi('ASSET_AUDIT')" :adopting-ids="generation.adoptingIds.value" @adopt-result="adoptGeneratedAsset" :generating-ids="generation.generatingIds.value" :generated-images="generation.generatedImages.value" @identify="showAi('ASSETS')" @optimize-description="optimizeDescription" @generate-many="generateAssets" @generate="generateAsset" @next="nextStoryboard" />
      <StoryboardStudio v-else @ai-one-click="oneClickStoryboard" :queue-recoverable="shotGeneration.recoverable.value" :queue-recovering="shotGeneration.recovering.value" @recover-queue="recoverVideoResults" :finished-film="finishedFilm" :queued-shot-ids="shotGeneration.queuedShotIds.value" :compose-ready="document.shots.length > 0 && document.shots.every(shot=>!!shotVideos[shot.id]?.candidateId || !!shot.videoAssetId)" :film-busy="film.running.value" @compose="film.composeOnly()" :original-workflow-only="true" :key="`${ownerId}:${projectId}:storyboard`" :shots="document.shots" :native-patch="document.originalStoryboard?nativeShotPatch:undefined" :native-resize="document.originalStoryboard?nativeShotResize:undefined" :native-duration-limit="document.originalStoryboard?.provenance==='VIMIX_COMPAT'?Math.min(30,maxShotDurationSeconds??30):undefined" :native-move="document.originalStoryboard?nativeShotMove:undefined" :native-split="document.originalStoryboard?nativeShotSplit:undefined" :native-delete="document.originalStoryboard?nativeShotDelete:undefined" :assets="document.assets" :max-shot-duration-seconds="maxShotDurationSeconds" :generated-images="shotImages" :generated-videos="shotVideos" :settings="document.settings" :queue-busy="shotGeneration.running.value" :queue-current-shot-id="shotGeneration.currentShotId.value" :queue-failed-ids="shotGeneration.failedShotIds.value" :queue-failure="shotGeneration.queueFailure.value" :queue-status="shotGeneration.status.value" :queue-pending="shotGeneration.pending.value" :queue-stage="shotGeneration.queueStage.value" :has-backup="!!document.storyboardBackup" :calibration-count="document.calibrationRecords?.length || 0" :visual-style="document.settings.visualStyle" :duration-seconds="document.settings.durationSeconds" :target-duration-seconds="studioTargetDurationSeconds(document)" :video-prompts="submittedVideoPrompts.prompts" :video-prompt-errors="submittedVideoPrompts.errors" :video-prompt-origins="submittedVideoPrompts.origins" :first-frame-modes="firstFrameModes" :aspect-ratio="document.settings.aspectRatio" :valid="validation.valid" :validation-errors="validation.errors" :busy="busy || generation.busy.value || assetPipeline.running.value || setupFlow.running.value || studioAi.locked.value || videoPromptFlow.running.value" :stale="stale" :script-stale="scriptStale || !document.beats.length" :script="document.script" :ai-enabled="true" :per-shot-generation-enabled="true" @ai-build="showAi('STORYBOARD')" @ai-split="showAi('STORYBOARD_SPLIT')" @ai-detail="showAi('STORYBOARD_DETAIL')" @ai-regenerate="showAi('STORYBOARD_REGENERATE')" @ai-refine="showAi('STORYBOARD_REFINE',$event)" @ai-video-prompt="optimizeVideoPrompts" @update:settings="document.settings={...document.settings,...$event}" @generate-range="generateShotRange" @stop-queue="shotGeneration.stop" @resume-queue="shotGeneration.resume" @calibrate-film="calibrateFilm" @export-calibration="exportCalibration" @export-native-json="exportNativeStoryboard" @repair="repairBoard" @restore-backup="restoreBoard" @restore-structure-prompt="restoreShotPrompt" @upload-first-frame="uploadShotFrame" @pick-first-frame="firstFramePicker=$event" @clear-first-frame="clearShotFrame" @request-assets="selectTab('cast')" @generate-shot="generateShot" @update:shots="updateStoryShots" @update:duration-seconds="document.settings.durationSeconds=$event" @update:aspect-ratio="document.settings.aspectRatio=$event" @build="build" @publish="generateFilmVideos" @back="selectTab('script')" />
    </div>
    </ContentTransition>
    <footer v-if="!workspaceMismatch && section==='creative' && (tab==='script'||tab==='cast')" class="workflow-footer"><div class="story-steps"><button @click="selectTab('write')"><b>1</b>创作剧本</button><i /><button :class="{current:tab==='script',done:document.beats.length>0}" @click="selectTab('script')"><b>2</b>剧本</button><i /><button :class="{current:tab==='cast',done:document.assets.length>0}" @click="selectTab('cast')"><b>3</b>角色与场景</button><i /><button @click="selectTab('storyboard')"><b>4</b>分镜</button></div><div v-if="tab==='cast'" class="storyboard-next"><span v-if="missingSettings.length" class="missing-settings" :title="missingSettingNames">待制作：{{ missingSettingNames }}</span><button class="btn primary sm" :disabled="!document.beats.length||scriptStale||preparingStoryboard||busy||generation.busy.value||setupFlow.running.value||assetPipeline.running.value||shotGeneration.running.value||studioAi.locked.value||shotGeneration.pending.value||!!boardSubmission||boardStorageBlocked" @click="nextStoryboard">{{ preparingStoryboard ? '正在核实设定图…' : storyboardActionLabel }}<VIcon name="arrow-right" :size="15" /></button></div><button v-else class="btn ghost sm" @click="studio.save">保存草稿</button></footer>
    <ModalDialog :open="!!scriptUsePending" title="使用新剧本" @close="scriptUsePending=null"><p class="dialog-copy">新剧本将替换当前用于制作的剧本。原剧本会保留备份；已有图片和视频仍保留，角色设定与分镜需按新剧本重新核对。</p><template #footer><button class="btn" @click="scriptUsePending=null">保留当前剧本</button><button class="btn primary" @click="applyCreatedScript()">使用新剧本</button></template></ModalDialog>
    <ModalDialog :open="createOpen" title="新建创作项目" @close="closeCreate"><label class="field"><span>项目名称</span><input v-model="createTitle" class="input" maxlength="100" @keydown.enter="createProject" /></label><template #footer><button class="btn" :disabled="creating" @click="closeCreate">取消</button><button class="btn primary" :disabled="creating" @click="createProject">{{ creating?'正在创建…':'创建项目' }}</button></template></ModalDialog>
    <ModalDialog :open="replaceAction!==null" :title="replaceAction==='build'?'重新编排分镜':replaceAction==='sample'?'载入示例剧本':'导入创作项目'" @close="replaceAction=null"><p class="dialog-copy">{{ replaceAction==='build'?'将按当前原文和镜长重新编排，替换本草稿的镜头编辑。已经发布或生成的方案版本保留。':replaceAction==='sample'?'示例会替换当前输入的剧本。你可以先导出项目保留原稿。':'导入内容会替换当前创作草稿，已经发布的生成方案和结果保留。' }}</p><template #footer><button class="btn" @click="replaceAction=null">取消</button><button class="btn primary" @click="applyReplacement">{{ replaceAction==='build'?'重新编排':'替换当前草稿' }}</button></template></ModalDialog>
    <ModalDialog :open="conflictOpen&&!!studio.conflict.value" title="创作项目有其他版本" @close="conflictOpen=false"><p class="dialog-copy">服务器版本已被更新，本机未同步的编辑仍保留。请选择本次要继续使用的版本。</p><template #footer><button class="btn" @click="studio.resolveConflict(false)">使用服务器版本</button><button class="btn primary" @click="studio.resolveConflict(true)">保留本机编辑并同步</button></template></ModalDialog>
    <ModalDialog :open="firstFramePicker!==null" title="选择本镜首帧" :width="760" @close="firstFramePicker=null"><StudioReferencePicker :model-value="[]" :max="1" :disabled="shotGeneration.running.value" @update:model-value="pickShotFrame" /></ModalDialog>
    <StudioLocalProjectsDialog :open="localProjectsOpen" :controller="localProjects" :initial-pane="localProjectsPane" @close="localProjectsOpen=false" @restore-document="studio.replace($event)" />
  </div>
</template>

<style scoped>
.studio-film-result{flex:none;padding:10px 24px;border-bottom:1px solid var(--border);display:flex;align-items:center;gap:18px;font-size:12px;color:var(--muted)}.studio-film-result p{margin:0}.studio-film-result video{max-height:140px;max-width:240px;border-radius:7px}
.storyboard-next{display:flex;align-items:center;gap:14px;min-width:0;max-width:65%}.storyboard-next>.missing-settings{min-width:0;max-width:30em;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:11px;color:var(--muted)}.storyboard-next>.btn{flex:none}@media(max-width:950px){.storyboard-next{max-width:none}.storyboard-next>.missing-settings{display:none}}
.workspace-mismatch{padding:28px;display:flex;flex-direction:column;align-items:flex-start;gap:12px;color:var(--text-2)}
.pending-submission{align-self:flex-start;margin:10px 28px}
.studio-page{height:100%;display:flex;flex-direction:column;min-width:0;min-height:0;background:var(--bg)}.studio-header{height:94px;min-height:94px;display:flex;align-items:center;justify-content:space-between;padding:0 28px;border-bottom:1px solid var(--border);gap:20px}.studio-heading{display:flex;align-items:center;gap:14px}.studio-symbol{width:41px;height:41px;border:1px solid var(--border);border-radius:11px;display:grid;place-items:center}.heading-line{display:flex;align-items:center;gap:12px}h1{font-size:20px;font-weight:550;letter-spacing:-.5px;margin:0}.workspace-tag{font-size:11px;font-weight:600;letter-spacing:1.3px;border:1px solid var(--border);padding:3px 5px;border-radius:4px;color:var(--faint)}.studio-heading p{font-size:12px;color:var(--faint);margin:7px 0 0}.project-controls{display:flex;align-items:center;gap:10px;min-width:0}.project-controls select{max-width:220px;min-width:100px;height:32px;border:0;background:transparent;font-size:12px;color:var(--muted);outline:none;cursor:pointer}.project-menu{position:relative}.project-menu summary{list-style:none;display:grid;place-items:center;cursor:pointer;padding:8px;border-radius:7px}.project-menu summary::-webkit-details-marker{display:none}.project-menu[open]>div{position:absolute;right:0;top:36px;z-index:20;min-width:170px;background:var(--surface-overlay);border:1px solid var(--border);border-radius:9px;box-shadow:var(--shadow-lg);padding:5px}.project-menu button{display:block;width:100%;text-align:left;font-size:12px;padding:10px;border:0;border-radius:5px;background:none}.project-menu button:hover{background:var(--primary-soft)}.module-bar{display:flex;justify-content:space-between;align-items:center;gap:10px;padding:0 28px;height:59px;min-height:59px;border-bottom:1px solid var(--border)}.module-tabs{display:flex;gap:24px;align-items:stretch;height:100%;overflow:auto}.module-tabs>button{position:relative;flex:none;display:flex;align-items:center;gap:8px;border:0;background:none;font-size:12px;color:var(--faint);padding:0 1px}.module-tabs>button.active{color:var(--text);font-weight:550}.module-tabs>button.active:after{content:"";position:absolute;bottom:0;height:2px;left:0;right:0;background:var(--primary);border-radius:2px}.step-number{width:24px;height:24px;border:1px solid var(--border);border-radius:6px;display:grid;place-items:center;font-size:11px;font-weight:500}.creative-steps{height:77px;min-height:77px}.creative-steps .module-tabs{gap:14px;flex:1}.creative-steps .module-tabs>button{flex:1;justify-content:flex-start;padding:0 15px;border-inline-end:1px solid var(--border)}.creative-steps .module-tabs>button.active{background:var(--primary-soft)}.module-tabs i{font-style:normal;font-size:11px;font-weight:400;border:1px solid var(--border);border-radius:4px;min-width:16px;padding:2px;text-align:center}.save-state{display:flex;gap:6px;align-items:center;white-space:nowrap;font-size:11px;color:var(--faint)}.save-state>span{width:5px;height:5px;border-radius:50%;background:var(--faint);opacity:.6}.save-state>span.dirty{background:var(--warning)}.save-state button{font-size:11px}.studio-content{flex:1;min-height:0;overflow:hidden}.workflow-footer{height:57px;flex:none;display:flex;align-items:center;justify-content:space-between;padding:0 28px;border-top:1px solid var(--border)}.workflow-footer>span{font-size:11px;color:var(--faint)}.story-steps{display:flex;align-items:center;gap:14px}.story-steps button{display:flex;align-items:center;gap:7px;font-size:11px;color:var(--faint);border:0;background:none;padding:5px}.story-steps button.current{color:var(--text);font-weight:550}.story-steps b{font-size:11px;font-weight:500;width:18px;height:18px;border:1px solid var(--border);border-radius:50%;display:grid;place-items:center}.story-steps button.current b{color:var(--on-primary);background:var(--primary);border-color:var(--primary)}.story-steps i{width:35px;height:1px;background:var(--border)}.studio-error{padding:9px 22px;background:var(--danger-soft);color:var(--danger);font-size:12px;display:flex;align-items:center;gap:8px;flex:none}.studio-error>span{flex:1;line-height:1.7}.loading{height:100%;display:flex;align-items:center;justify-content:center;gap:10px;color:var(--muted);font-size:12px}.spinner{width:16px;height:16px;border:2px solid var(--border);border-top-color:var(--text);border-radius:50%;animation:spin 1s linear infinite}.dialog-copy{font-size:13px;color:var(--muted);line-height:1.9;margin-bottom:20px}@keyframes spin{to{transform:rotate(360deg)}}@media(prefers-reduced-motion:reduce){.spinner{animation:none}}@media(max-width:1200px){.studio-header,.module-bar{padding-inline:20px}.module-tabs{gap:17px}.workspace-tag{display:none}.save-state{max-width:120px;overflow:hidden}.workflow-footer{padding-inline:20px}}@media(max-width:950px){.studio-header{padding-inline:16px;height:80px;min-height:80px}.project-controls select{max-width:130px}.studio-symbol{display:none}.module-bar{padding-inline:16px}.module-tabs{gap:18px}.module-tabs>button svg{display:none}.save-state{display:none}.workflow-footer>span{display:none}.story-steps{gap:7px}.story-steps i{width:16px}}
</style>
