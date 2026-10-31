# 创作工坊 AI 文字操作

实现代码为 `CreationStudioAiController`、`CreationStudioAiService` 和 `CreationStudioAiResult`。这些接口只生成可编辑的文字建议，不生成图片或视频，不直接改写创作草稿。首次引入迁移为 `035_creation_studio_ai.sql`；当前迁移由统一入口检查，宿主使用 `STUDIO` 单元用途。2026-10-31 已部署 SDK 0.14.1，当前恢复语义见下文，后半部分原日期验收保留原范围。

所有路径位于 `/api/v1/projects/{projectId}/studio/ai`，使用既有账号会话。项目所有权在报价、提交、查询和恢复时检查；模型选择、供应商连接、价格版本、文字预占与 token 实际结算复用原 `ModelCatalogService`、`BillingService`、`AgentUnitService`。

## 核价与提交

`POST /quote` 为免费检查，不创建任务、不授权、不调用模型。它是服务端核价合同，不要求在客户端增加报价或 AI 任务遮罩窗口；设置、进度、历史和结果依页面规范在页内展开。

```json
{
  "operation": "ASSETS",
  "textModelId": 10,
  "reasoningEffort": "high",
  "maxPoints": 30
}
```

`operation` 为 `ASSETS` 或 `STORYBOARD`。必须明确选择文字模型，`maxPoints` 为 1 至 500 的整数；思考强度可以为 null，非空值必须是模型已配置的支持项。

返回 `operation`、`textModelId`、`modelName`、`priceVersionId`、`reasoningEffort`、`maxPoints`、`rateUncachedInput`、`rateOutput`、`rateCacheRead`、`rateCacheWrite` 和 `isDev`。`maxPoints` 是本轮授权上限，不是假定固定费用；按原 SDK 实际 token 用量结算。

`POST /` 在用户确认上面的模型、价格和上限之后提交：

```json
{
  "operation": "ASSETS",
  "expectedRevision": 2,
  "clientRequestId": "b5e57d87-b3f1-4a36-9580-d637412fd621",
  "textModelId": 10,
  "priceVersionId": 20,
  "reasoningEffort": "high",
  "maxPoints": 30
}
```

输入取已保存的指定版本文档。`expectedRevision` 必须大于 0，未保存或版本变化时拒绝。`STORYBOARD` 还要求该文档 `analysedScript === script` 且存在原文 `beats`，以便逐字核对。

`clientRequestId` 为 8 至 64 位字母、数字、下划线或连字符。相同账号、项目、标识、所有请求参数重试返回原任务；复用标识而改参数返回冲突。客户端必须在未知响应时保留原完整请求，先查原任务或最近任务，再用原参数和原标识幂等恢复。创建新标识不是网络重试。同项目存在运行、待取消或结果未知的文字任务时，禁止启动第二个文字任务。

## 查询和结果

`GET /{taskId}` 返回本人项目指定任务；`GET /` 返回项目最近 10 项。两者返回相同 Job 结构：

```ts
interface StudioAiJob {
  taskId: number;
  projectId: number;
  clientRequestId: string;
  operation: "ASSETS" | "STORYBOARD";
  sourceRevision: number;
  sourceScript: string;
  status: "RUNNING" | "CANCEL_REQUESTED" | "SUCCEEDED" | "FAILED" | "CANCELLED" | "UNKNOWN";
  textModelId: number;
  priceVersionId: number;
  isDev: boolean;
  result: StudioAssetResult | StudioStoryboardResult | null;
  errorCode: string | null;
  errorMessage: string | null;
  createdAt: string;
  updatedAt: string;
}
```

结果只在 `SUCCEEDED` 时可应用。原草稿可以继续编辑；完成回调只保存结果快照，绝不覆盖当前版本。前端应用时应核对当前项目、账号和 `sourceScript`，保留现有素材 ID、用户已关联图以及用户修改；冲突时继续使用原保存文档的版本处理。

### 角色、场景和物品

```ts
interface StudioAssetResult {
  assets: Array<{
    kind: "character" | "scene" | "prop";
    name: string;            // 1..100 字
    description: string;     // 1..2000 字，静态主体设定
    sourceText: string;      // 必须逐字出现在原剧本，最多 2000 字
    identityName?: string;   // 关联本次结果中的主角色名
    lookStage?: string;
    voiceDescription?: string;
  }>;
  warnings: string[];
}
```

每类至多 100 项，总计 300 项；相同种类和名称不可重复。主身份必须存在，不能自引用或形成环。返回字段经过白名单归一化，模型不能注入全局 `assetId` 或 `imageUrl`。原文未明确的外观、年龄、服装、音色要求说明未知，由用户补充。识别到素材后，生图仍走独立的图片方案、报价与确认流程。

### 分镜

```ts
interface StudioStoryboardResult {
  shots: Array<{
    title: string;
    scene: string;
    visual: string;
    durationSeconds: number;  // 1..30
    characters: string[];
    startState: string;
    endState: string;
    transition: "rebuild" | "continue";
    sources: Array<{
      beatId: string;
      start: number;
      end: number;
      startSeconds: number;
      endSeconds: number;
    }>;
  }>;
  warnings: string[];
}
```

最多 120 镜。`sources` 按保存文档中 `beats` 的顺序完整覆盖每个原文段落；`start/end` 为 UTF-16 左闭右开偏移，不能截断代理对，不能漏字、重复或换序。每镜时间满足 `0 <= startSeconds < endSeconds <= durationSeconds`，段落时间不能重叠。前端从 source 原文还原对白与动作，不能采用模型重写的自由对白；映射成 `CreationShot` 后继续使用 `validateDialogueCoverage` 验证。视频模型真实时长、参考图和声音能力仍由原媒体报价校验，文字任务不冒充已经生成媒体。

## 批量设定图的免费准备

`POST /api/v1/projects/{projectId}/studio/asset-plans` 接收 `{expectedRevision,title,aspectRatio,items:[{assetKey,prompt,referenceAssetIds}]}`，1 至 100 项、每项提示词最多 4000 字、每项最多 7 张本人图片。`assetKey` 在一批内不能重复；引用去重后保持首次顺序。画幅支持 `1:1`、`9:16`、`16:9`，前端按人物/场景/物品分别组批，人物采用兼容链路的横向三视图。

返回一份 `outputKind=IMAGE` 的原 `PlanDetail`，镜头次序与 items 一致，由前端保留 assetKey 对应关系。此接口只准备 DRAFT，不调用模型、不预占媒体费用。实际生成继续使用原图片报价和确认流程。主身份图片尚未可用的造型变体需要等待主身份完成后另批生成。

## 失败和恢复

开始 SDK 前明确失败或服务重启留下的未启动准备任务会释放未用授权。单元已登记但宿主应答丢失时保留 `UNKNOWN` 和原请求键，继续核实原任务；提交超时不是重新收费的依据。客户端暂时断线保留收据与已读内容，并以最长 30 秒间隔退避查询。取消沿用 `POST /api/v1/tasks/{taskId}/cancel`。

STUDIO 使用 SDK 0.14.1 的有界模型步骤恢复，只重新生成未完成的模型步骤，不执行半截参数，也不重跑此前完成的工具。每个真实请求仍单独授权和计量，失败请求的 unknown 用量继续待核。完整畸形结果、版本冲突、余额和鉴权错误继续明确失败，不能当成临时网络状态隐藏。

用户的“核实原任务”通过 `GET /api/v1/tasks/{taskId}/recovery` 与 `POST /api/v1/tasks/{taskId}/recover` 只重投原回执。终态允许重试时，由原业务页按当前草稿走新授权；旧失联任务结束等待必须先取得宿主持久停止屏障，保留已保存内容和原费用记录。详细状态与安全边界见[任务核实](任务列表与后台分析.md)和[SDK 集成方案](Agent内核SDK集成方案.md)。

模型 JSON 无效、超限、引用无效或原文覆盖失败时以 `STUDIO_RESULT_INVALID` 结束；旧草稿仍保留。已经发生的文字请求按实际用量结算，不宣传“文字模型失败全部免费”。客户端只显示受控错误消息，不回传供应商密钥、连接地址或原始异常。

开发模拟模型增加了对应的有标记结构，仅用于验证接收、计量、恢复和回填，不代表真实模型对剧情的理解或质量。`isDev` 和 `warnings` 必须保留。

## 2026-10-27 首次接口验证记录

- 新后端单元与结果验证 18 项通过；真实随机 MySQL 私库验证 3 项通过，覆盖并发同键只创建一次任务与 SDK 调用、结果版本隔离、跨账号拒绝和任务恢复读取。
- 同轮 `CreationStudioServiceTest` 9 项、`CreationStudioWireFormatTest` 3 项通过；批量准备覆盖1/100边界、超限拒绝、画幅、引用次序、版本与账号隔离。
- 宿主类型与构建检查通过；STUDIO 契约、SDK 原生计量回调及显式开发模拟专项 12 项通过；完整宿主回归 75 项通过、0 跳过（专项包含在完整回归内，不重复相加）。
- 日志：`logs/studio-ai-backend-tests.log`、`logs/studio-ai-host-tests.log`、`logs/studio-ai-host-full-tests.log`、`logs/studio-asset-batch-backend-tests.log`。
- 本轮没有调用真实收费文字或媒体供应商。


## 运行服务的真实 HTTP 免费验收

2026-10-27，迁移 035 已实际应用，后端18080与宿主18090运行后，以本机验收账号创建独立项目11“创作工坊接口验收”。`scripts/studio_workshops_http_check.py` 复用原验收脚本的 `Api` 与 `credentials()`，凭据只在内存中使用。20项检查通过，记录在 `logs/studio-workshops-http-check.json`。

- 保存完整剧本、原文beats、两名角色、一处场景、一件物品的文档，恢复后的有效版本为3。
- ASSETS、STORYBOARD以显式本轮选择的非开发模型 GPT-6.1 Sol（modelId9、priceVersionId4）报价成功，不改变用户默认文字偏好。未启动任何有效AI任务。
- 两项人物三视图准备为同一横向IMAGE DRAFT方案25；IMAGES使用非开发 gpt-image-2.5（modelId10、priceVersionId5）得到2个IMAGE单位，共400000 micro即0.4积分，blockers为空；当前余额缺口0.4积分。未确认或调用媒体供应商。
- 真实存在的他人项目对AI列表、AI任务详情、AI报价、批量设定图准备均返回404；匿名AI读取401，当前项目不存在的AI任务404。只读数据库核对他人项目的存在性，没有读取其内容。
- AI旧文档版本返回VERSION_CONFLICT，非当前价格返回AUTHORIZATION_CHANGED，未识别当前剧本的分镜返回BAD_REQUEST；这些提交拒绝检查额外限定授权上限高于可用余额，防止校验缺陷意外启动收费模型。
- 批量准备对旧版本409，对空批次、101项、重复assetKey、未支持2:1画幅400。
- 新项目business_task、billing_authorization、project_studio_ai均为0；原模型偏好、积分余额与预占未变。旧项目9只有GET读取，前后文档哈希相同。

本次HTTP验证覆盖免费准备、真实配置报价、授权前拒绝与所有权边界。没有以付费模型实跑识别、剧情理解或媒体生成质量，不能将这些检查计作真实模型交付验收。


## 2:1标准角色画幅补充

人物单图入口与批量设定图现在默认2:1；图片方案允许1:1、9:16、16:9、2:1，视频仍只允许9:16/16:9。OpenAI的生成JSON与编辑multipart均会发送size=2048x1024；Ark当前模型2880x1440，旧模型1440x720，不再落入竖屏默认分支。新增适配器实际HTTP捕获、单/批计划保留及图片/视频草稿隔离测试。

迁移无需新增版本，重启后端后再次执行20项免费HTTP验收（独立项目12）：实际2:1 IMAGE DRAFT与IMAGES报价成功，未启动AI或媒体生成。最新证据覆盖同路径JSON，当前合法2:1已不再属于“拒绝比例”，非法比例检查改为4:3；前述16:9阶段记录为本轮早期结果。
