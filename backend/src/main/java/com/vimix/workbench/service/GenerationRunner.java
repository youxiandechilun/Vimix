package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 逐单位执行生成：结果先进入临时候选（自生成完成起最长 24 小时），成功单位按固定积分结算，
 * 技术失败未交付不扣，结果未知保留预占待核；不自动保存到作品库。
 * 同一镜的图片单位（关键帧或图像编辑出的首帧）成功后作为该镜视频单位的输入；参考图按方案单位逐个取用户素材文件。
 */
@Component
public class GenerationRunner {

    private static final Logger log = LoggerFactory.getLogger(GenerationRunner.class);
    private static final Duration POLL_LIMIT = Duration.ofMinutes(20);

    private final TaskMapper tasks;
    private final ProjectMapper projectMapper;
    private final PlanService plans;
    private final GenerationPlanner planner;
    private final ModelCatalogService catalog;
    private final List<MediaAdapter> adapters;
    private final AssetService assets;
    private final StorageService storage;
    private final BillingService billing;
    private final VimixProperties properties;
    private final Executor executor;
    private final Clock clock;

    public GenerationRunner(TaskMapper tasks, ProjectMapper projectMapper, PlanService plans, GenerationPlanner planner,
            ModelCatalogService catalog, List<MediaAdapter> adapters, AssetService assets, StorageService storage,
            BillingService billing, VimixProperties properties, @Qualifier("jobExecutor") Executor executor, Clock clock) {
        this.tasks = tasks;
        this.projectMapper = projectMapper;
        this.plans = plans;
        this.planner = planner;
        this.catalog = catalog;
        this.adapters = adapters;
        this.assets = assets;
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
        long userId = task.userId();
        tasks.updateStatus(taskId, "RUNNING", null, null, clock.instant());
        var detail = plans.detail(userId, task.planVersionId());
        List<StepRow> steps = tasks.steps(taskId);
        Map<Long, Path> keyFrames = new HashMap<>();
        Path workDir = properties.dataPath().resolve("temporary").resolve("generation").resolve(String.valueOf(taskId));
        int done = 0;
        int succeeded = 0;
        int unknown = 0;
        try {
            Files.createDirectories(workDir);
            List<GenerationPlanner.UnitPlan> units = planner.quote(userId, detail,
                    detail.shots().stream().filter(s -> steps.stream().anyMatch(st -> st.shotId() != null
                            && st.shotId() == s.id())).toList(), null, null).units();
            for (StepRow step : steps) {
                GenerationPlanner.UnitPlan unit = units.stream().filter(u -> u.shotId() == step.shotId()
                        && u.stepType().equals(step.stepType())).findFirst().orElse(null);
                String status = execute(task, step, unit, keyFrames, workDir);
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
    }

    private String execute(TaskRow task, StepRow step, GenerationPlanner.UnitPlan unit, Map<Long, Path> keyFrames, Path workDir) {
        Instant now = clock.instant();
        String unitKey = "task:" + task.id() + ":step:" + step.stepNo();
        Long authId = tasks.taskAuthorization(task.id(), step.stepType()).orElse(null);
        if (unit == null || authId == null) {
            tasks.updateStep(step.id(), "FAILED", null, "PLAN_CHANGED", "方案镜头不可用", now);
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
            Path inputImage = null;
            Path inputVideo = null;
            if (unit.fromPreviousImage()) {
                inputImage = keyFrames.get(unit.shotId());
                if (inputImage == null) {
                    tasks.updateStep(step.id(), "FAILED", null, "KEYFRAME_FAILED", "本镜关键帧未生成，未提交视频", clock.instant());
                    billing.recordMediaUnit(authId, unitKey, step.id(), "FAILED");
                    return "FAILED";
                }
            } else if (unit.inputAssetId() != null) {
                var asset = assets.get(task.userId(), unit.inputAssetId());
                Path path = storage.path(storage.object(asset.objectId()));
                if ("VIDEO".equals(asset.assetType())) {
                    inputVideo = path;
                } else {
                    inputImage = path;
                }
            }
            List<Path> references = new ArrayList<>();
            for (Long assetId : unit.referenceAssetIds()) {
                references.add(storage.path(storage.object(assets.get(task.userId(), assetId).objectId())));
            }
            Input input = new Input(model, Kind.valueOf(step.stepType()), unit.prompt(), unit.durationMs(), inputImage,
                    inputVideo, references, "9:16", workDir);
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
            ObjectRow object = deliver(task, step, unit.shotNo(), model, result, authId, unitKey);
            if ("IMAGE".equals(step.stepType())) {
                keyFrames.put(unit.shotId(), storage.path(object));
            }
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
        for (StepRow step : tasks.unknownMediaSteps(clock.instant().minus(Duration.ofDays(2)), 50)) {
            try {
                recover(step);
            } catch (RuntimeException ex) {
                log.warn("未知结果复查失败 step={}：{}", step.id(), ex.getMessage());
            }
        }
    }

    private void recover(StepRow step) {
        TaskRow task = tasks.find(step.taskId()).orElse(null);
        Long authId = task == null ? null : tasks.taskAuthorization(task.id(), step.stepType()).orElse(null);
        if (authId == null || step.shotId() == null) {
            return;
        }
        var authorization = billing.authorization(authId);
        // 已结清或管理员已豁免的请求不再向供应商查询，配置之后可以物理删除。
        if (List.of("SETTLED", "RELEASED").contains(authorization.status())) return;
        ModelRow model = catalog.model(authorization.modelConfigId());
        MediaAdapter adapter = adapters.stream().filter(a -> a.supports(model)).findFirst().orElse(null);
        var shot = plans.detail(task.userId(), task.planVersionId()).shots().stream()
                .filter(s -> s.id() == step.shotId()).findFirst().orElse(null);
        if (adapter == null || shot == null) {
            return;
        }
        String unitKey = "task:" + task.id() + ":step:" + step.stepNo();
        Path workDir = properties.dataPath().resolve("temporary").resolve("recovery").resolve(String.valueOf(step.id()));
        try {
            Files.createDirectories(workDir);
            Input input = new Input(model, Kind.valueOf(step.stepType()), shot.prompt(), shot.durationMs(), null, null, "9:16",
                    workDir);
            MediaAdapter.Poll poll = adapter.poll(input, step.providerTaskId());
            switch (poll.status()) {
                case "SUCCEEDED" -> {
                    if (poll.resultFile() == null) {
                        return;
                    }
                    deliver(task, step, shot.shotNo(), model, poll.resultFile(), authId, unitKey);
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
        if (steps.stream().anyMatch(s -> "UNKNOWN".equals(s.status()) || "RUNNING".equals(s.status()))) {
            return;
        }
        long ok = steps.stream().filter(s -> "SUCCEEDED".equals(s.status())).count();
        String status = ok == steps.size() ? "SUCCEEDED" : ok > 0 ? "PARTIAL" : "FAILED";
        tasks.updateStatus(task.id(), status, "FAILED".equals(status) ? "GENERATION_FAILED" : null,
                "FAILED".equals(status) ? "全部生成单位失败，未交付的单位未扣积分" : null, clock.instant());
        if (ok > 0) {
            projectMapper.updateStatus(task.projectId(), "REVIEWING", clock.instant());
        }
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
