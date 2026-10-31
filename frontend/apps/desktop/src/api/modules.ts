import { ApiError, http, openEventStream, request } from "./http";
import type { ProjectImportHistory } from "@/types/project-import";
import type {
  AuthOptions, Channel, CreditOverview, KindPreference, LedgerEntry, LoginResult, MembershipView, ModelKind, Order,
  PageResult, Profile, Purpose, SendResult, UserSetting,
} from "@/types/api";
import type {
  AnalysisReport, AnalysisRow, Asset, AssetDetail, AssetType, CommentList, ConnectionStatus, ContextEstimate, Creator,
  CreatorDetail, CreatorPreview, CreatorTranscript, MessageView, Notification, PlanDetail, ProfileView, ProjectDetail, Project, Quote,
  ReferenceVideo, RepeatConfig, RuleBody, RuleSkill, RuleVersion, RuleView, Selection, SyncJob, Tag, TaskRow, Work, WorkEvent,
  WorkGroup, PendingWorkCandidate, SourceAccount, SourceAccountPool, SourceAccountPolicy, ReferencePlayback, CanvasView, ElementAction,
  CandidateView, GenerationStage, ImageSelection, ArchivedChat, ChatArchiveResult, TaskView, VideoReviewQuote,
} from "@/types/content";

/** 各业务模块接口；页面只调用这里，不拼接地址。 */
export const authApi = {
  options: () => http.get<AuthOptions>("/api/v1/auth/options"),
  sendCode: (channel: Channel, target: string, purpose: Purpose) =>
    http.post<SendResult>("/api/v1/auth/codes", { channel, target, purpose }),
  loginPassword: (identifier: string, password: string) =>
    http.post<LoginResult>("/api/v1/auth/login/password", { identifier, password }),
  loginCode: (channel: Channel, target: string, code: string) =>
    http.post<LoginResult>("/api/v1/auth/login/code", { channel, target, code }),
  registerPassword: (accountName: string, password: string, nickname: string) =>
    http.post<LoginResult>("/api/v1/auth/register/password", { accountName, password, nickname }),
  registerCode: (channel: Channel, target: string, code: string, password: string, nickname: string) =>
    http.post<LoginResult>("/api/v1/auth/register/code", { channel, target, code, password, nickname }),
  recover: (channel: Channel, target: string, code: string, newPassword: string) =>
    http.post<null>("/api/v1/auth/recover", { channel, target, code, newPassword }),
};

export const accountApi = {
  profile: () => http.get<Profile>("/api/v1/me"),
  nickname: (nickname: string) => http.put<Profile>("/api/v1/me/nickname", { nickname }),
  avatar: (file: File) => {
    const form = new FormData();
    form.append("file", file);
    return http.upload<Profile>("/api/v1/me/avatar", form);
  },
  bindCode: (channel: Channel, target: string) => http.post<SendResult>("/api/v1/me/bindings/codes", { channel, target }),
  bind: (channel: Channel, target: string, code: string) => http.post<Profile>("/api/v1/me/bindings", { channel, target, code }),
  unbind: (channel: Channel) => http.del<Profile>(`/api/v1/me/bindings/${channel}`),
  password: (oldPassword: string | null, newPassword: string) => http.put<null>("/api/v1/me/password", { oldPassword, newPassword }),
  settings: () => http.get<UserSetting>("/api/v1/me/settings"),
  saveSettings: (s: UserSetting) => http.put<UserSetting>("/api/v1/me/settings", s),
  logout: () => http.post<null>("/api/v1/me/logout"),
  logoutOthers: () => http.post<null>("/api/v1/me/logout-others"),
  notifications: () => http.get<{ list: Notification[]; unread: number }>("/api/v1/notifications"),
  markRead: () => http.post<null>("/api/v1/notifications/read"),
};

export const billingApi = {
  membership: () => http.get<MembershipView>("/api/v1/membership"),
  credits: () => http.get<CreditOverview>("/api/v1/credits"),
  ledger: (page: number, types: string[] = [], pageSize = 20) =>
    http.get<PageResult<LedgerEntry>>(`/api/v1/credits/ledger?page=${page}&pageSize=${pageSize}${types.map((t) => `&types=${encodeURIComponent(t)}`).join("")}`),
  buyPackage: (skuVersionId: number, returnContext: string) =>
    http.post<Order>("/api/v1/orders/credit-package", { skuVersionId, returnContext }),
  buyMembership: (skuVersionId: number, returnContext: string) =>
    http.post<Order>("/api/v1/orders/membership", { skuVersionId, returnContext }),
  order: (orderNo: string, signal?: AbortSignal) => http.get<Order>("/api/v1/orders/" + encodeURIComponent(orderNo), signal),
  pay: (orderNo: string, type: string) => http.post<{ orderNo: string; payUrl: string }>(`/api/v1/orders/${orderNo}/pay`, { type }),
  devPay: (orderNo: string) => http.post<{ outcome: string; orderStatus: string }>(`/api/v1/orders/${orderNo}/dev-sandbox-pay`),
};

export const modelApi = {
  preferences: (signal?: AbortSignal) => http.get<KindPreference[]>("/api/v1/models/preferences", signal),
  update: (kind: ModelKind, modelId: number | null, reasoningEffort: string | null) =>
    http.put<KindPreference>(`/api/v1/models/preferences/${kind}`, { modelId, reasoningEffort }),
};

export function parseCreatorTranscripts(value: unknown): CreatorTranscript[] {
  const fail = (): never => { throw new ApiError('BAD_RESPONSE', '视频文案返回格式不正确，请重新加载', 0, null, ''); };
  if (!Array.isArray(value) || value.length > 30) return fail();
  const seen = new Set<number>();
  const rows = value.map((item: unknown): CreatorTranscript => {
    if (!item || typeof item !== 'object' || !('referenceVideoId' in item) || !('analysisId' in item)
      || !('title' in item) || !('versionNo' in item) || !('text' in item) || !('truncated' in item)) return fail();
    const { referenceVideoId, analysisId, title, versionNo, text, truncated } = item;
    if (typeof referenceVideoId !== 'number' || !Number.isSafeInteger(referenceVideoId) || referenceVideoId <= 0
      || typeof analysisId !== 'number' || !Number.isSafeInteger(analysisId) || analysisId <= 0
      || typeof versionNo !== 'number' || !Number.isSafeInteger(versionNo) || versionNo <= 0
      || typeof title !== 'string' || typeof text !== 'string' || typeof truncated !== 'boolean' || seen.has(analysisId)) return fail();
    seen.add(analysisId);
    return { referenceVideoId, analysisId, title, versionNo, text: text.trim(), truncated };
  });
  return rows.filter(row => Boolean(row.text));
}

export const creatorApi = {
  list: (keyword?: string, tagId?: number | null) =>
    http.get<Creator[]>(`/api/v1/creators?${keyword ? `keyword=${encodeURIComponent(keyword)}&` : ""}${tagId ? `tagId=${tagId}` : ""}`),
  tags: () => http.get<Tag[]>("/api/v1/creators/tags"),
  preview: (url: string) => http.post<CreatorPreview>("/api/v1/creators/preview", { url }),
  add: (url: string, tags: string[], initialPages?: number) => http.post<CreatorDetail>("/api/v1/creators", { url, tags, initialPages }),
  get: (id: number) => http.get<CreatorDetail>(`/api/v1/creators/${id}`),
  updateTags: (id: number, tags: string[], category: string | null) => http.put<CreatorDetail>(`/api/v1/creators/${id}/tags`, { tags, category }),
  sync: (id: number, pages?: number, resume = true) => http.post<SyncJob>(`/api/v1/creators/${id}/sync`, { pages, resume }),
  remove: (id: number) => http.del<null>(`/api/v1/creators/${id}`),
  connection: () => http.get<ConnectionStatus>("/api/v1/source-connection"),
  revokeConnection: () => http.del<ConnectionStatus>("/api/v1/source-connection"),
  rules: (id: number) => http.get<RuleView[]>(`/api/v1/creators/${id}/rules`),
  analyses: (id: number) => http.get<AnalysisRow[]>(`/api/v1/creators/${id}/analyses`),
  transcripts: (id: number, signal?: AbortSignal) => http.get<unknown>(`/api/v1/creators/${id}/transcripts`, signal).then(parseCreatorTranscripts),
  distill: (id: number, seriesName: string, analysisIds: number[], idempotencyKey: string, maxPoints?: number, modelId?: number) =>
    http.post<TaskRow>(`/api/v1/creators/${id}/rules/distill`, { seriesName, analysisIds, idempotencyKey, maxPoints, modelId }),
};

export const sourceAccountApi = {
  list: () => http.get<SourceAccountPool>("/api/v1/source-accounts"),
  create: (label: string) => http.post<SourceAccount>("/api/v1/source-accounts", { label }),
  edit: (id: number, label: string, enabled: boolean) => http.put<SourceAccount>(`/api/v1/source-accounts/${id}`, { label, enabled }),
  policy: (strategy: SourceAccountPolicy["strategy"], preferredAccountId: number | null) =>
    http.put<SourceAccountPolicy>("/api/v1/source-accounts/policy", { strategy, preferredAccountId }),
  check: (id: number) => http.post<SourceAccount>(`/api/v1/source-accounts/${id}/check`),
  remove: (id: number) => http.del<null>(`/api/v1/source-accounts/${id}`),
};

export const referenceApi = {
  list: (q: { creatorId?: number | null; analysisStatus?: string; seriesName?: string; keyword?: string; titleKeyword?: string; sort?: string; page?: number; pageSize?: number }) => {
    const params = new URLSearchParams();
    Object.entries(q).forEach(([k, v]) => { if (v !== undefined && v !== null && v !== "") params.set(k, String(v)); });
    return http.get<PageResult<ReferenceVideo>>(`/api/v1/references?${params.toString()}`);
  },
  add: (url: string) => http.post<ReferenceVideo>("/api/v1/references", { url }),
  get: (id: number) => http.get<ReferenceVideo>(`/api/v1/references/${id}`),
  fetchMedia: (id: number) => request<ReferenceVideo>(`/api/v1/references/${id}/media`, { method: "POST", body: {}, timeoutMs: 240_000 }),
  playback: (id: number, refresh = false, signal?: AbortSignal) => request<ReferencePlayback>(`/api/v1/references/${id}/playback?refresh=${refresh}`, { method: "POST", body: {}, signal, timeoutMs: 45_000 }),
  classify: (id: number, contentType: string | null, seriesName: string | null) =>
    http.put<ReferenceVideo>(`/api/v1/references/${id}/classification`, { contentType, seriesName }),
  comments: (id: number, parentId: string | null, creatorOnly: boolean, sort: string, page = 1) =>
    http.get<CommentList>(`/api/v1/references/${id}/comments?creatorOnly=${creatorOnly}&sort=${sort}&page=${page}&pageSize=50${parentId ? `&parentId=${parentId}` : ""}`),
  fetchComments: (id: number, parentId: string | null, refresh = false) =>
    http.post<CommentList>(`/api/v1/references/${id}/comments/fetch?refresh=${refresh}${parentId ? `&parentId=${parentId}` : ""}`),
  analyses: (id: number) => http.get<{ versions: AnalysisRow[]; latestTask: TaskRow | null }>(`/api/v1/references/${id}/analyses`),
  startAnalysis: (id: number, idempotencyKey: string, maxPoints?: number, modelId?: number) =>
    request<TaskRow>(`/api/v1/references/${id}/analysis`, { method: "POST", body: { idempotencyKey, maxPoints, modelId }, timeoutMs: 15_000 }),
  rules: (id: number) => http.get<RuleView[]>(`/api/v1/references/${id}/rules`),
  distill: (id: number, seriesName: string, analysisIds: number[], idempotencyKey: string, maxPoints?: number, modelId?: number) =>
    request<TaskRow>(`/api/v1/references/${id}/rules/distill`, { method: "POST",
      body: { seriesName, analysisIds, idempotencyKey, maxPoints, modelId }, timeoutMs: 15_000 }),
  analysis: (id: number) => http.get<{ row: AnalysisRow; report: AnalysisReport }>(`/api/v1/analyses/${id}`),
  deleteAnalysis: (id: number) => http.del<null>(`/api/v1/analyses/${id}`),
  deleteAnalyses: (videoId: number) => http.del<null>(`/api/v1/references/${videoId}/analyses`),
  editAnalysis: (id: number, contentType: string | null, summary: string, report: AnalysisReport) =>
    http.put<{ row: AnalysisRow; report: AnalysisReport }>(`/api/v1/analyses/${id}`, { contentType, summary, report }),
  task: (id: number, signal?: AbortSignal) => http.get<TaskRow>(`/api/v1/tasks/${id}`, signal),
  frames: (id: number, at: number[], signal?: AbortSignal) =>
    http.get<{ atMs: number; url: string }[]>(`/api/v1/references/${id}/frames?${at.map((t) => `at=${t.toFixed(3)}`).join("&")}`, signal),
};

export const ruleApi = {
  all: () => http.get<RuleView[]>("/api/v1/rules"),
  version: (id: number) => http.get<{ version: RuleVersion; body: RuleBody; sampleAnalysisIds: number[] }>(`/api/v1/rule-versions/${id}`),
  edit: (ruleId: number, body: RuleBody, analysisIds: number[]) =>
    http.post<RuleVersion>(`/api/v1/rules/${ruleId}/versions`, { body, analysisIds }),
  rename: (id: number, name: string) => request<RuleView>(`/api/v1/rules/${id}/name`, { method: "PATCH", body: { name } }),
  adopt: (id: number) => http.post<RuleVersion>(`/api/v1/rule-versions/${id}/adopt`),
  /** 版本对应的 SKILL.md（与创作对话加载的规则 Skill 同一份文本）。 */
  skill: (id: number) => http.get<RuleSkill>(`/api/v1/rule-versions/${id}/skill`),
};

export const assetApi = {
  list: (type: AssetType | null, keyword = "", page = 1, pageSize = 30) =>
    http.get<PageResult<Asset>>(`/api/v1/assets?page=${page}&pageSize=${pageSize}${type ? `&type=${type}` : ""}${keyword ? `&keyword=${encodeURIComponent(keyword)}` : ""}`),
  spec: () => http.get<{ usage: MembershipView["usage"]; plan: MembershipView["plan"]; imageFormats: string[]; videoFormats: string[]; audioFormats: string[] }>("/api/v1/assets/spec"),
  upload: (type: AssetType, file: File, name?: string) => {
    const form = new FormData();
    form.append("file", file);
    if (name) form.append("name", name);
    return http.upload<AssetDetail>(`/api/v1/assets/upload?type=${type}`, form);
  },
  createText: (name: string, content: string) => http.post<AssetDetail>("/api/v1/assets/text", { name, content }),
  get: (id: number) => http.get<AssetDetail>(`/api/v1/assets/${id}`),
  update: (id: number, name: string, description: string | null, textContent: string | null) =>
    http.put<AssetDetail>(`/api/v1/assets/${id}`, { name, description, textContent }),
  remove: (id: number) => http.del<null>(`/api/v1/assets/${id}`),
  profiles: (type?: "PERSON" | "PRODUCT") => http.get<ProfileView[]>(`/api/v1/assets/profiles${type ? `?type=${type}` : ""}`),
  profile: (id: number) => http.get<ProfileView>(`/api/v1/assets/profiles/${id}`),
  saveProfile: (id: number | null, body: { profileType: "PERSON" | "PRODUCT"; name: string; description: string | null; factsText: string | null; items: { assetId: number; angleLabel: string | null }[] }) =>
    id ? http.put<ProfileView>(`/api/v1/assets/profiles/${id}`, body) : http.post<ProfileView>("/api/v1/assets/profiles", body),
  removeProfile: (id: number) => http.del<null>(`/api/v1/assets/profiles/${id}`),
};

export const workApi = {
  candidates: (q: { group?: string | null; type?: string; keyword?: string; page?: number; pageSize?: number }) => {
    const p = new URLSearchParams({ page: String(q.page ?? 1), pageSize: String(q.pageSize ?? 6) });
    if (q.group) p.set("group", q.group);
    if (q.type) p.set("type", q.type);
    if (q.keyword?.trim()) p.set("keyword", q.keyword.trim());
    return http.get<PageResult<PendingWorkCandidate>>(`/api/v1/works/candidates?${p.toString()}`);
  },
  groups: () => http.get<WorkGroup[]>("/api/v1/works/groups"),
  list: (q: { group?: string | null; type?: string | null; recovery?: boolean; keyword?: string; retention?: string; sort?: string; page?: number; pageSize?: number }) => {
    const p = new URLSearchParams({ page: String(q.page ?? 1), pageSize: String(q.pageSize ?? 20), recovery: String(q.recovery ?? false), retention: q.retention ?? "ALL", sort: q.sort ?? "SAVED" });
    if (q.group) p.set("group", q.group);
    if (q.type) p.set("type", q.type);
    if (q.keyword?.trim()) p.set("keyword", q.keyword.trim());
    return http.get<PageResult<Work>>(`/api/v1/works?${p.toString()}`);
  },
  get: (id: number) => http.get<{ work: Work; events: WorkEvent[] }>(`/api/v1/works/${id}`),
  download: (id: number) => http.post<{ url: string | null }>(`/api/v1/works/${id}/download`),
  extend: (id: number) => http.post<Work>(`/api/v1/works/${id}/extend`),
  move: (id: number) => http.post<{ id: number }>(`/api/v1/works/${id}/move-to-assets`),
  remove: (id: number) => http.del<null>(`/api/v1/works/${id}`),
};

export const workbenchApi = {
  importHistory: (id: number, signal?: AbortSignal) => http.get<ProjectImportHistory | null>(`/api/v1/projects/${id}/import-history`, signal),
  projects: (workspace?: "WORKBENCH" | "STUDIO") => http.get<Project[]>(workspace ? `/api/v1/projects?workspace=${workspace}` : "/api/v1/projects"),
  manageProjects: (keyword: string, archived: boolean, page: number, pageSize: number, signal?: AbortSignal) => {
    const query = new URLSearchParams({ keyword, archived: String(archived), page: String(page), pageSize: String(pageSize) });
    return http.get<PageResult<Project>>(`/api/v1/projects/manage?${query}`, signal);
  },
  renameProject: (id: number, title: string) => http.put<Project>(`/api/v1/projects/${id}/title`, { title }),
  archived: (page: number, pageSize: number, signal?: AbortSignal) =>
    http.get<PageResult<ArchivedChat>>(`/api/v1/projects/archived?page=${page}&pageSize=${pageSize}`, signal),
  archive: (id: number, archived: boolean) =>
    http.put<ChatArchiveResult>(`/api/v1/projects/${id}/archive`, { archived }),
  fork: (id: number, idempotencyKey: string) => http.post<Project>(`/api/v1/projects/${id}/fork`, { idempotencyKey }),
  create: (setup: { creatorId: number | null; mode: string; replaceMode?: string; title?: string; referenceVideoId?: number | null; ruleVersionId?: number | null; workspace?: "WORKBENCH" | "STUDIO" }) =>
    http.post<ProjectDetail>("/api/v1/projects", setup),
  get: (id: number, signal?: AbortSignal) => http.get<ProjectDetail>(`/api/v1/projects/${id}`, signal),
  setup: (id: number, setup: { creatorId: number | null; mode: string; replaceMode: string; title: string; referenceVideoId: number | null; ruleVersionId: number | null }) =>
    http.put<ProjectDetail>(`/api/v1/projects/${id}/setup`, setup),
  draft: (id: number, draft: string) => http.put<null>(`/api/v1/projects/${id}/draft`, { draft }),
  select: (id: number, itemType: string, itemId: number, selected: boolean) =>
    http.post<Selection[]>(`/api/v1/projects/${id}/selections`, { itemType, itemId, selected }),
  remove: (id: number) => http.del<null>(`/api/v1/projects/${id}`),
  messages: (id: number, signal?: AbortSignal) => http.get<MessageView[]>(`/api/v1/projects/${id}/messages`, signal),
  mediaMessages: (id: number, signal?: AbortSignal) => http.get<MessageView[]>(`/api/v1/projects/${id}/messages?studio=true&workshop=media`, signal),
  studioMessages: (id: number, signal?: AbortSignal) => http.get<MessageView[]>(`/api/v1/projects/${id}/messages?studio=true`, signal),
  stream: (id: number, signal: AbortSignal) => openEventStream(`/api/v1/projects/${id}/messages/stream`, signal),
  send: (id: number, body: { text: string; clientMessageId: string; textModelId: number | null; reasoningEffort: string | null; maxPoints: number; intent?: "CANVAS_PLAN" | "QUICK_PLAN"; candidateId?: number | null; references?: import("@/types/creative").ChatReference[]; audioIntent?: "ARRANGE" | "TRANSCRIBE"; audioAssetIds?: number[]; attachmentAssetIds?: number[] }) =>
    http.post<MessageView[]>(`/api/v1/projects/${id}/messages`, body),
  outline: (id: number, signal?: AbortSignal) => http.get<import("@/types/content").QuickOutline>(`/api/v1/outlines/${id}`, signal),
  prepareOutlineVideo: (id: number, body: { clientMessageId: string; textModelId: number | null; reasoningEffort: string | null; maxPoints: number }) =>
    http.post<import("@/types/content").QuickOutline>(`/api/v1/outlines/${id}/prepare-video`, body),
  context: (id: number, signal?: AbortSignal) => http.get<ContextEstimate>(`/api/v1/projects/${id}/context`, signal),
  plan: (id: number, signal?: AbortSignal) => http.get<PlanDetail>(`/api/v1/plans/${id}`, signal),
  editPlan: (id: number, draft: unknown) => http.put<PlanDetail>(`/api/v1/plans/${id}`, draft),
  quote: (id: number, stage: GenerationStage = "IMAGES", signal?: AbortSignal) => http.get<Quote>(`/api/v1/plans/${id}/quote?stage=${stage}`, signal),
  generationResumeQuote: (taskId: number, signal?: AbortSignal) => http.get<Quote>(`/api/v1/tasks/${taskId}/generation-resume-quote`, signal),
  automaticRepair: (taskId: number, signal?: AbortSignal) => http.get<import("@/types/content").AutomaticRepairStatus>(`/api/v1/tasks/${taskId}/automatic-repair`, signal),
  startAutomaticRepair: (taskId: number, expectedMaxMicro: string) => http.post<import("@/types/content").AutomaticRepairStatus>(`/api/v1/tasks/${taskId}/automatic-repair`, { expectedMaxMicro }),
  generationResume: (taskId: number, idempotencyKey: string, expectedTotalMicro: string, expectedReview?: VideoReviewQuote | null) => http.post<TaskView>(`/api/v1/tasks/${taskId}/generation-resume`, { idempotencyKey, expectedTotalMicro: Number(expectedTotalMicro), expectedReview }),
  acceptVideoReview: (taskId: number, stepId: number) => http.post<TaskView>(`/api/v1/tasks/${taskId}/quality/${stepId}/accept`),
  recoverTaskResults: (taskId: number) => request<import("@/types/content").TaskResultRecovery>(`/api/v1/tasks/${taskId}/recover-results`, { method: "POST", timeoutMs: 600_000 }),
  confirm: (id: number, idempotencyKey: string, expectedTotalMicro: string, stage: GenerationStage = "IMAGES", imageSelections: ImageSelection[] = [], models: { imageModelId?: number; videoModelId?: number; speechModelId?: number; expectedReview?: VideoReviewQuote | null } = {}) =>
    http.post<TaskRow>(`/api/v1/plans/${id}/confirm`, { idempotencyKey, expectedTotalMicro: Number(expectedTotalMicro), stage, imageSelections, ...models }),
  shotQuote: (shotId: number, stage: GenerationStage = "IMAGES", signal?: AbortSignal) => http.get<Quote>(`/api/v1/shots/${shotId}/quote?stage=${stage}`, signal),
  redo: (shotId: number, idempotencyKey: string, expectedTotalMicro: string, stage: GenerationStage = "IMAGES", imageSelections: ImageSelection[] = [], models: { imageModelId?: number; videoModelId?: number; speechModelId?: number; expectedReview?: VideoReviewQuote | null } = {}) =>
    http.post<TaskRow>(`/api/v1/shots/${shotId}/redo`, { idempotencyKey, expectedTotalMicro: Number(expectedTotalMicro), stage, imageSelections, ...models }),
  discard: (candidateId: number) => http.post<CandidateView>(`/api/v1/candidates/${candidateId}/discard`),
  restore: (candidateId: number) => http.post<CandidateView>(`/api/v1/candidates/${candidateId}/restore`),
  selectImage: (candidateId: number, selected: boolean) => http.post<null>(`/api/v1/candidates/${candidateId}/select-image`, { selected }),
  imageEditContext: (candidateId: number, signal?: AbortSignal) => http.get<{ candidateId: number; planVersionId: number; shotId: number; prompt: string }>(`/api/v1/candidates/${candidateId}/image-edit`, signal),
  imageQuote: (candidateId: number, prompt: string, referenceAssetIds: number[] = []) => http.post<Quote>(`/api/v1/candidates/${candidateId}/image-quote`, { prompt, referenceAssetIds }),
  imageRedo: (candidateId: number, prompt: string, idempotencyKey: string, expectedTotalMicro: string, imageModelId?: number, referenceAssetIds: number[] = []) => http.post<TaskRow>(`/api/v1/candidates/${candidateId}/image-redo`, { prompt, idempotencyKey, expectedTotalMicro: Number(expectedTotalMicro), imageModelId, referenceAssetIds }),
  selectCandidate: (candidateId: number, selected: boolean) => http.post<null>(`/api/v1/candidates/${candidateId}/select`, { selected }),
  saveCandidate: (candidateId: number) => http.post<Work>(`/api/v1/candidates/${candidateId}/save`),
  saveScript: (planId: number) => http.post<Work>(`/api/v1/plans/${planId}/save-script`),
  compose: (id: number, idempotencyKey: string) => http.post<TaskRow>(`/api/v1/projects/${id}/compose`, { idempotencyKey }),
  cancelTask: (taskId: number) => http.post<boolean>(`/api/v1/tasks/${taskId}/cancel`),
  repeatConfig: (id: number) => http.get<RepeatConfig | null>(`/api/v1/projects/${id}/repeat-config`),
  saveRepeatConfig: (id: number, body: { enabled: boolean; planVersionId: number | null; imageModelId: number | null; videoModelId: number | null; maxPoints: number; pauseOnMissingAsset: boolean; pauseOnCapabilityChange: boolean }) =>
    http.put<RepeatConfig>(`/api/v1/projects/${id}/repeat-config`, body),
};

/** 元素画布：拆解元素与替换选择。只保存选择，不调用模型、不扣积分。 */
export const canvasApi = {
  open: (referenceId: number) => http.post<{ projectId: number }>(`/api/v1/references/${referenceId}/canvas`),
  get: (projectId: number) => http.get<CanvasView>(`/api/v1/projects/${projectId}/canvas`),
  saveElements: (projectId: number, body: { expectedRevision: string; elements: import("@/types/content").CanvasElementDraft[] }) =>
    http.put<CanvasView>(`/api/v1/projects/${projectId}/canvas/elements`, body),
  bind: (projectId: number, elementId: string, body: { action: ElementAction; assetId?: number | null; profileId?: number | null; text?: string | null; expectedRevision?: string }) =>
    http.put<CanvasView>(`/api/v1/projects/${projectId}/canvas/elements/${encodeURIComponent(elementId)}`, body),
  reset: (projectId: number, elementId: string) =>
    http.del<CanvasView>(`/api/v1/projects/${projectId}/canvas/elements/${encodeURIComponent(elementId)}`),
};
