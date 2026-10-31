package com.vimix.agent.service;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.model.AgentModels.UnitRequest;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.model.AgentModels.UnitRoute;
import com.vimix.common.auth.Tokens;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.model.SdkBillingModels.UnitRouteRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.ChatProgressText;
import com.vimix.workbench.service.ChatStreamService;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 业务任务与 SDK 有界单元的映射：启动、进度、终态结果（结算、发布）。
 * SDK 逐请求计量由 BillingProvider 提交；结果确认成功后宿主才能回收目录。
 */
@Service
public class AgentUnitService {

    private static final Logger log = LoggerFactory.getLogger(AgentUnitService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Resolved transport identity only. Inline credentials never enter persistence or messages.
     * Legacy environment values are resolved by the host, so only their configured name is provable here. */
    public record TextRouteProof(String baseUrl,String apiKeyEnv,Long connectionId,String inlineKeySha256) {
        public Map<String,Object> snapshot() {
            var value=new LinkedHashMap<String,Object>();value.put("version",1);value.put("baseUrl",baseUrl);
            value.put("apiKeyEnv",apiKeyEnv);value.put("connectionId",connectionId);value.put("inlineKeySha256",inlineKeySha256);
            return java.util.Collections.unmodifiableMap(value);
        }
        public static TextRouteProof retained(Object value) {
            if(!(value instanceof Map<?,?> map)||!(map.get("version") instanceof Number version)||version.doubleValue()!=1
                    ||!(map.get("baseUrl") instanceof String url)||url.isBlank()
                    ||map.get("apiKeyEnv")!=null&&!(map.get("apiKeyEnv") instanceof String)
                    ||map.get("inlineKeySha256")!=null&&(!(map.get("inlineKeySha256") instanceof String hash)||!hash.matches("[0-9a-f]{64}"))
                    ||map.get("connectionId")!=null&&(!(map.get("connectionId") instanceof Number id)||!Double.isFinite(id.doubleValue())||id.doubleValue()!=id.longValue()||id.longValue()<1))
                throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"首轮缺少可验证的服务连接记录，原结果可查看，不能扩展第二轮");
            return new TextRouteProof(url,(String)map.get("apiKeyEnv"),map.get("connectionId")==null?null:((Number)map.get("connectionId")).longValue(),(String)map.get("inlineKeySha256"));
        }
    }

    /** 一次单元启动所需的业务上下文；实际模型与价格已固定在任务授权中。 */
    public record StartRequest(long userId, TaskRow task, Long projectId, String purpose, Long referenceVideoId,
            Long creatorId, Long agentMessageId, ModelRow model, String reasoningEffort, String instructions, String text,
            List<UnitImage> images, List<String> skills, List<InlineSkill> inlineSkills, List<String> tools,
            int maxSteps, Integer maxOutputTokens, boolean exactInstructions,TextRouteProof expectedRouteProof,Map<String,Object> outputSchema) {

        public StartRequest(long userId, TaskRow task, Long projectId, String purpose, Long referenceVideoId,
                Long creatorId, Long agentMessageId, ModelRow model, String reasoningEffort, String instructions, String text,
                List<UnitImage> images, List<String> skills, List<InlineSkill> inlineSkills, List<String> tools,
                int maxSteps,Integer maxOutputTokens,boolean exactInstructions,TextRouteProof expectedRouteProof) {
            this(userId,task,projectId,purpose,referenceVideoId,creatorId,agentMessageId,model,reasoningEffort,instructions,text,
                    images,skills,inlineSkills,tools,maxSteps,maxOutputTokens,exactInstructions,expectedRouteProof,null);
        }

        public StartRequest(long userId, TaskRow task, Long projectId, String purpose, Long referenceVideoId,
                Long creatorId, Long agentMessageId, ModelRow model, String reasoningEffort, String instructions, String text,
                List<UnitImage> images, List<String> skills, List<InlineSkill> inlineSkills, List<String> tools,
                int maxSteps,Integer maxOutputTokens,boolean exactInstructions) {
            this(userId,task,projectId,purpose,referenceVideoId,creatorId,agentMessageId,model,reasoningEffort,instructions,text,
                    images,skills,inlineSkills,tools,maxSteps,maxOutputTokens,exactInstructions,null);
        }

        public StartRequest(long userId, TaskRow task, Long projectId, String purpose, Long referenceVideoId,
                Long creatorId, Long agentMessageId, ModelRow model, String reasoningEffort, String instructions, String text,
                List<UnitImage> images, List<String> skills, List<InlineSkill> inlineSkills, List<String> tools,int maxSteps) {
            this(userId,task,projectId,purpose,referenceVideoId,creatorId,agentMessageId,model,reasoningEffort,instructions,text,
                    images,skills,inlineSkills,tools,maxSteps,null,false);
        }

        public StartRequest(long userId, TaskRow task, Long projectId, String purpose, Long referenceVideoId,
                Long creatorId, Long agentMessageId, ModelRow model, String reasoningEffort, String instructions,
                String text, List<UnitImage> images, List<String> skills, List<String> tools, int maxSteps) {
            this(userId, task, projectId, purpose, referenceVideoId, creatorId, agentMessageId, model, reasoningEffort,
                    instructions, text, images, skills, List.of(), tools, maxSteps);
        }
    }

    /** 各业务用途在单元终态时的处理（聊天、分析、规则提炼）。 */
    public interface CompletionHandler {
        boolean supports(String purpose);

        void complete(AgentUnitRow unit, TaskRow task, UnitResult result);

        /** 事务已提交后启动后续工作；实现必须按业务任务键保持幂等。 */
        default void afterComplete(AgentUnitRow unit, UnitResult result) { }
    }

    private final AgentHostClient host;
    private final TaskMapper tasks;
    private final BillingService billing;
    private final List<CompletionHandler> handlers;
    private final Clock clock;
    private final SecretResolver secrets;
    private final TransactionTemplate transactions;
    private final ChatStreamService chatStreams;
    private ProjectMapper projectLocks;

    @Autowired
    public void configureProjectLocks(ProjectMapper projectLocks) { this.projectLocks = projectLocks; }

    public AgentUnitService(AgentHostClient host, TaskMapper tasks, BillingService billing,
            @Lazy List<CompletionHandler> handlers, Clock clock, SecretResolver secrets,
            PlatformTransactionManager transactionManager, ChatStreamService chatStreams) {
        this.host = host;
        this.tasks = tasks;
        this.billing = billing;
        this.handlers = handlers;
        this.clock = clock;
        this.secrets = secrets;
        this.chatStreams = chatStreams;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public String start(StartRequest req) {
        String unitId = "u" + HexFormat.of().formatHex(randomBytes(12));
        String token = Tokens.newToken();
        ModelRow m = req.model();
        if (!"TEXT".equals(m.kind()) || m.contextWindow() == null || m.contextWindow() <= 0
                || m.maxOutputTokens() == null || m.maxOutputTokens() <= 0) {
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "文本模型必须配置有效的上下文与输出上限");
        }
        var credentials = m.isDev() ? null : secrets.forTextModel(m);
        String baseUrl = m.isDev() ? host.devSimulatorBaseUrl() : credentials.baseUrl();
        if(req.expectedRouteProof()!=null&&!req.expectedRouteProof().equals(routeProof(m,credentials,baseUrl)))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"服务连接已变化，未向新的上游提交；请核实原任务");
        int outputLimit=req.maxOutputTokens()==null?m.maxOutputTokens():Math.min(m.maxOutputTokens(),req.maxOutputTokens());
        if(outputLimit<1)throw new BusinessException(ErrorCode.BAD_REQUEST,"文字输出上限无效");
        UnitRoute route = new UnitRoute(m.protocol(), m.modelId(), baseUrl, credentials == null ? null : credentials.apiKeyEnv(),
                m.acceptsImages(), req.reasoningEffort(), m.efforts(),
                m.contextWindow(), outputLimit, m.isDev(), credentials == null ? null : credentials.apiKey());
        transactions.executeWithoutResult(ignored -> {
            if (req.task().authorizationId() != null) billing.lockAuthorization(req.task().authorizationId());
            TaskRow task = tasks.lockTask(req.task().id()).filter(t -> t.userId() == req.userId())
                    .orElseThrow(BusinessException::notFound);
            if (!List.of("QUEUED", "RUNNING").contains(task.status()) || task.sdkUnitId() != null) {
                throw new BusinessException(ErrorCode.CONFLICT, "任务已取消、结束或已启动，不能再次启动文字模型");
            }
            tasks.insertUnit(new AgentUnitRow(unitId, req.userId(), task.id(), req.projectId(), req.purpose(),
                    Tokens.sha256(token), "STARTING", req.referenceVideoId(), req.creatorId(), null, null, null,
                    req.agentMessageId(), null, false, null, null, null),
                    new UnitRouteRow(m.code(), m.modelId(), m.protocol(), m.contextWindow(), outputLimit), clock.instant());
            tasks.link(task.id(), req.agentMessageId(), unitId, null, null, clock.instant());
        });
        String instructions = req.exactInstructions()?req.instructions():"单元用途：" + req.purpose() + "\n" + req.instructions();
        host.start(new UnitRequest(unitId, token, "user:" + req.userId(), req.purpose(), route, instructions, req.text(),
                req.images() == null ? List.of() : req.images(), req.skills(),
                req.inlineSkills() == null ? List.of() : req.inlineSkills(), req.tools(), req.maxSteps(),req.outputSchema()));
        tasks.markUnitRunning(unitId);
        // 取消可能恰好发生在登记完成、宿主尚未接收请求之间；接收后再补发一次取消。
        if (tasks.find(req.task().id()).map(t -> "CANCEL_REQUESTED".equals(t.status())).orElse(false)) host.cancel(unitId);
        return unitId;
    }

    /** Read-only local configuration resolution; start resolves once again and checks this proof against that same UnitRoute. */
    public TextRouteProof resolveTextRouteProof(ModelRow model) {
        var credentials=model.isDev()?null:secrets.forTextModel(model);
        return routeProof(model,credentials,model.isDev()?host.devSimulatorBaseUrl():credentials.baseUrl());
    }
    private static TextRouteProof routeProof(ModelRow model,SecretResolver.TextCredentials credentials,String baseUrl) {
        if(baseUrl==null||baseUrl.isBlank())throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,"服务连接地址未配置");
        return new TextRouteProof(baseUrl,credentials==null?null:credentials.apiKeyEnv(),model.connectionId(),
                credentials==null||credentials.apiKey()==null?null:Tokens.sha256(credentials.apiKey()));
    }

    /** 校验内部回调的单元令牌，返回该单元的业务上下文。 */
    public AgentUnitRow authenticate(String unitId, String token) {
        AgentUnitRow unit = tasks.unit(unitId).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        if (token == null || !Tokens.constantTimeEquals(Tokens.sha256(token), unit.tokenHash())) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        return unit;
    }

    public void progress(AgentUnitRow unit, String text) {
        String controlled = "CHAT".equals(unit.purpose()) ? ChatProgressText.safe(text) : text;
        tasks.unitProgress(unit.unitId(), controlled == null ? null : controlled.substring(0, Math.min(controlled.length(), 200)));
        tasks.touchUnitTask(unit.unitId(), clock.instant());
    }

    /** Heartbeats never replace user-facing progress or change execution/billing state. */
    public void heartbeat(AgentUnitRow unit) {
        tasks.touchUnitTask(unit.unitId(), clock.instant());
    }

    /** 单元终态、结算与业务发布在同一事务；发布失败回滚，宿主可以重试同一结果。 */
    public void complete(AgentUnitRow unit, UnitResult result) {
        if (result == null || result.status() == null || !unit.unitId().equals(result.unitId())
                || !List.of("completed", "cancelled", "failed", "interrupted").contains(result.status())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Agent 结果与单元身份或状态不符");
        }
        chatStreams.flush(unit);
        transactions.executeWithoutResult(ignored -> finishAndPublish(unit, result));
        AgentUnitRow refreshed = tasks.unit(unit.unitId()).orElseThrow();
        if ("WAITING_STOPPED".equals(tasks.find(unit.taskId()).orElseThrow().errorCode())) return;
        chatStreams.finished(tasks.find(unit.taskId()).orElseThrow());
        for (CompletionHandler handler : handlers) {
            if (handler.supports(unit.purpose())) handler.afterComplete(refreshed, result);
        }
    }

    private void finishAndPublish(AgentUnitRow unit, UnitResult result) {
        // Draft pages lock project before task/unit; completion follows the same order.
        if (projectLocks != null && "CHAT".equals(unit.purpose()) && unit.projectId() != null) projectLocks.lock(unit.projectId());
        TaskRow task = tasks.find(unit.taskId()).orElseThrow();
        if (task.authorizationId() != null) billing.lockAuthorization(task.authorizationId());
        AgentUnitRow current = tasks.lockUnit(unit.unitId()).orElseThrow();
        // The user closed only business waiting. Late usage records still have
        // their original authorization, but this result cannot publish again.
        if ("WAITING_STOPPED".equals(task.errorCode())) return;
        String status = switch (result.status()) {
            case "completed" -> "COMPLETED";
            case "cancelled" -> "CANCELLED";
            default -> "FAILED";
        };
        boolean stale = "UNKNOWN".equals(task.status()) && "UNIT_STALE".equals(task.errorCode());
        if (!stale && !List.of("STARTING", "RUNNING").contains(current.status())
                && (!status.equals(current.status()) || !java.util.Objects.equals(current.sdkRunId(), result.sdkRunId()))) {
            throw new BusinessException(ErrorCode.CONFLICT, "Agent 单元已接收不同的终态结果");
        }
        if (tasks.finishUnit(unit.unitId(), status, result.sdkRunId(), result.cleaned(), clock.instant()) != 1) {
            return;
        }
        tasks.link(task.id(), task.messageId(), null, result.sdkRunId(), null, clock.instant());
        if (task.authorizationId() != null) {
            billing.finalizeAuthorization(task.authorizationId());
        }
        AgentUnitRow refreshed = tasks.unit(unit.unitId()).orElseThrow();
        for (CompletionHandler handler : handlers) {
            if (handler.supports(unit.purpose())) {
                handler.complete(refreshed, tasks.find(task.id()).orElseThrow(), result);
            }
        }
    }

    public boolean cancel(long userId, long taskId) {
        TaskRow task = tasks.find(taskId).filter(t -> t.userId() == userId).orElseThrow(BusinessException::notFound);
        record Cancellation(boolean accepted, String unitId) { }
        Cancellation result = transactions.execute(ignored -> {
            if (task.authorizationId() != null) billing.lockAuthorization(task.authorizationId());
            TaskRow current = tasks.lockTask(taskId).orElseThrow(BusinessException::notFound);
            if ("CANCELLED".equals(current.status())) return new Cancellation(true, null);
            AgentUnitRow unit = tasks.unitByTask(taskId).orElse(null);
            if (unit == null && tasks.cancelChatPreparation(taskId, userId, clock.instant()) == 1) {
                if (current.authorizationId() != null) billing.releaseUnused(current.authorizationId());
                if (current.messageId() != null) tasks.cancelPreparationMessage(current.messageId());
                return new Cancellation(true, null);
            }
            if (unit == null || !List.of("STARTING", "RUNNING").contains(unit.status())) return new Cancellation(false, null);
            tasks.updateStatus(taskId, "CANCEL_REQUESTED", null, null, clock.instant());
            return new Cancellation(true, unit.unitId());
        });
        if (result == null) throw new IllegalStateException("取消事务未返回结果");
        if (result.accepted()) chatStreams.finished(tasks.find(taskId).orElseThrow());
        if (result.unitId() != null) host.cancel(result.unitId());
        return result.accepted();
    }

    /** 宿主异常退出导致长时间无终态的单元：标记结果未知并保留预占待核，不重新提交。 */
    @Scheduled(fixedDelay = 120_000L, initialDelay = 90_000L)
    public void markStaleUnits() {
        Instant before = clock.instant().minus(Duration.ofMinutes(20));
        for (AgentUnitRow unit : tasks.staleUnits(before)) {
            // Dedicated plans have a 45-minute host deadline plus five minutes for
            // result/billing delivery. Use unit start, not an earlier audio-preparation task start.
            if ("CHAT".equals(unit.purpose()) && unit.createdAt() != null
                    && unit.createdAt().isAfter(clock.instant().minus(Duration.ofMinutes(50)))
                    && tasks.steps(unit.taskId()).stream().anyMatch(step -> "PLAN_SAVE".equals(step.stepType()))) continue;
            transactions.executeWithoutResult(ignored -> {
                TaskRow task = tasks.find(unit.taskId()).orElseThrow();
                if (task.authorizationId() != null) billing.lockAuthorization(task.authorizationId());
                TaskRow currentTask = tasks.lockTask(unit.taskId()).orElseThrow();
                // A heartbeat may have arrived after the stale candidate query.
                if (currentTask.updatedAt() != null && !currentTask.updatedAt().isBefore(before)) return;
                AgentUnitRow current = tasks.lockUnit(unit.unitId()).orElseThrow();
                if (List.of("STARTING", "RUNNING").contains(current.status())
                        && tasks.finishUnit(unit.unitId(), "FAILED", null, false, clock.instant()) == 1) {
                    tasks.updateStatus(unit.taskId(), "UNKNOWN", "UNIT_STALE", "Agent 单元长时间无结果，已保留待核", clock.instant());
                    if (task.authorizationId() != null) billing.finalizeAuthorization(task.authorizationId());
                    log.warn("单元超时未回传 unit={}", unit.unitId());
                }
            });
            tasks.find(unit.taskId()).ifPresent(chatStreams::finished);
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
