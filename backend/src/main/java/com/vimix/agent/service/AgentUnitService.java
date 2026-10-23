package com.vimix.agent.service;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.agent.model.AgentModels.StepUsage;
import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.model.AgentModels.UnitRequest;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.model.AgentModels.UnitRoute;
import com.vimix.common.auth.Tokens;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.UsageNormalizer.RawUsage;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 业务任务与 SDK 有界单元的映射：启动、进度、终态结果（usage 入账、结算、发布）。
 * 宿主在 SDK 目录回收后才回传结果；后端据此发布，不复制原始 history。
 */
@Service
public class AgentUnitService {

    private static final Logger log = LoggerFactory.getLogger(AgentUnitService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 一次单元启动所需的业务上下文；实际模型与价格已固定在任务授权中。 */
    public record StartRequest(long userId, TaskRow task, Long projectId, String purpose, Long referenceVideoId,
            Long creatorId, Long agentMessageId, ModelRow model, String reasoningEffort, String instructions, String text,
            List<UnitImage> images, List<String> skills, List<InlineSkill> inlineSkills, List<String> tools,
            int maxSteps) {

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
    }

    private final AgentHostClient host;
    private final TaskMapper tasks;
    private final BillingService billing;
    private final List<CompletionHandler> handlers;
    private final Clock clock;
    private final SecretResolver secrets;

    public AgentUnitService(AgentHostClient host, TaskMapper tasks, BillingService billing,
            @Lazy List<CompletionHandler> handlers, Clock clock, SecretResolver secrets) {
        this.host = host;
        this.tasks = tasks;
        this.billing = billing;
        this.handlers = handlers;
        this.clock = clock;
        this.secrets = secrets;
    }

    public String start(StartRequest req) {
        String unitId = "u" + HexFormat.of().formatHex(randomBytes(12));
        String token = Tokens.newToken();
        ModelRow m = req.model();
        var credentials = m.isDev() ? null : secrets.forTextModel(m);
        tasks.insertUnit(new AgentUnitRow(unitId, req.userId(), req.task().id(), req.projectId(), req.purpose(),
                Tokens.sha256(token), "STARTING", req.referenceVideoId(), req.creatorId(), null, null, null,
                req.agentMessageId(), null, false, null, null, null), clock.instant());
        tasks.link(req.task().id(), req.agentMessageId(), unitId, null, null, clock.instant());
        String baseUrl = m.isDev() ? host.devSimulatorBaseUrl() : credentials.baseUrl();
        UnitRoute route = new UnitRoute(m.protocol(), m.modelId(), baseUrl, credentials == null ? null : credentials.apiKeyEnv(),
                m.acceptsImages(), req.reasoningEffort(), m.efforts(),
                m.contextWindow() == null ? 32_000 : m.contextWindow(),
                m.maxOutputTokens() == null ? 4096 : m.maxOutputTokens(), m.isDev(), credentials == null ? null : credentials.apiKey());
        String instructions = "单元用途：" + req.purpose() + "\n" + req.instructions();
        host.start(new UnitRequest(unitId, token, req.purpose(), route, instructions, req.text(),
                req.images() == null ? List.of() : req.images(), req.skills(),
                req.inlineSkills() == null ? List.of() : req.inlineSkills(), req.tools(), req.maxSteps()));
        tasks.markUnitRunning(unitId);
        return unitId;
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
        tasks.unitProgress(unit.unitId(), text == null ? null : text.substring(0, Math.min(text.length(), 200)));
    }

    /** 终态：逐请求 usage 记账（同一请求只记一次）、结算授权，再交业务处理发布。重复回调幂等。 */
    public void complete(AgentUnitRow unit, UnitResult result) {
        String status = switch (result.status()) {
            case "completed" -> "COMPLETED";
            case "cancelled" -> "CANCELLED";
            default -> "FAILED";
        };
        if (tasks.finishUnit(unit.unitId(), status, result.sdkRunId(), result.cleaned(), clock.instant()) != 1) {
            return;
        }
        TaskRow task = tasks.find(unit.taskId()).orElseThrow();
        tasks.link(task.id(), task.messageId(), null, result.sdkRunId(), null, clock.instant());
        if (task.authorizationId() != null) {
            for (StepUsage usage : result.usages() == null ? List.<StepUsage>of() : result.usages()) {
                billing.recordUsage(task.authorizationId(), usage.requestId(), null,
                        new RawUsage(usage.reported(), usage.input(), usage.output(), usage.cacheRead(), usage.cacheWrite()));
            }
            billing.finalizeAuthorization(task.authorizationId());
        }
        AgentUnitRow refreshed = tasks.unit(unit.unitId()).orElseThrow();
        for (CompletionHandler handler : handlers) {
            if (handler.supports(unit.purpose())) {
                try {
                    handler.complete(refreshed, tasks.find(task.id()).orElseThrow(), result);
                } catch (RuntimeException ex) {
                    log.error("单元结果处理失败 unit={}", unit.unitId(), ex);
                    tasks.updateStatus(task.id(), "FAILED", "PUBLISH_FAILED", "结果发布失败", clock.instant());
                }
            }
        }
    }

    public boolean cancel(long userId, long taskId) {
        TaskRow task = tasks.find(taskId).filter(t -> t.userId() == userId).orElseThrow(BusinessException::notFound);
        AgentUnitRow unit = tasks.unitByTask(task.id()).orElse(null);
        if (unit == null || !List.of("STARTING", "RUNNING").contains(unit.status())) {
            return false;
        }
        tasks.updateStatus(task.id(), "CANCEL_REQUESTED", null, null, clock.instant());
        return host.cancel(unit.unitId());
    }

    /** 宿主异常退出导致长时间无终态的单元：标记结果未知并保留预占待核，不重新提交。 */
    @Scheduled(fixedDelay = 120_000L, initialDelay = 90_000L)
    public void markStaleUnits() {
        Instant before = clock.instant().minus(Duration.ofMinutes(20));
        for (AgentUnitRow unit : tasks.staleUnits(before)) {
            if (tasks.finishUnit(unit.unitId(), "FAILED", null, false, clock.instant()) == 1) {
                tasks.updateStatus(unit.taskId(), "UNKNOWN", "UNIT_STALE", "Agent 单元长时间无结果，已保留待核", clock.instant());
                log.warn("单元超时未回传 unit={}", unit.unitId());
            }
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
