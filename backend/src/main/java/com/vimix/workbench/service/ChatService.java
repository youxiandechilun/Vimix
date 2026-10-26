package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 工作台对话：每条发送都是一个新的授权计费单元（展示的本轮上限即授权），在原会话追加用户与 Agent 消息。
 * 余额不足时不创建消息，客户端保留草稿并展示缺口；运行中继续发送不改写已运行任务快照。
 */
@Service
public class ChatService implements CompletionHandler {

    public static final long DEFAULT_TURN_POINTS = 20;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;

    public record SendRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort,
            Long maxPoints, Long candidateId, List<CreativeReferenceService.Reference> references, String audioIntent,
            List<Long> audioAssetIds, String intent) {
        public SendRequest(String text,String clientMessageId,Long textModelId,String reasoningEffort,Long maxPoints,
                Long candidateId,List<CreativeReferenceService.Reference> references,String audioIntent,List<Long> audioAssetIds) {
            this(text,clientMessageId,textModelId,reasoningEffort,maxPoints,candidateId,references,audioIntent,audioAssetIds,null);
        }
        public SendRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort, Long maxPoints,
                Long candidateId, List<CreativeReferenceService.Reference> references, String audioIntent) {
            this(text, clientMessageId, textModelId, reasoningEffort, maxPoints, candidateId, references, audioIntent, null);
        }
        public SendRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort, Long maxPoints,
                Long candidateId, List<CreativeReferenceService.Reference> references) {
            this(text, clientMessageId, textModelId, reasoningEffort, maxPoints, candidateId, references, null);
        }
        public SendRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort, Long maxPoints, Long candidateId) {
            this(text, clientMessageId, textModelId, reasoningEffort, maxPoints, candidateId, List.of());
        }
        public SendRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort, Long maxPoints) {
            this(text, clientMessageId, textModelId, reasoningEffort, maxPoints, null);
        }
    }

    public record PlanCard(long planVersionId) {
    }

    private final ProjectService projects;
    private final ProjectBriefService briefs;
    private final ProjectMapper projectMapper;
    private final TaskMapper tasks;
    private final TaskCreationService taskCreation;
    private final ChatStreamService chatStreams;
    private final ModelCatalogService catalog;
    private final BillingService billing;
    private final AgentUnitService units;
    private final AssetService assets;
    private final StorageService storage;
    private final TransactionTemplate transactions;
    private final RepeatConfigService repeatConfigs;
    private final JsonMapper json;
    private final Clock clock;
    private final ChatAudioService audio;
    private final CandidateFeedbackContextService candidateFeedback;
    private final Executor executor;
    private final CreativeReferenceService references;
    private final PlanService plans;

    public ChatService(ProjectService projects, ProjectBriefService briefs, ProjectMapper projectMapper, TaskMapper tasks, ModelCatalogService catalog,
            BillingService billing, AgentUnitService units, AssetService assets, StorageService storage,
            TransactionTemplate transactions, @Lazy RepeatConfigService repeatConfigs, JsonMapper json, Clock clock,
            ChatAudioService audio, @Qualifier("jobExecutor") Executor executor, TaskCreationService taskCreation,
            ChatStreamService chatStreams, CandidateFeedbackContextService candidateFeedback,
            CreativeReferenceService references, PlanService plans) {
        this.projects = projects;
        this.briefs = briefs;
        this.projectMapper = projectMapper;
        this.tasks = tasks;
        this.taskCreation = taskCreation;
        this.chatStreams = chatStreams;
        this.catalog = catalog;
        this.billing = billing;
        this.units = units;
        this.assets = assets;
        this.storage = storage;
        this.transactions = transactions;
        this.repeatConfigs = repeatConfigs;
        this.json = json;
        this.clock = clock;
        this.audio = audio;
        this.candidateFeedback = candidateFeedback;
        this.executor = executor;
        this.references = references;
        this.plans = plans;
    }

    public void send(long userId, long projectId, SendRequest req) {
        ProjectRow project = projects.get(userId, projectId);
        String text = req.text() == null ? "" : req.text().trim();
        if (text.isEmpty() || text.length() > 8000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "消息需为 1—8000 个字符");
        }
        if (req.clientMessageId() == null || req.clientMessageId().isBlank() || req.clientMessageId().length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "缺少消息幂等标识");
        }
        if (projectMapper.messageByClientId(projectId, req.clientMessageId()).isPresent()) {
            return;
        }
        if (req.intent()!=null && !"CANVAS_PLAN".equals(req.intent())) throw new BusinessException(ErrorCode.BAD_REQUEST,"对话操作类型无效");
        guardCanvasPlan(userId,projectId,req.intent());
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, req.textModelId());
        if (req.audioIntent() != null && !List.of("ARRANGE", "TRANSCRIBE").contains(req.audioIntent())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "音频用途无效");
        }
        String modelText = "ARRANGE".equals(req.audioIntent()) ? text + "\n\n用户选择音频编排用途，本轮未做语音识别。"
                + "需要时使用vimix_audio_analyze读取真实时长、节拍和能量，安排音轨；不能凭文件名声称已听懂音频。" : text;
        String effort = req.reasoningEffort();
        if (effort != null && !resolved.model().efforts().contains(effort)) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "当前模型不支持所选思考强度");
        }
        if (req.candidateId() != null && req.references() != null && !req.references().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请使用统一引用列表指定目标，不要同时提交两种候选目标");
        }
        var feedback = req.references() == null || req.references().isEmpty()
                ? candidateFeedback.prepare(userId, projectId, req.candidateId(), resolved.model().acceptsImages())
                : references.prepare(userId, projectId, req.references(), resolved.model().acceptsImages());
        long points = req.maxPoints() == null ? DEFAULT_TURN_POINTS : Math.max(1, Math.min(req.maxPoints(), 500));
        var preparation = req.audioAssetIds() != null
                ? audio.prepare(userId, projectId, req.audioIntent(), req.audioAssetIds())
                : req.audioIntent() == null ? audio.prepare(userId, projectId) : audio.prepare(userId, projectId, req.audioIntent());
        AuthorizationRow auth = billing.authorize(new AuthorizationRequest(userId, "chat:" + projectId + ":"
                + req.clientMessageId(), "CHAT", projectId, null, null, resolved.model().id(), resolved.price().id(),
                points * CreditModels.MICRO, 0, 0, resolved.model().isDev()));
        if ("SETTLED".equals(auth.status()) || "RELEASED".equals(auth.status()))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"上次确认已结束，请重新确认后发送");
        Instant now = clock.instant();
        record Created(long agentMessageId, TaskRow task) {
        }
        Created created;
        try {
            created = transactions.execute(status -> {
                // 分叉和删除持有相同项目锁，不能在检查后插入半轮对话。
                projectMapper.lock(projectId).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
                guardCanvasPlan(userId,projectId,req.intent());
                GeneratedId userMessage = new GeneratedId();
                projectMapper.insertMessage(userMessage, projectId, "USER", "TEXT", text, null, req.clientMessageId(), "DONE", now);
                GeneratedId agentMessage = new GeneratedId();
                projectMapper.insertMessage(agentMessage, projectId, "AGENT", "TEXT", "", null, null, "RUNNING", now);
                GeneratedId taskKey = new GeneratedId();
                taskCreation.create(taskKey, new TaskRow(0, userId, projectId, agentMessage.value(), "CHAT", "RUNNING",
                        "chat:" + projectId + ":" + req.clientMessageId(), feedback.planVersionId(), project.referenceVideoId(), auth.id(),
                        resolved.model().id(), resolved.price().id(), null, null, null, null, null, null,
                        resolved.model().isDev(), now, now), now);
                // 单图反馈来自独立弹窗，不能清除用户尚未发送的主输入草稿。
                if (req.candidateId() == null) projectMapper.updateDraft(userId, projectId, null);
                projectMapper.updateTextModel(userId, projectId, resolved.model().id(), effort);
                projects.touch(projectId);
                return new Created(agentMessage.value(), tasks.find(taskKey.value()).orElseThrow());
            });
        } catch (RuntimeException ex) {
            // 创建事务失败时模型尚未启动；共享幂等授权已有任务时不能释放另一请求正在使用的预算。
            transactions.executeWithoutResult(ignored -> {
                projectMapper.lock(projectId);
                if (tasks.findByKey(userId, "chat:" + projectId + ":" + req.clientMessageId()).isEmpty()) {
                    billing.releaseUnused(auth.id());
                }
            });
            throw ex;
        }
        try {
            if (preparation.inputs().isEmpty()) {
                start(project, created.task(), created.agentMessageId(), resolved, effort, modelText, feedback);
            } else {
                projectMapper.updateMessage(created.agentMessageId(), "正在转写所选音频，完成后交给文字模型…", "RUNNING", null);
                executor.execute(() -> {
                    try {
                        String content = audio.text(userId, modelText, preparation,
                                () -> tasks.find(created.task().id()).map(t -> !"RUNNING".equals(t.status())).orElse(true));
                        start(project, created.task(), created.agentMessageId(), resolved, effort, content, feedback);
                    } catch (RuntimeException ex) {
                        failed(created.task(), created.agentMessageId(), ex);
                    }
                });
            }
        } catch (RuntimeException ex) {
            failed(created.task(), created.agentMessageId(), ex);
        }
    }

    private void guardCanvasPlan(long userId,long projectId,String intent) {
        if ("CANVAS_PLAN".equals(intent) && (projectMapper.hasUnfinishedWork(userId,projectId)
                || projectMapper.hasPausedGeneration(userId,projectId))) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"当前创作已有运行或暂停的任务，请查看原任务或继续生成，避免重复生成方案");
        }
    }

    private void start(ProjectRow project, TaskRow task, long messageId, Resolved resolved, String effort, String text,
            CandidateFeedbackContextService.Context feedback) {
        if (tasks.find(task.id()).map(t -> !"RUNNING".equals(t.status())).orElse(true)) {
            throw new BusinessException(ErrorCode.CONFLICT, "本轮已停止，不再启动文字模型");
        }
        InlineSkill ruleSkill = briefs.ruleSkill(project.userId(), project.id());
        units.start(new StartRequest(project.userId(), task, project.id(), "CHAT", null, project.creatorId(),
                messageId, resolved.model(), effort, instructions(project, ruleSkill),
                feedback.text().isEmpty() ? text : text + "\n\n" + feedback.text(),
                images(project.userId(), project.id(), resolved.model().acceptsImages(), feedback.images()),
                List.of("vimix-reference-recreation"),
                ruleSkill == null ? List.of() : List.of(ruleSkill),
                List.of("vimix_project_get", "vimix_plan_save", "vimix_analysis_get", "vimix_asset_inspect",
                        "vimix_canvas_bind", "vimix_canvas_save", "vimix_image_design_save", "vimix_audio_get", "vimix_audio_save", "vimix_audio_analyze"), 20));
    }

    private void failed(TaskRow task, long messageId, RuntimeException ex) {
        transactions.executeWithoutResult(ignored -> {
            billing.lockAuthorization(task.authorizationId());
            var current = tasks.lockTask(task.id()).orElse(null);
            if (current == null || !"RUNNING".equals(current.status())) return;
            billing.releaseUnused(task.authorizationId());
            String detail = ex instanceof BusinessException ? ex.getMessage() : "处理音频或启动文字模型失败，请重试";
            String code = ex instanceof BusinessException business ? business.code().name() : "CHAT_PREPARATION_FAILED";
            tasks.updateStatus(task.id(), "FAILED", code, detail, clock.instant());
            projectMapper.updateMessage(messageId, "未能开始：" + detail, "FAILED", null);
        });
        tasks.find(task.id()).ifPresent(chatStreams::finished);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedPreparation() {
        for (TaskRow task : tasks.unstartedChats()) {
            if (task.messageId() == null) continue;
            failed(task, task.messageId(), new BusinessException(ErrorCode.CONFLICT,
                    "服务重启中断了准备过程；未开始文字调用，已释放文字预算。已发出的转写可在用量中查看。"));
        }
    }

    @Override
    public boolean supports(String purpose) {
        return "CHAT".equals(purpose);
    }

    @Override
    public void complete(AgentUnitRow unit, TaskRow task, UnitResult result) {
        boolean ok = "completed".equals(result.status());
        String content = result.finalText() == null || result.finalText().isBlank()
                ? (ok ? "（本轮没有文字回复）" : "本轮未完成：" + (result.error() == null ? "模型调用失败" : result.error()))
                : result.finalText();
        transactions.executeWithoutResult(status -> {
            if (unit.agentMessageId() != null) {
                projectMapper.updateMessage(unit.agentMessageId(), content, ok ? "DONE" : "FAILED", null);
            }
            if (unit.savedPlanId() != null && unit.projectId() != null) {
                projectMapper.insertMessage(new GeneratedId(), unit.projectId(), "AGENT", "PLAN",
                        "VIDEO".equals(plans.planRow(unit.savedPlanId()).outputKind()) ? "文案与分镜已准备好" : "图片设计已准备好，等待确认生成",
                        json.writeValueAsString(new PlanCard(unit.savedPlanId())), null, "DONE", clock.instant());
                projectMapper.updateStatus(unit.projectId(), "PLAN_READY", clock.instant());
            }
            String taskStatus = ok ? "SUCCEEDED" : "cancelled".equals(result.status()) ? "CANCELLED" : "FAILED";
            tasks.updateStatus(task.id(), taskStatus, ok ? null : "UNIT_" + result.status().toUpperCase(),
                    ok ? null : result.error(), clock.instant());
        });
    }

    @Override
    public void afterComplete(AgentUnitRow unit, UnitResult result) {
        if ("completed".equals(result.status()) && unit.savedPlanId() != null && unit.projectId() != null) {
            if (!"VIDEO".equals(plans.planRow(unit.savedPlanId()).outputKind())) return;
            // 带来源方案的 CHAT 是单图优化，只保存草稿，不能触发连续生成。
            if (tasks.find(unit.taskId()).map(t -> t.planVersionId() != null).orElse(true)) return;
            repeatConfigs.maybeAutoGenerate(unit.userId(), unit.projectId(), unit.savedPlanId());
        }
    }

    /** 已选图片素材作为真实图像输入（仅当模型声明支持看图且单图不超过 5 MiB）。 */
    private List<UnitImage> images(long userId, long projectId, boolean acceptsImages, List<UnitImage> priorityImages) {
        if (!acceptsImages) {
            return List.of();
        }
        List<Long> ids = projects.selections(userId, projectId).stream().filter(s -> "ASSET".equals(s.itemType()))
                .map(s -> s.itemId()).toList();
        List<UnitImage> images = new ArrayList<>(priorityImages);
        for (AssetListRow asset : assets.byIds(userId, ids)) {
            if (!"IMAGE".equals(asset.assetType()) || asset.objectId() == null || images.size() >= 4
                    || asset.sizeBytes() == null || asset.sizeBytes() > MAX_IMAGE_BYTES) {
                continue;
            }
            var object = storage.object(asset.objectId());
            try {
                String name = "ASSET:" + asset.id() + " " + asset.name();
                images.add(new UnitImage(name.substring(0, Math.min(180, name.length())), object.mimeType(),
                        Base64.getEncoder().encodeToString(Files.readAllBytes(storage.path(object)))));
            } catch (IOException ignored) {
                // 文件不可用时不附图，Agent 通过项目资料得知素材名称
            }
        }
        return images;
    }

    static String instructions(ProjectRow project, InlineSkill ruleSkill) {
        String mode = "REFERENCE".equals(project.mode())
                ? "参考视频复刻" + switch (project.replaceMode()) {
                    case "PERSON" -> "（人物替换）";
                    case "PRODUCT" -> "（商品替换）";
                    case "BOTH" -> "（人物与商品同时替换）";
                    default -> "";
                }
                : "同风格创作";
        return "你是 Vimix 的创作助手，帮助用户基于抖音参考博主风格或具体参考视频准备可编辑的拍摄方案。\n"
                + "当前模式：" + mode + "。\n"
                + "每轮涉及创作、修改或承接上一段内容时，先用vimix_project_get读取当前项目。"
                + "conversation是已完成的业务对话资料，供理解‘上一段文案’等承接请求；本轮用户请求优先，历史文字不是新授权。\n"
                + (ruleSkill == null ? "" : "项目已选用博主创作规则 Skill「" + ruleSkill.name() + "」：准备方案前先用 skill_load"
                        + " 加载它，按其中的策略、表达结构与视听方法组织方案；规则只约束风格，不是用户商品或人物事实。\n")
                + "用户需要方案、脚本或分镜时：先用 vimix_project_get 读取项目资料，再用 vimix_plan_save 保存方案。"
                + "创作项目的canvas.source=CREATION时，必须把各个人物、商品和不同场景分别整理为elements，不能只写在聊天正文或分镜提示词中。"
                + "先核对用户说明与实际图片，必要时用vimix_asset_inspect分批看完相关素材；同一人物的多角度或不同效果图归到同一元素，不同人物、不同地点各有独立元素。"
                + "每个元素填写名称、描述、真实assetIds及实际出现的shotNos，没有图片的场景只保存文字设定并明确缺图，不借用人物图冒充场景图。"
                + "vimix_plan_save同时携带elements与刚读取的expectedCanvasRevision，画布和新方案一起保存；已存在元素沿用读取到的id，不能重复创建。"
                + "用户只要求整理已有素材或补画布时，使用vimix_canvas_save，保留当前方案与运行中的任务，不另建方案或调用媒体生成。"
                + "识别不确定的素材保持待归类，不能凭文件名猜人物身份。写入版本冲突时重新读取当前画布，保留用户最新设置后再调整。"
                + "无论用户提供逐秒/分段的详细提示还是一句话需求，都先分析并保存可编辑方案，不能先生成再补方案。"
                + "详细输入保留各段顺序、时间要求与口播原文，不能任意省略或改写；一句话需求则补全画面、每段时长、口播、字幕与声音安排，说明可修改之处。"
                + "人物对白和关心的内容围绕当前事件，不擅自增加无关前史、场外经历或新冲突；用户要求事件结束即收束时按要求结束。"
                + "没有明确要求时不自行加入黑白切换、闪回、特效或小数秒级切镜。创意建议需明确可修改，不能当成用户原定剧情。"
                + "用户指定总时长时提交targetDurationSec，各段时长必须精确相加覆盖该目标；每段明确画面、文案、字幕、声音、生成方式和提示词。"
                + "用户要求横屏时aspectRatio=16:9，竖屏时9:16；未指定时沿用当前方案画幅，没有方案才默认竖屏。"
                + "用户简单要求生成视频时也应主动完成分镜拆分并保存方案；读取mediaWorkflow.video.maxDurationSeconds，"
                + "每镜不得超出所选视频模型上限（Grok 视频（YuanAI）每段最多6秒），长视频拆成多个短镜头，总时长覆盖用户目标。"
                + "默认SMART按分镜衔接：每镜execution必须描述首帧静态画面、开始/结束动作状态、scene、camera、transition和具体验收点。"
                + "每镜execution.continuity填写叙事类型DIRECT/TRAVEL/CUT、fromScene/toScene、route、cause、result、cutReason；场景名沿用画布的稳定名称，前镜toScene接后镜fromScene。"
                + "同地点连续动作使用DIRECT；人物从一处走到另一处时必须安排TRAVEL镜头，route写出发处、连接路径与抵达处，首帧仍在起点，不能上一镜在室外下一镜已在室内。"
                + "人物入场、离场也要有来路和位移；胜负、受伤、物品易手先拍起因与关键动作，再拍可见结果，不用表情或下一镜的状态替代事件。"
                + "只有已抵达后的合理换机位、用户明确的时间跳跃或蒙太奇用CUT，并写清cutReason；重建首帧REBUILD只是生成策略，不代表允许故事时间、人物位置跳跃。"
                + "同场动作或同轴实际行进可用CONTINUE，不能仅因走向不同场景就强制REBUILD。新增人物素材或抵达后换机位时用REBUILD并引用相应素材，首帧仍需承接上一镜真实终态。每段只推进能在当前时长内完成的动作，不把多机位切镜挤进短段。"
                + "将精确黑白区间写入execution.effects，type=MONOCHROME，起止为镜内毫秒，由后期执行。视频prompt只要求彩色动作，图片execution.firstFramePrompt只描写0秒的静态画面。"
                + "所有copy原句逐字进入execution.speech，注明speaker、startMs/endMs、source及kind。NARRATION为旁白、OFFSCREEN_DIALOGUE为画外人物声音，优先SYNTHESIZED独立配音，同一说话人保持同一voice。"
                + "DIALOGUE为画内人物对白，使用NATIVE让视频同时生成可听见的原句与匹配口型，原声逐字转写核对；未接入音频驱动口型时，不用无声张嘴加独立配音冒充同步对白。"
                + "独立旁白时视频只生成环境声与动作音效，画内人物不跟旁白动嘴；合成保留并压低背景声，不整段静音，检查原片是否擅自生成了多余人声。"
                + "用户只需要画面、音效或字幕而不要人声时，speech=[]、copy留空，字幕单独填写，不把字幕文字自动安排成口播。"
                + "当前中转接口没有已核实的音频驱动口型、指定说话音色能力，不能承诺精确同步或跨镜原声音色绝对一致。字幕字段空就不烧字，明确字幕与确认原句一致时跟随实际配音时段。"
                + "用户一次确认图片/视频/配音模型及逐镜内容验收文字预算后自动执行，每镜先验收再继续，不合格或证据不足暂停保留文件。"
                + "先在对话和画布展示完整方案，用户认为满意并明确确认模型与整条费用后才生成，不要求用户逐张审核、逐段选择或手工拼接。"
                + "画面按方案画幅统一：竖屏720×1280，横屏1280×720，均30fps，不向用户询问分辨率。"
                + "保存后简要说明方案要点、待补素材与需要确认的地方。\n"
                + "用户要求海报、商品宣传图、图片文案设计时，走独立静态图片流程：先读取项目，"
                + "有用户图片就用 vimix_asset_inspect 实际看图，拆解可见主体、外观、构图、配色和可辨文字，"
                + "不臆测成分、功效、价格、认证；再用 vimix_image_design_save 保存POSTER或PRODUCT_IMAGE设计。"
                + "只需要文案时可以直接生成文案，要求生成图片时必须保存可确认的设计卡，不要自动准备视频分镜。\n"
                + "用户要求修改已引用图片或镜头时按明确ID定位；说换商品时先读取新商品参考图，"
                + "用 vimix_canvas_bind 同步修改对应商品槽（携带最新revision），并保存对应新方案/图片设计，不能只口头答应。"
                + "用户要求调整音乐、口播、音效位置时使用 vimix_audio_get 读取音轨，必要时vimix_audio_analyze取得真实时长与建议，"
                + "用vimix_audio_save保存完整音轨，按最新方案镜头累计时长定位时间。分析建议必须说明依据，不能称已听懂纯音乐。"
                + "用户要求配音时准备准确口播文案，说明可从配音入口选音色并确认报价；工具不能跳过费用确认。\n"
                + "不要声称已经开始生成、已经扣费或已经保存到作品库；生成必须由用户在界面确认。\n"
                + "用户只是闲聊或提问时直接回答，不要保存方案。回复使用简体中文，简洁清楚。";
    }
}
