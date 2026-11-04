package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationLateRecoveryMapper.RecoveryRow;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.media.MediaAdapter;
import com.vimix.workbench.service.media.VideoFramePreparation;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 用户主动核实已经免除费用的原请求。没有 submit、账务授权或任务推进路径。 */
@Service
public class GenerationLateRecoveryService {
    private static final Logger log=LoggerFactory.getLogger(GenerationLateRecoveryService.class);
    private static final Duration LEASE=Duration.ofMinutes(10);
    public record Item(int stepNo,String status,Long candidateId,String message,Instant retrievedAt,Instant expiresAt) {}
    public record Result(long taskId,List<Item> items) {}
    private record Claim(StepRow step,String token,Item existing) {}
    private final TaskMapper tasks;
    private final ProjectMapper projects;
    private final GenerationInputMapper inputs;
    private final GenerationContinuationMapper continuations;
    private final GenerationLateRecoveryMapper recoveries;
    private final ModelCatalogService catalog;
    private final List<MediaAdapter> adapters;
    private final VideoFramePreparation frames;
    private final StorageService storage;
    private final VimixProperties properties;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final ScheduledThreadPoolExecutor heartbeat=new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("late-recovery-lease-").factory());

    public GenerationLateRecoveryService(TaskMapper tasks,ProjectMapper projects,GenerationInputMapper inputs,
            GenerationContinuationMapper continuations,GenerationLateRecoveryMapper recoveries,ModelCatalogService catalog,
            List<MediaAdapter> adapters,VideoFramePreparation frames,StorageService storage,VimixProperties properties,
            TransactionTemplate transactions,Clock clock) {
        this.tasks=tasks; this.projects=projects; this.inputs=inputs; this.continuations=continuations;
        this.recoveries=recoveries; this.catalog=catalog; this.adapters=adapters; this.frames=frames;
        this.storage=storage; this.properties=properties; this.transactions=transactions; this.clock=clock;
        heartbeat.setRemoveOnCancelPolicy(true);
    }

    public Result recover(long userId,long taskId) {
        TaskRow task=owned(userId,taskId);
        List<Claim> claims=transactions.execute(tx -> {
            lockProject(task);
            TaskRow current=owned(userId,taskId);
            requireTerminal(current);
            requireNoChild(taskId);
            List<StepRow> eligible=tasks.steps(taskId).stream().filter(GenerationLateRecoveryService::eligible).toList();
            if (eligible.isEmpty()) throw new BusinessException(ErrorCode.BAD_REQUEST,"该任务没有可按原请求找回的超时结果");
            List<Claim> result=new ArrayList<>();
            for (StepRow step:eligible) {
                var old=recoveries.find(step.id()).orElse(null);
                if (old!=null && old.candidateId()!=null) { result.add(new Claim(step,null,item(step,old))); continue; }
                if (old!=null && active(old,clock.instant())) {
                    result.add(new Claim(step,null,new Item(step.stepNo(),"CHECKING",null,"正在核实原请求，请稍候刷新",null,null))); continue;
                }
                if (!recoveries.waived(userId,taskId,step.id())) {
                    result.add(new Claim(step,null,new Item(step.stepNo(),"UNAVAILABLE",null,"原单位尚未完成费用释放，不能通过此入口找回",null,null))); continue;
                }
                if (inputs.find(step.id()).isEmpty()) {
                    result.add(new Claim(step,null,new Item(step.stepNo(),"UNAVAILABLE",null,"旧任务缺少冻结模型输入，无法安全核实",null,null))); continue;
                }
                String token=UUID.randomUUID().toString(); Instant now=clock.instant();
                recoveries.claim(userId,taskId,step.id(),token,now.plus(LEASE),now);
                result.add(new Claim(step,token,null));
            }
            return result;
        });
        var lease=heartbeat.scheduleAtFixedRate(()->renewClaims(task,claims),30,30,TimeUnit.SECONDS);
        try {
            List<Item> result=new ArrayList<>();
            for (Claim claim:claims) result.add(claim.existing()!=null ? claim.existing() : retrieve(task,claim));
            return new Result(taskId,List.copyOf(result));
        } finally { lease.cancel(false); }
    }

    /** 网络/规格处理在事务外；进程存活时续租整个批次，避免后排步骤租约先于下载失效。 */
    private void renewClaims(TaskRow task,List<Claim> claims) {
        try {
            transactions.executeWithoutResult(tx->{
                lockProject(task);
                if (continuations.next(task.id()).isPresent()) return;
                Instant until=clock.instant().plus(LEASE);
                for (Claim claim:claims) if (claim.token()!=null) recoveries.renew(claim.step().id(),claim.token(),until);
            });
        } catch (RuntimeException failure) {
            log.warn("媒体主动找回租约更新未完成 task={} failureType={}",task.id(),failure.getClass().getSimpleName());
        }
    }

    @jakarta.annotation.PreDestroy
    public void close() { heartbeat.shutdownNow(); }

    private Item retrieve(TaskRow task,Claim claim) {
        StepRow step=claim.step();
        Path dir=properties.dataPath().resolve("temporary").resolve("late-recovery")
                .resolve(Long.toString(step.id())).resolve(claim.token());
        StorageService.Staged staged=null;
        long started=System.nanoTime();
        try {
            var frozen=inputs.find(step.id()).orElseThrow(BusinessException::notFound);
            var model=catalog.model(frozen.modelId());
            var adapter=adapters.stream().filter(a->a.supports(model)).findFirst()
                    .orElseThrow(()->new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED,"原模型的查询协议不可用"));
            Files.createDirectories(dir);
            // 查询不依赖已过期的首帧、参考素材，也不重新上传或提交生成。
            var input=new MediaAdapter.Input(model,MediaAdapter.Kind.valueOf(step.stepType()),frozen.prompt(),
                    frozen.durationMs(),null,null,List.of(),frozen.aspectRatio(),dir);
            log.info("媒体主动找回开始 task={} step={} model={}",task.id(),step.stepNo(),model.id());
            var poll=adapter.poll(input,step.providerTaskId());
            log.info("媒体主动找回查询完成 task={} step={} status={} elapsedMs={}",task.id(),step.stepNo(),poll.status(),elapsed(started));
            if (!"SUCCEEDED".equals(poll.status()) || poll.resultFile()==null) {
                if (MediaDeliveryProgress.downloading(poll.errorCode())) {
                    return finish(task,claim,"UNKNOWN",downloadPendingMessage(step.stepType()));
                }
                String status=Set.of("RUNNING","FAILED").contains(poll.status()) ? poll.status() : "UNKNOWN";
                String message=switch(status) {
                    case "RUNNING" -> "原请求仍在处理中，暂时没有可取回结果；未新增扣费";
                    case "FAILED" -> "上游返回原请求失败，未取得结果；未新增扣费";
                    default -> "原请求结果暂无法确认，可稍后再核实；未新增扣费";
                };
                return finish(task,claim,status,message);
            }
            Path file;
            if ("VIDEO".equals(step.stepType())) {
                if (inputs.studioVideoShot(step.id()) && "IMAGE".equals(frozen.inputKind()) && frozen.inputObjectId()!=null) {
                    var object=storage.object(frozen.inputObjectId());
                    if (object.ownerUserId()!=task.userId() || !"IMAGE".equals(object.kind().name()) || !storage.exists(object))
                        return finish(task,claim,"UNAVAILABLE","原首帧已不可用，无法核验视频开头。未新增扣费");
                    Path opening=frames.videoImage(storage.path(object),dir,"frozen-opening",frozen.aspectRatio());
                    file=frames.studioVideo(poll.resultFile(),opening,dir,"recovered",frozen.aspectRatio());
                } else file=frames.video(poll.resultFile(),dir,"recovered",frozen.aspectRatio());
            } else {
                file=frames.image(poll.resultFile(),dir,"recovered",inputs.designAspectRatio(step.id()).isEmpty()
                        && Set.of("9:16","16:9").contains(frozen.aspectRatio()),frozen.aspectRatio());
            }
            log.info("媒体主动找回规格处理完成 task={} step={} elapsedMs={}",task.id(),step.stepNo(),elapsed(started));
            try (var in=Files.newInputStream(file)) { staged=storage.stage(in,2L*1024*1024*1024); }
            if (!staged.probe().kind().name().equals(step.stepType())) throw new IllegalStateException("结果文件类型不匹配");
            StorageService.Staged ready=staged;
            Item result=transactions.execute(tx -> {
                lockProject(task); requireNoChild(task.id()); requireTerminal(owned(task.userId(),task.id()));
                RecoveryRow row=recoveries.find(step.id()).orElseThrow(BusinessException::notFound);
                if (!Objects.equals(row.claimToken(),claim.token()) || !"CHECKING".equals(row.state())) return item(step,row);
                // 只有最终拿到项目锁且仍持有 claim 的请求可建立候选，原步骤/账单不更新。
                var object=storage.commitTransactional(task.userId(),Scope.TEMPORARY,ready);
                Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
                Instant expires=now.plus(Duration.ofHours(Math.min(24,Math.max(1,properties.candidateTtlHours()))));
                GeneratedId id=new GeneratedId();
                tasks.insertCandidate(id,new CandidateRow(0,task.userId(),task.projectId(),task.id(),step.id(),frozen.shotNo(),
                        step.stepType(),"找回的镜头"+frozen.shotNo()+("IMAGE".equals(step.stepType()) ? ".png" : ".mp4"),
                        object.id(),null,"AVAILABLE",false,task.isDev(),now,expires));
                String message="已找回原请求结果，未新增扣费；保留期从本次取回时间计算，上游未提供完成时间";
                if (recoveries.finish(step.id(),claim.token(),"RECOVERED",id.value(),now,now,message)!=1)
                    throw new IllegalStateException("找回操作已被其他请求接管");
                return new Item(step.stepNo(),"RECOVERED",id.value(),message,now,expires);
            });
            log.info("媒体主动找回登记完成 task={} step={} status={} elapsedMs={}",task.id(),step.stepNo(),result.status(),elapsed(started));
            return result;
        } catch (Exception failure) {
            log.warn("媒体主动找回未完成 task={} step={} failureType={} elapsedMs={}",task.id(),step.stepNo(),failure.getClass().getSimpleName(),elapsed(started));
            if (failure instanceof MediaAdapter.UnknownResultException unknown && MediaDeliveryProgress.downloading(unknown.errorCode()))
                return finish(task,claim,"UNKNOWN",downloadPendingMessage(step.stepType()));
            return finish(task,claim,"UNKNOWN","核实或下载暂未完成，可稍后重试原请求；未新增扣费");
        } finally {
            if (staged!=null) storage.discard(staged.path());
            try (var paths=Files.walk(dir)) { paths.sorted(Comparator.reverseOrder()).forEach(storage::discard); }
            catch (java.io.IOException ignored) { }
        }
    }

    private static String downloadPendingMessage(String type) {
        return "上游已完成，但"+("IMAGE".equals(type) ? "图片" : "视频")+"文件尚未取回；可按原请求稍后重试下载，不重新生成，未新增扣费";
    }

    private Item finish(TaskRow task,Claim claim,String state,String message) {
        return transactions.execute(tx -> {
            lockProject(task);
            var row=recoveries.find(claim.step().id()).orElse(null);
            if (row==null) return new Item(claim.step().stepNo(),"UNAVAILABLE",null,"原任务已不可用",null,null);
            if (!Objects.equals(row.claimToken(),claim.token()) || !"CHECKING".equals(row.state())) return item(claim.step(),row);
            recoveries.finish(claim.step().id(),claim.token(),state,null,null,clock.instant(),message);
            return new Item(claim.step().stepNo(),state,null,message,null,null);
        });
    }
    private Item item(StepRow step,RecoveryRow row) {
        var candidate=row.candidateId()==null ? null : tasks.candidate(row.userId(),row.candidateId()).orElse(null);
        boolean available=candidate!=null && ("SAVED".equals(candidate.status())
                || "AVAILABLE".equals(candidate.status()) && candidate.expiresAt().isAfter(clock.instant()));
        String status=row.candidateId()!=null ? available ? "RECOVERED" : "UNAVAILABLE" : row.state();
        String message=row.candidateId()!=null && !available ? "此前已找回的结果已移除或过期，不会重复取回或延长保留期" : row.message();
        return new Item(step.stepNo(),status,row.candidateId(),message,row.retrievedAt(),candidate==null ? null : candidate.expiresAt());
    }
    private TaskRow owned(long userId,long taskId) {
        return tasks.find(taskId).filter(t->t.userId()==userId && t.projectId()!=null && t.planVersionId()!=null)
                .orElseThrow(BusinessException::notFound);
    }
    private void lockProject(TaskRow task) {
        projects.lock(task.projectId()).filter(p->p.userId()==task.userId()).orElseThrow(BusinessException::notFound);
    }
    private void requireNoChild(long taskId) {
        if (continuations.next(taskId).isPresent()) throw new BusinessException(ErrorCode.VERSION_CONFLICT,"已创建后续任务，请查看后续任务，不能重复找回原结果");
    }
    private void requireTerminal(TaskRow task) {
        if (!Set.of("FAILED","PARTIAL","CANCELLED").contains(task.status())
                || tasks.steps(task.id()).stream().anyMatch(s->!Set.of("SUCCEEDED","FAILED","CANCELLED").contains(s.status())))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"原任务仍在执行或核实，请先等待原任务结束");
    }
    public static boolean eligible(StepRow step) {
        return Set.of("IMAGE","VIDEO").contains(step.stepType()) && "FAILED".equals(step.status())
                && "MEDIA_RECONCILIATION_EXPIRED".equals(step.errorCode()) && step.providerTaskId()!=null && !step.providerTaskId().isBlank();
    }
    public static boolean active(RecoveryRow row,Instant now) {
        return "CHECKING".equals(row.state()) && row.leaseUntil()!=null && row.leaseUntil().isAfter(now);
    }
    private static long elapsed(long started) { return (System.nanoTime()-started)/1_000_000; }
}
