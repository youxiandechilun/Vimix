package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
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
import com.vimix.workbench.service.media.VideoFramePreparation;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 逐单位执行生成：结果先进入临时候选（自生成完成起最长 24 小时），成功单位按固定积分结算，
 * 技术失败未交付不扣，结果未知保留预占待核；不自动保存到作品库。
 * 只执行用户确认时冻结的媒体输入及依赖；自动链仅推进未提交步骤，未知结果只查询原供应商任务。
 */
@Component
public class GenerationRunner {

    private static final Logger log = LoggerFactory.getLogger(GenerationRunner.class);
    private static final Duration POLL_LIMIT = Duration.ofMinutes(5);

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
    private final MediaTaskCompletionService completion;
    private final VideoFramePreparation frames;
    /** Spring supplies one account gate shared by all projects on this backend.
     * The constructor fallback preserves direct runner construction in unit tests.
     */
    @Autowired
    private StudioVideoCapacityGate videoCapacity;
    @Autowired(required=false) @org.springframework.context.annotation.Lazy
    private GenerationQualityService quality;
    @Autowired(required=false)
    private SpeechTimingService speechTiming;
    private final Set<Long> runningTasks = ConcurrentHashMap.newKeySet();
    private final Set<Long> recovering = ConcurrentHashMap.newKeySet();
    private final Set<Long> interruptedRuns = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<Long,ExecutionHandle> executingSteps = new ConcurrentHashMap<>();

    /** 注销与中断共用同步门，不能在池线程已被复用于其他任务后再中断旧句柄。 */
    private static final class ExecutionHandle {
        private final Thread thread=Thread.currentThread();
        private boolean active=true;
        synchronized void cancel() { if (active) thread.interrupt(); }
        synchronized void close() { active=false; }
    }

    public GenerationRunner(TaskMapper tasks, ProjectMapper projectMapper, PlanService plans, GenerationInputMapper inputMapper,
            ModelCatalogService catalog, List<MediaAdapter> adapters, GenerationInputService inputs, StorageService storage,
            BillingService billing, VimixProperties properties, @Qualifier("jobExecutor") Executor executor, Clock clock,
            MediaTaskCompletionService completion) {
        this(tasks,projectMapper,plans,inputMapper,catalog,adapters,inputs,storage,billing,properties,executor,clock,completion,null);
    }

    @Autowired
    public GenerationRunner(TaskMapper tasks, ProjectMapper projectMapper, PlanService plans, GenerationInputMapper inputMapper,
            ModelCatalogService catalog, List<MediaAdapter> adapters, GenerationInputService inputs, StorageService storage,
            BillingService billing, VimixProperties properties, @Qualifier("jobExecutor") Executor executor, Clock clock,
            MediaTaskCompletionService completion, VideoFramePreparation frames) {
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
        this.completion = completion;
        this.frames=frames;
        this.videoCapacity=new StudioVideoCapacityGate(tasks,completion);
    }

    public void start(long taskId) {
        resume(taskId);
    }

    /** 可重复调度；进程内集合防并行，begin的持久行锁/CAS保证跨进程也只提交一次。 */
    public void resume(long taskId) {
        if (!runningTasks.add(taskId)) return;
        try { executor.execute(() -> {
            try {
                run(taskId);
            } catch (RuntimeException ex) {
                log.error("生成任务执行异常 task={}", taskId, ex);
                interrupt(taskId);
            } finally { runningTasks.remove(taskId); Thread.interrupted(); }
        }); } catch (RuntimeException rejected) {
            runningTasks.remove(taskId);
            log.error("生成任务未能进入执行队列 task={}",taskId,rejected);
            interrupt(taskId);
        }
    }

    public void interrupt(long taskId) {
        interruptedRuns.add(taskId);
        try { completion.interrupted(taskId); interruptedRuns.remove(taskId); }
        catch (RuntimeException ex) { log.error("媒体中断结算暂未完成，将自动重试 task={}",taskId,ex); }
    }

    public void retryInterrupted() {
        for (long id:interruptedRuns) interrupt(id);
    }

    /** 只中断已经落库结束的单位；其余任务线程不受影响。 */
    public void cancelExpiredStep(long stepId) {
        ExecutionHandle handle=executingSteps.get(stepId);
        if (handle!=null) handle.cancel();
    }

    private void run(long taskId) {
        TaskRow task = tasks.find(taskId).orElseThrow();
        List<StepRow> steps = tasks.steps(taskId);
        boolean pipeline=inputMapper.hasDependencies(taskId) || (task.idempotencyKey()!=null && task.planVersionId()!=null
                && task.idempotencyKey().startsWith("generate:"+task.planVersionId()+":direct-video:"))
                || steps.stream().anyMatch(s->"SPEECH".equals(s.stepType()));
        boolean studioImages=task.planVersionId()!=null && plans.isStudio(task.planVersionId())
                && !steps.isEmpty() && steps.stream().allMatch(step -> "IMAGE".equals(step.stepType()));
        boolean studioVideos=task.planVersionId()!=null && plans.isStudio(task.planVersionId()) && task.idempotencyKey()!=null
                && task.idempotencyKey().startsWith("generate:"+task.planVersionId()+":direct-video:")
                && !steps.isEmpty() && steps.stream().allMatch(step -> "VIDEO".equals(step.stepType())) && !inputMapper.hasDependencies(taskId);
        if ("QUEUED".equals(task.status())) {
            if (tasks.claimQueued(taskId, clock.instant())!=1) return;
        } else if (!(pipeline || studioImages) || !Set.of("RUNNING","UNKNOWN").contains(task.status())) return;
        Path workDir = properties.dataPath().resolve("temporary").resolve("generation").resolve(String.valueOf(taskId));
        if (frames!=null) workDir=workDir.resolve(java.util.UUID.randomUUID().toString());
        boolean previousFailed=false;
        try {
            Files.createDirectories(workDir);
            if (studioImages) runStudioImages(task,steps,workDir);
            else if (studioVideos) runStudioVideos(task,steps,workDir);
            else for (StepRow step : steps) {
                if (Thread.interrupted()) { completion.interrupted(taskId); break; }
                if (pipeline && Set.of("RUNNING","UNKNOWN").contains(step.status())) break;
                if (pipeline && Set.of("FAILED","CANCELLED").contains(step.status())) previousFailed=true;
                if (quality!=null && "VIDEO".equals(step.stepType()) && "SUCCEEDED".equals(step.status()) && !quality.advance(task,step)) break;
                InputRow unit = inputMapper.find(step.id()).orElse(null);
                if ("SPEECH".equals(step.stepType()) && "SUCCEEDED".equals(step.status()) && !speechFits(task,step,unit)) break;
                if ("QUEUED".equals(step.status())) {
                    if (pipeline && previousFailed) {
                        completion.finish(taskId,step.id(),"FAILED",null,"DEPENDENCY_FAILED","前置镜头未成功交付，自动流程已停止，本步骤未提交，未扣积分");
                        continue;
                    }
                    if (unit!=null && unit.sourceStepId()!=null) {
                        var dependency=inputs.dependencyState(task.userId(),unit);
                        if (dependency==GenerationInputService.DependencyState.WAITING) break;
                        if (dependency==GenerationInputService.DependencyState.FAILED) {
                            previousFailed=true;
                            completion.finish(taskId,step.id(),"FAILED",null,"DEPENDENCY_FAILED","前置镜头未成功交付，本步骤未提交，未扣积分");
                            continue;
                        }
                    }
                    var handle=new ExecutionHandle();
                    executingSteps.put(step.id(),handle);
                    String outcome;
                    try { outcome=execute(task,step,unit,workDir); }
                    finally { handle.close(); executingSteps.remove(step.id(),handle); }
                    if (pipeline && Set.of("UNKNOWN","CANCELLED").contains(outcome)) break;
                    if (pipeline && "FAILED".equals(outcome)) previousFailed=true;
                    if ("SPEECH".equals(step.stepType()) && "SUCCEEDED".equals(outcome) && !speechFits(task,step,unit)) break;
                    if (quality!=null && "VIDEO".equals(step.stepType()) && "SUCCEEDED".equals(outcome) && !quality.advance(task,step)) break;
                }
                if (Thread.interrupted()) { completion.interrupted(taskId); break; }
                int done=(int)tasks.steps(taskId).stream().filter(s -> !Set.of("QUEUED","RUNNING","UNKNOWN").contains(s.status())).count();
                tasks.updateProgress(taskId,done,steps.size(),clock.instant());
            }
        } catch (IOException ex) {
            log.error("生成工作目录不可用 task={}", taskId, ex);
            completion.interrupted(taskId);
        } finally {
            deleteQuietly(workDir);
        }
        completion.complete(taskId);
    }

    private void runStudioVideos(TaskRow task,List<StepRow> steps,Path workDir) {
        if(steps.stream().anyMatch(step->"UNKNOWN".equals(step.status())))return;
        var queued=steps.stream().filter(step->"QUEUED".equals(step.status())).toList();
        StudioVideoSubmissionPool.run(queued.size(),50,()->interruptedRuns.contains(task.id())
                || tasks.find(task.id()).map(current->!Set.of("RUNNING","UNKNOWN").contains(current.status())).orElse(true),(index,accepted)->{
            var step=queued.get(index);var handle=new ExecutionHandle();executingSteps.put(step.id(),handle);
            try {
                var directory=workDir.resolve("video-"+step.id());Files.createDirectories(directory);
                execute(task,step,inputMapper.find(step.id()).orElse(null),directory,accepted);
            } catch(IOException failure) {
                completion.finish(task.id(),step.id(),"FAILED",null,"PROVIDER_FAILED","生成工作目录不可用，尚未提交");
            } finally { handle.close();executingSteps.remove(step.id(),handle); }
        });
        for(var unsubmitted:tasks.steps(task.id()))if("QUEUED".equals(unsubmitted.status()))
            completion.finish(task.id(),unsubmitted.id(),"FAILED",null,"MEDIA_NOT_SUBMITTED","本批提交已停止，本镜头未提交，未扣积分");
    }

    /** 设定批量图沿原客户端共享游标执行；每项独立失败/交付，不阻塞其他设定。 */
    private void runStudioImages(TaskRow task,List<StepRow> steps,Path workDir) {
        var progressLock=new Object();
        var operations=new ConcurrentHashMap<Long,java.util.concurrent.CompletableFuture<String>>();
        var byId=steps.stream().collect(java.util.stream.Collectors.toMap(StepRow::id,step->step));
        StudioImageQueue.run(steps.stream().filter(step -> "QUEUED".equals(step.status())).toList(),step -> {
            generateStudioIdentity(task,step,byId,operations,workDir);
            synchronized (progressLock) {
                int done=(int)tasks.steps(task.id()).stream()
                        .filter(item -> !Set.of("QUEUED","RUNNING","UNKNOWN").contains(item.status())).count();
                tasks.updateProgress(task.id(),done,steps.size(),clock.instant());
            }
        });
    }

    /** po 的操作 Promise 共享到同一 batch：造型只等待自己的父身份；父图未知时保留该后代。 */
    private String generateStudioIdentity(TaskRow task,StepRow step,java.util.Map<Long,StepRow> byId,
            ConcurrentHashMap<Long,java.util.concurrent.CompletableFuture<String>> operations,Path workDir) {
        var operation=new java.util.concurrent.CompletableFuture<String>();
        var prior=operations.putIfAbsent(step.id(),operation);
        if (prior!=null) return prior.join();
        try {
            String outcome=step.status();
            if (!"QUEUED".equals(outcome)) { operation.complete(outcome); return outcome; }
            var input=inputMapper.find(step.id()).orElse(null);
            if (input!=null && input.sourceStepId()!=null) {
                var parent=byId.get(input.sourceStepId());
                if (parent!=null) generateStudioIdentity(task,parent,byId,operations,workDir);
                var dependency=inputs.dependencyState(task.userId(),input);
                if (dependency==GenerationInputService.DependencyState.WAITING) {
                    operation.complete("WAITING"); return "WAITING";
                }
                if (dependency==GenerationInputService.DependencyState.FAILED) {
                    completion.finish(task.id(),step.id(),"FAILED",null,"DEPENDENCY_FAILED","主角色图片未成功交付，本造型未提交，未扣积分");
                    operation.complete("FAILED"); return "FAILED";
                }
            }
            Path unitDir=workDir.resolve("step-"+step.id());
            try {
                Files.createDirectories(unitDir);
                var handle=new ExecutionHandle();
                executingSteps.put(step.id(),handle);
                try { outcome=execute(task,step,input,unitDir); }
                finally { handle.close(); executingSteps.remove(step.id(),handle); Thread.interrupted(); }
            } catch (IOException failure) { throw new IllegalStateException("设定图工作目录不可用",failure); }
            operation.complete(outcome); return outcome;
        } catch (RuntimeException failure) { operation.completeExceptionally(failure); throw failure; }
    }

    private boolean speechFits(TaskRow task,StepRow step,InputRow input) {
        var result=tasks.candidatesByTask(task.id()).stream().filter(c->Objects.equals(c.stepId(),step.id()) && "AUDIO".equals(c.kind())).findFirst().orElse(null);
        var file=speechTiming!=null ? speechTiming.source(task,step)
                : result==null || result.objectId()==null ? null : storage.object(result.objectId());
        if(file!=null && speechTiming!=null) file=speechTiming.adapt(task,step,file);
        var duration=file==null ? null : file.durationMs();
        if (input!=null && SpeechTimingService.fits(input.durationMs(),duration)) return true;
        if(Thread.currentThread().isInterrupted() || tasks.find(task.id()).map(current->
                Set.of("CANCEL_REQUESTED","CANCELLED").contains(current.status())).orElse(false)) return false;
        String message=SpeechTimingService.message(input==null ? 0 : input.shotNo(),input==null ? 0 : input.durationMs(),duration);
        for (var queued:tasks.steps(task.id())) if ("QUEUED".equals(queued.status()))
            completion.finish(task.id(),queued.id(),"FAILED",null,"AUDIO_TIMING_BLOCKED","配音时长未通过，本步骤未提交，未扣生成积分");
        if (quality!=null) quality.cancelUnused(task.id());
        tasks.updateStatus(task.id(),"PARTIAL","AUDIO_TIMING_BLOCKED",message,clock.instant());
        projectMapper.insertNoticeOnce(task.projectId(),"audio-timing-paused:"+task.id(),message,clock.instant());
        return false;
    }

    private String execute(TaskRow task, StepRow step, InputRow unit, Path workDir) {
        return execute(task,step,unit,workDir,ignored->{});
    }
    private String execute(TaskRow task, StepRow step, InputRow unit, Path workDir,java.util.function.Consumer<Boolean> accepted) {
        Long authId = tasks.taskAuthorization(task.id(), step.stepType()).orElse(null);
        if (unit == null || authId == null) {
            completion.finish(task.id(),step.id(),"FAILED",null,"INPUT_SNAPSHOT_MISSING","该任务缺少已确认的媒体输入，请重新审核后单独重做");
            return "FAILED";
        }
        ModelRow model = catalog.model(billing.authorization(authId).modelConfigId());
        MediaAdapter adapter = adapters.stream().filter(a -> a.supports(model)).findFirst().orElse(null);
        if (adapter == null) {
            completion.finish(task.id(),step.id(),"FAILED",null,"ADAPTER_MISSING","该模型尚未接入供应商适配");
            return "FAILED";
        }
        boolean began="VIDEO".equals(step.stepType())
                ?videoCapacity.begin(task.userId(),task.id(),step.id(),()->interruptedRuns.contains(task.id()))
                :completion.begin(task.id(),step.id());
        if (!began) return "CANCELLED";
        log.info("媒体单位开始 task={} step={} kind={} model={}",task.id(),step.stepNo(),step.stepType(),model.id());
        String providerTaskId = null;
        boolean requestStarted = false;
        try {
            Input input = inputs.input(task.userId(), unit, model, Kind.valueOf(step.stepType()), workDir);
            requestStarted = true;
            MediaAdapter.Submission submission = submit(task,step,adapter,input);
            providerTaskId = submission.providerTaskId();
            if (!completion.submitted(task.id(),step.id(),providerTaskId)) return "CANCELLED";
            accepted.accept(true);
            log.info("媒体单位受理 task={} step={} asynchronous={}",task.id(),step.stepNo(),submission.resultFile()==null);
            Path result = submission.resultFile();
            if (result == null) {
                MediaAdapter.Poll poll = pollUntilDone(adapter, input, submission.providerTaskId(),task.id(),step.id());
                if ("UNKNOWN".equals(poll.status())) {
                    completion.finish(task.id(),step.id(),"UNKNOWN",providerTaskId,
                            poll.errorCode()==null ? "RESULT_UNKNOWN" : poll.errorCode(),poll.error());
                    return "UNKNOWN";
                }
                if (!"SUCCEEDED".equals(poll.status()) || poll.resultFile() == null) {
                    completion.finish(task.id(),step.id(),"FAILED",providerTaskId,
                            poll.errorCode()==null ? "PROVIDER_FAILED" : poll.errorCode(),poll.error());
                    return "FAILED";
                }
                result = poll.resultFile();
            }
            return deliver(task,step,unit.shotNo(),model,result,input.inputImage()) ? "SUCCEEDED" : "CANCELLED";
        } catch (MediaAdapter.UnknownResultException ex) {
            log.warn("生成单位结果未知 task={} step={}：{}", task.id(), step.stepNo(), ex.getMessage());
            completion.finish(task.id(),step.id(),"UNKNOWN",ex.providerTaskId()==null ? providerTaskId : ex.providerTaskId(),
                    ex.errorCode(),ex.getMessage());
            return "UNKNOWN";
        } catch (MediaAdapter.RejectedException ex) {
            completion.finish(task.id(),step.id(),"FAILED",providerTaskId,ex.errorCode(),ex.getMessage());
            return "FAILED";
        } catch (RuntimeException ex) {
            log.warn("生成单位失败 task={} step={}：{}", task.id(), step.stepNo(), ex.getMessage());
            String status=requestStarted ? "UNKNOWN" : "FAILED";
            completion.finish(task.id(),step.id(),status,providerTaskId,
                    requestStarted ? "RESULT_UNKNOWN" : "PROVIDER_FAILED",
                    requestStarted ? "上游请求或本地交付暂未确认，将按原请求核实" : "生成输入或服务配置不可用");
            return status;
        }
    }

    private MediaAdapter.Submission submit(TaskRow task, StepRow step, MediaAdapter adapter, Input input) {
        try {
            return adapter.submit(input);
        } catch (MediaAdapter.RejectedException first) {
            if (!first.retryable() || !"MEDIA_NOT_SUBMITTED".equals(first.errorCode())
                    || input.kind()==Kind.SPEECH || Thread.currentThread().isInterrupted()) throw first;
            try {
                Thread.sleep(Duration.ofSeconds(1));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw first;
            }
            if (interruptedRuns.contains(task.id()) || !completion.claimUnsubmittedRetry(task.id(),step.id())
                    || Thread.currentThread().isInterrupted()) throw first;
            log.info("媒体单位确认未受理，按原单位重试 task={} step={}",task.id(),step.stepNo());
            return adapter.submit(input);
        }
    }

    public void stopStudioVideoSubmissions(long userId,long projectId,long taskId) {
        var task=tasks.find(taskId).filter(row->row.userId()==userId && row.projectId()!=null && row.projectId()==projectId)
                .orElseThrow(com.vimix.common.web.BusinessException::notFound);
        if(task.planVersionId()==null || !plans.isStudio(task.planVersionId()) || task.idempotencyKey()==null
                || !task.idempotencyKey().startsWith("generate:"+task.planVersionId()+":direct-video:")
                || inputMapper.hasDependencies(taskId) || tasks.steps(taskId).stream().anyMatch(step->!"VIDEO".equals(step.stepType())))
            throw new com.vimix.common.web.BusinessException(com.vimix.common.web.ErrorCode.BAD_REQUEST,"该任务不是独立分镜视频批次");
        completion.stopStudioVideoSubmissions(taskId);
    }

    /** 结果入库为 24 小时候选，并按成功单位结算。 */
    private boolean deliver(TaskRow task, StepRow step, int shotNo, ModelRow model, Path result, Path inputImage) {
        log.info("媒体结果文件已取得 task={} step={}，开始统一规格和保存",task.id(),step.stepNo());
        String aspectRatio=inputMapper.find(step.id()).map(InputRow::aspectRatio).orElse("9:16");
        if (frames!=null && !"SPEECH".equals(step.stepType())) result="VIDEO".equals(step.stepType())
                ? inputImage!=null && inputMapper.studioVideoShot(step.id())
                    ? frames.studioVideo(result,inputImage,result.getParent(),"delivery-"+step.id(),aspectRatio)
                    : frames.video(result,result.getParent(),"delivery-"+step.id(),aspectRatio)
                : frames.image(result,result.getParent(),"delivery-"+step.id(),
                        inputMapper.designAspectRatio(step.id()).isEmpty() && Set.of("9:16","16:9").contains(aspectRatio),aspectRatio);
        ObjectRow object = persistCandidate(task.userId(), result, Kind.valueOf(step.stepType()));
        Instant generated = clock.instant();
        boolean accepted=completion.deliver(new CandidateRow(0, task.userId(), task.projectId(), task.id(),
                step.id(), shotNo, "SPEECH".equals(step.stepType()) ? "AUDIO" : step.stepType(),
                "镜头" + shotNo + ("IMAGE".equals(step.stepType()) ? ".png" : "SPEECH".equals(step.stepType()) ? "配音.mp3" : ".mp4"),
                object.id(), "SPEECH".equals(step.stepType()) ? inputMapper.find(step.id()).map(InputRow::prompt).orElse(null) : null, "AVAILABLE", false, model.isDev(), generated,
                generated.plus(Duration.ofHours(properties.candidateTtlHours()))));
        if (!accepted) storage.deleteIfUnreferenced(object.id());
        log.info("媒体交付登记 task={} step={} accepted={}",task.id(),step.stepNo(),accepted);
        return accepted;
    }

    /**
     * 结果未知的单位按原供应商任务继续查询（不重新提交）：成功则补交付并结算，失败则不扣费，
     * 仍无法确认的单位由独立watchdog按期限释放；不重新创建供应商任务。
     */
    public void recoverUnknown() {
        for (StepRow step : inputMapper.closedUnknownSteps(50)) completion.closeReconciled(step.taskId(),step.id());
        for (StepRow step : tasks.unknownMediaSteps(clock.instant().minus(Duration.ofDays(2)), 50)) {
            if (recovering.size()>=2) break;
            if (!recovering.add(step.id())) continue;
            try {
                executor.execute(() -> { try { recoverSafely(step); } finally { recovering.remove(step.id()); } });
            } catch (RuntimeException ex) { recovering.remove(step.id()); log.warn("媒体复查排队失败 step={}",step.id()); }
        }
        for (long taskId:inputMapper.resumableTasks(50)) resume(taskId);
        for (long taskId:inputMapper.resumableDirectVideos(50)) resume(taskId);
        for (long taskId:inputMapper.resumableStudioImages(50)) resume(taskId);
    }

    private void recoverSafely(StepRow step) {
        var handle=new ExecutionHandle();
        executingSteps.put(step.id(),handle);
        try {
            if (completion.expire(step.taskId(),step.id())) return;
            var current=tasks.steps(step.taskId()).stream().filter(s -> s.id()==step.id()).findFirst().orElse(null);
            if (current==null || !"UNKNOWN".equals(current.status())) return;
            recover(current);
        }
        catch (MediaAdapter.UnknownResultException ex) {
            completion.finish(step.taskId(),step.id(),"UNKNOWN",ex.providerTaskId()==null ? step.providerTaskId() : ex.providerTaskId(),
                    ex.errorCode(),ex.getMessage());
            log.warn("未知结果复查仍待完成 step={} code={}",step.id(),ex.errorCode());
        }
        catch (RuntimeException ex) { log.warn("未知结果复查失败 step={}：{}", step.id(), ex.getMessage()); }
        finally {
            handle.close(); executingSteps.remove(step.id(),handle); Thread.interrupted();
            if (inputMapper.hasDependencies(step.taskId())) resume(step.taskId());
        }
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
            completion.closeReconciled(task.id(),step.id());
            return;
        }
        if (step.shotId() == null) return;
        ModelRow model = catalog.model(authorization.modelConfigId());
        MediaAdapter adapter = adapters.stream().filter(a -> a.supports(model)).findFirst().orElse(null);
        InputRow frozen = inputMapper.find(step.id()).orElse(null);
        var shot = frozen == null ? plans.detail(task.userId(), task.planVersionId()).shots().stream()
                .filter(s -> s.id() == step.shotId()).findFirst().orElse(null) : null;
        if (adapter == null || (frozen == null && shot == null)) return;
        Path workDir = properties.dataPath().resolve("temporary").resolve("recovery").resolve(String.valueOf(step.id()));
        if (frames!=null) workDir=workDir.resolve(java.util.UUID.randomUUID().toString());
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
                    if (deliver(task,step,frozen==null ? shot.shotNo() : frozen.shotNo(),model,poll.resultFile(),input.inputImage())) {
                        log.info("未知结果已确认交付 task={} step={}", task.id(), step.stepNo());
                    }
                }
                case "FAILED" -> {
                    completion.finish(task.id(),step.id(),"FAILED",step.providerTaskId(),
                            poll.errorCode()==null ? "PROVIDER_FAILED" : poll.errorCode(),poll.error());
                }
                default -> {
                    if (MediaDeliveryProgress.downloading(poll.errorCode()))
                        completion.finish(task.id(),step.id(),"UNKNOWN",step.providerTaskId(),poll.errorCode(),poll.error());
                    return; // 仍在运行或仍不明：保留待核
                }
            }
            completion.complete(task.id());
        } catch (IOException ex) {
            log.warn("复查工作目录不可用 step={}", step.id());
        } finally {
            deleteQuietly(workDir);
        }
    }

    private MediaAdapter.Poll pollUntilDone(MediaAdapter adapter, Input input, String providerTaskId,long taskId,long stepId) {
        Instant started=tasks.steps(taskId).stream().filter(s -> s.id()==stepId).map(StepRow::startedAt)
                .filter(java.util.Objects::nonNull).findFirst().orElse(clock.instant());
        Instant deadline = started.plus(POLL_LIMIT);
        long delay = 3000;
        String lastState = null;
        int attempt = 0;
        var polling = new MediaPollRecovery(providerTaskId);
        while (clock.instant().isBefore(deadline)) {
            if (tasks.steps(taskId).stream().noneMatch(s -> s.id()==stepId && Set.of("RUNNING","UNKNOWN").contains(s.status()))) {
                return new MediaAdapter.Poll("UNKNOWN",null,"该生成单位已经结束");
            }
            MediaAdapter.Poll poll = polling.poll(adapter, input);
            attempt++;
            if (!java.util.Objects.equals(lastState,poll.status()) || poll.errorCode()!=null) {
                log.info("媒体查询 task={} stepId={} attempt={} status={} code={}",taskId,stepId,attempt,poll.status(),poll.errorCode());
                lastState=poll.status();
            }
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
            MediaKind expected = kind == Kind.IMAGE ? MediaKind.IMAGE : kind==Kind.SPEECH ? MediaKind.AUDIO : MediaKind.VIDEO;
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
