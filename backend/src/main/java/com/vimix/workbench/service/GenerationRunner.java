package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.media.MediaAdapter;
import com.vimix.workbench.service.media.MediaAdapter.Input;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 逐单位执行生成：结果先进入临时候选（自生成完成起最长 24 小时），成功单位按固定积分结算，
 * 技术失败未交付不扣，结果未知保留预占待核；不自动保存到作品库。
 * 只执行用户确认时冻结的媒体输入；图片任务绝不串行启动视频，未知结果只查询原供应商任务。
 */
@Component
public class GenerationRunner {

    private static final Logger log = LoggerFactory.getLogger(GenerationRunner.class);
    private static final Duration POLL_LIMIT = Duration.ofMinutes(20);

    private final TaskMapper tasks;
    private final ProjectMapper projectMapper;
    private final PlanService plans;
    private final GenerationInputMapper inputMapper;
    private final GenerationInputService inputs;
    private final ModelCatalogService catalog;
    private final List<MediaAdapter> adapters;
    private final StorageService storage;
    private final BillingService billing;
    private final VimixProperties properties;
    private final Executor executor;
    private final Clock clock;

    public GenerationRunner(TaskMapper tasks, ProjectMapper projectMapper, PlanService plans, GenerationInputMapper inputMapper,
            ModelCatalogService catalog, List<MediaAdapter> adapters, GenerationInputService inputs, StorageService storage,
            BillingService billing, VimixProperties properties, @Qualifier("jobExecutor") Executor executor, Clock clock) {
        this.tasks = tasks;
        this.projectMapper = projectMapper;
        this.plans = plans;
        this.inputMapper = inputMapper;
        this.catalog = catalog;
        this.adapters = adapters;
        this.inputs = inputs;
        this.storage = storage;
        this.billing = billing;
        this.properties = properties;
        this.executor = executor;
        this.clock = clock;
    }

    public void start(long taskId) {
        executor.execute(() -> {
            try {
                run(taskId);
            } catch (RuntimeException ex) {
                log.error("生成任务执行异常 task={}", taskId, ex);
                tasks.updateStatus(taskId, "UNKNOWN", "RUNNER_ERROR", "任务执行中断，已保留待核", clock.instant());
            }
        });
    }

    private void run(long taskId) {
        TaskRow task = tasks.find(taskId).orElseThrow();
        // 重复启动或历史 UNKNOWN/RUNNING 任务不能再次提交供应商。
        if (!"QUEUED".equals(task.status()) || tasks.claimQueued(taskId, clock.instant()) != 1) return;
        List<StepRow> steps = tasks.steps(taskId);
        Path workDir = properties.dataPath().resolve("temporary").resolve("generation").resolve(String.valueOf(taskId));
        int done = 0;
        int succeeded = 0;
        int unknown = 0;
        try {
            Files.createDirectories(workDir);
            for (StepRow step : steps) {
                InputRow unit = inputMapper.find(step.id()).orElse(null);
                String status = "QUEUED".equals(step.status()) ? execute(task, step, unit, workDir)
                        : "RUNNING".equals(step.status()) ? "UNKNOWN" : step.status();
                done++;
                if ("SUCCEEDED".equals(status)) {
                    succeeded++;
                } else if ("UNKNOWN".equals(status)) {
                    unknown++;
                }
                tasks.updateProgress(taskId, done, steps.size(), clock.instant());
            }
        } catch (IOException ex) {
            log.error("生成工作目录不可用 task={}", taskId, ex);
        } finally {
            deleteQuietly(workDir);
        }
        for (String kind : List.of("IMAGE", "VIDEO")) {
            tasks.taskAuthorization(taskId, kind).ifPresent(billing::finalizeAuthorization);
        }
        String finalStatus = unknown > 0 ? "UNKNOWN" : succeeded == steps.size() ? "SUCCEEDED" : succeeded > 0 ? "PARTIAL" : "FAILED";
        tasks.updateStatus(taskId, finalStatus, "FAILED".equals(finalStatus) ? "GENERATION_FAILED" : null,
                "FAILED".equals(finalStatus) ? "全部生成单位失败，未交付的单位未扣积分" : null, clock.instant());
        projectMapper.updateStatus(task.projectId(), succeeded > 0 ? "REVIEWING" : "PLAN_READY", clock.instant());
        if (!"UNKNOWN".equals(finalStatus)) inputs.releaseCompletedInputs(steps);
    }

    private String execute(TaskRow task, StepRow step, InputRow unit, Path workDir) {
        Instant now = clock.instant();
        String unitKey = "task:" + task.id() + ":step:" + step.stepNo();
        Long authId = tasks.taskAuthorization(task.id(), step.stepType()).orElse(null);
        if (unit == null || authId == null) {
            tasks.updateStep(step.id(), "FAILED", null, "INPUT_SNAPSHOT_MISSING", "该任务缺少已确认的媒体输入，请重新审核后单独重做", now);
            if (authId != null) billing.recordMediaUnit(authId, unitKey, step.id(), "FAILED");
            return "FAILED";
        }
        ModelRow model = catalog.model(billing.authorization(authId).modelConfigId());
        MediaAdapter adapter = adapters.stream().filter(a -> a.supports(model)).findFirst().orElse(null);
        if (adapter == null) {
            tasks.updateStep(step.id(), "FAILED", null, "ADAPTER_MISSING", "该模型尚未接入供应商适配", now);
            billing.recordMediaUnit(authId, unitKey, step.id(), "FAILED");
            return "FAILED";
        }
        tasks.updateStep(step.id(), "RUNNING", null, null, null, now);
        try {
            Input input = inputs.input(task.userId(), unit, model, Kind.valueOf(step.stepType()), workDir);
            MediaAdapter.Submission submission = adapter.submit(input);
            tasks.updateStep(step.id(), "RUNNING", submission.providerTaskId(), null, null, clock.instant());
            Path result = submission.resultFile();
            if (result == null) {
                MediaAdapter.Poll poll = pollUntilDone(adapter, input, submission.providerTaskId());
                if ("UNKNOWN".equals(poll.status())) {
                    tasks.updateStep(step.id(), "UNKNOWN", null, "RESULT_UNKNOWN", poll.error(), clock.instant());
                    billing.recordMediaUnit(authId, unitKey, step.id(), "UNKNOWN");
                    return "UNKNOWN";
                }
                if (!"SUCCEEDED".equals(poll.status()) || poll.resultFile() == null) {
                    tasks.updateStep(step.id(), "FAILED", null, "PROVIDER_FAILED", poll.error(), clock.instant());
                    billing.recordMediaUnit(authId, unitKey, step.id(), "FAILED");
                    return "FAILED";
                }
                result = poll.resultFile();
            }
            deliver(task, step, unit.shotNo(), model, result, authId, unitKey);
            return "SUCCEEDED";
        } catch (MediaAdapter.UnknownResultException ex) {
            log.warn("生成单位结果未知 task={} step={}：{}", task.id(), step.stepNo(), ex.getMessage());
            tasks.updateStep(step.id(), "UNKNOWN", ex.providerTaskId(), "RESULT_UNKNOWN",
                    ex.getMessage() == null ? "结果未知，待核实" : ex.getMessage().substring(0, Math.min(ex.getMessage().length(), 300)),
                    clock.instant());
            billing.recordMediaUnit(authId, unitKey, step.id(), "UNKNOWN");
            return "UNKNOWN";
        } catch (RuntimeException ex) {
            log.warn("生成单位失败 task={} step={}：{}", task.id(), step.stepNo(), ex.getMessage());
            tasks.updateStep(step.id(), "FAILED", null, "PROVIDER_FAILED",
                    ex.getMessage() == null ? "生成失败" : ex.getMessage().substring(0, Math.min(ex.getMessage().length(), 300)),
                    clock.instant());
            billing.recordMediaUnit(authId, unitKey, step.id(), "FAILED");
            return "FAILED";
        }
    }

    /** 结果入库为 24 小时候选，并按成功单位结算。 */
    private ObjectRow deliver(TaskRow task, StepRow step, int shotNo, ModelRow model, Path result, long authId, String unitKey) {
        ObjectRow object = persistCandidate(task.userId(), result, Kind.valueOf(step.stepType()));
        Instant generated = clock.instant();
        tasks.insertCandidate(new GeneratedId(), new CandidateRow(0, task.userId(), task.projectId(), task.id(),
                step.id(), shotNo, step.stepType(), "镜头" + shotNo + ("IMAGE".equals(step.stepType()) ? ".png" : ".mp4"),
                object.id(), null, "AVAILABLE", false, model.isDev(), generated,
                generated.plus(Duration.ofHours(properties.candidateTtlHours()))));
        tasks.updateStep(step.id(), "SUCCEEDED", null, null, null, generated);
        billing.recordMediaUnit(authId, unitKey, step.id(), "DELIVERED");
        return object;
    }

    /**
     * 结果未知的单位按原供应商任务继续查询（不重新提交）：成功则补交付并结算，失败则不扣费，
     * 仍无法确认则保留预占等待对账。只处理两天内的单位，更早的交由后台计费对账人工处理。
     */
    @Scheduled(fixedDelay = 600_000L, initialDelay = 120_000L)
    public void recoverUnknown() {
        for (StepRow step : inputMapper.closedUnknownSteps(50)) recoverSafely(step);
        for (StepRow step : tasks.unknownMediaSteps(clock.instant().minus(Duration.ofDays(2)), 50)) {
            recoverSafely(step);
        }
    }

    private void recoverSafely(StepRow step) {
        try { recover(step); }
        catch (RuntimeException ex) { log.warn("未知结果复查失败 step={}：{}", step.id(), ex.getMessage()); }
    }

    private void recover(StepRow step) {
        TaskRow task = tasks.find(step.taskId()).orElse(null);
        Long authId = task == null ? null : tasks.taskAuthorization(task.id(), step.stepType()).orElse(null);
        if (authId == null) {
            return;
        }
        var authorization = billing.authorization(authId);
        // 人工结束核实不代表供应商生成失败；终止本地等待并释放活动输入引用。
        if (List.of("SETTLED", "RELEASED").contains(authorization.status())) {
            if (inputMapper.closeUnknownStep(step.id(), clock.instant()) == 1) refreshTaskStatus(task);
            return;
        }
        if (step.shotId() == null) return;
        ModelRow model = catalog.model(authorization.modelConfigId());
        MediaAdapter adapter = adapters.stream().filter(a -> a.supports(model)).findFirst().orElse(null);
        InputRow frozen = inputMapper.find(step.id()).orElse(null);
        var shot = frozen == null ? plans.detail(task.userId(), task.planVersionId()).shots().stream()
                .filter(s -> s.id() == step.shotId()).findFirst().orElse(null) : null;
        if (adapter == null || (frozen == null && shot == null)) return;
        String unitKey = "task:" + task.id() + ":step:" + step.stepNo();
        Path workDir = properties.dataPath().resolve("temporary").resolve("recovery").resolve(String.valueOf(step.id()));
        try {
            Files.createDirectories(workDir);
            // 历史任务没有快照时仍只poll原任务，绝不重新submit。
            Input input = frozen == null
                    ? new Input(model, Kind.valueOf(step.stepType()), shot.prompt(), shot.durationMs(), null, null, "9:16", workDir)
                    : inputs.input(task.userId(), frozen, model, Kind.valueOf(step.stepType()), workDir);
            MediaAdapter.Poll poll = adapter.poll(input, step.providerTaskId());
            switch (poll.status()) {
                case "SUCCEEDED" -> {
                    if (poll.resultFile() == null) {
                        return;
                    }
                    deliver(task, step, frozen == null ? shot.shotNo() : frozen.shotNo(), model, poll.resultFile(), authId, unitKey);
                    log.info("未知结果已确认交付 task={} step={}", task.id(), step.stepNo());
                }
                case "FAILED" -> {
                    tasks.updateStep(step.id(), "FAILED", null, "PROVIDER_FAILED", poll.error(), clock.instant());
                    billing.recordMediaUnit(authId, unitKey, step.id(), "FAILED");
                }
                default -> {
                    return; // 仍在运行或仍不明：保留待核
                }
            }
            billing.finalizeAuthorization(authId);
            refreshTaskStatus(task);
        } catch (IOException ex) {
            log.warn("复查工作目录不可用 step={}", step.id());
        } finally {
            deleteQuietly(workDir);
        }
    }

    private void refreshTaskStatus(TaskRow task) {
        List<StepRow> steps = tasks.steps(task.id());
        if (steps.stream().anyMatch(s -> List.of("UNKNOWN", "RUNNING", "QUEUED").contains(s.status()))) {
            return;
        }
        long ok = steps.stream().filter(s -> "SUCCEEDED".equals(s.status())).count();
        boolean closed = steps.stream().anyMatch(s -> "RECONCILIATION_CLOSED".equals(s.errorCode()));
        String status = ok == steps.size() ? "SUCCEEDED" : ok > 0 ? "PARTIAL" : closed ? "CANCELLED" : "FAILED";
        tasks.updateStatus(task.id(), status, closed ? "RECONCILIATION_CLOSED" : "FAILED".equals(status) ? "GENERATION_FAILED" : null,
                closed ? "管理员已结束结果核实，未确认的结果不会重新提交"
                        : "FAILED".equals(status) ? "全部生成单位失败，未交付的单位未扣积分" : null, clock.instant());
        projectMapper.updateStatus(task.projectId(), ok > 0 ? "REVIEWING" : "PLAN_READY", clock.instant());
        inputs.releaseCompletedInputs(steps);
    }

    private MediaAdapter.Poll pollUntilDone(MediaAdapter adapter, Input input, String providerTaskId) {
        Instant deadline = clock.instant().plus(POLL_LIMIT);
        long delay = 3000;
        while (clock.instant().isBefore(deadline)) {
            MediaAdapter.Poll poll = adapter.poll(input, providerTaskId);
            if (!"RUNNING".equals(poll.status())) {
                return poll;
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            delay = Math.min(delay * 2, 15_000);
        }
        return new MediaAdapter.Poll("UNKNOWN", null, "查询超时，结果待核实（按原供应商任务继续查询，不重新提交）");
    }

    private ObjectRow persistCandidate(long userId, Path file, Kind kind) {
        try (InputStream in = Files.newInputStream(file)) {
            StorageService.Staged staged = storage.stage(in, 2L * 1024 * 1024 * 1024);
            MediaKind expected = kind == Kind.IMAGE ? MediaKind.IMAGE : MediaKind.VIDEO;
            if (staged.probe().kind() != expected) {
                storage.discard(staged.path());
                throw new IllegalStateException("供应商返回的文件类型与预期不符");
            }
            return storage.commit(userId, Scope.TEMPORARY, staged);
        } catch (IOException ex) {
            throw new IllegalStateException("结果文件读取失败");
        }
    }

    private static void deleteQuietly(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // 工作目录清理失败不影响结果
        }
    }
}
