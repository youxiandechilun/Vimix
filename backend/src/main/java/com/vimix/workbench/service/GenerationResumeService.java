package com.vimix.workbench.service;

import com.vimix.asset.service.StorageService;
import com.vimix.common.web.*;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.GenerationPlanner.*;
import com.vimix.workbench.service.media.MediaReferencePolicy;
import java.time.Clock;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 明确确认后继续原自动链：成功结果共享原文件，只有未交付单位取得新的授权。 */
@Service
public class GenerationResumeService {
    public record Request(String idempotencyKey, Long expectedTotalMicro, ReviewQuote expectedReview) {
        public Request(String idempotencyKey,Long expectedTotalMicro) { this(idempotencyKey,expectedTotalMicro,null); }
    }
    private record Prepared(TaskRow source, String mode, List<StepRow> steps, Map<Long, InputRow> inputs,
            Map<Long, CandidateRow> reused, Set<Long> reviewReused, Map<Long,GenerationQualityMapper.Row> approvedReused, Quote quote) {}
    private final TaskMapper tasks;
    private final ProjectMapper projects;
    private final GenerationReviewMapper review;
    private final GenerationInputMapper inputs;
    private final GenerationContinuationMapper continuations;
    private final AutomaticVideoMapper automatic;
    private final GenerationPlanner planner;
    private final BillingService billing;
    private final TaskCreationService creation;
    private final GenerationRunner runner;
    private final StorageService storage;
    private final ModelCatalogService catalog;
    private final CandidateMediaAccess media;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GenerationLateRecoveryMapper lateRecoveries;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GenerationQualityMapper quality;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SpeechTimingService speechTiming;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SourceAudioStrategy sourceAudio;

    public GenerationResumeService(TaskMapper tasks, ProjectMapper projects, GenerationReviewMapper review,
            GenerationInputMapper inputs, GenerationContinuationMapper continuations, AutomaticVideoMapper automatic,
            GenerationPlanner planner, BillingService billing, TaskCreationService creation, GenerationRunner runner,
            StorageService storage, ModelCatalogService catalog, CandidateMediaAccess media, TransactionTemplate transactions, JsonMapper json, Clock clock) {
        this.tasks=tasks; this.projects=projects; this.review=review; this.inputs=inputs; this.continuations=continuations;
        this.automatic=automatic; this.planner=planner; this.billing=billing; this.creation=creation; this.runner=runner;
        this.storage=storage; this.catalog=catalog; this.media=media; this.transactions=transactions; this.json=json; this.clock=clock;
    }

    public Quote quote(long userId, long taskId) { return prepare(userId, taskId).quote(); }

    public TaskRow resume(long userId, long taskId, Request request) {
        owned(userId, taskId);
        var existing=continuations.next(taskId);
        if (existing.isPresent()) return owned(userId, existing.get());
        if (request.idempotencyKey()==null || request.idempotencyKey().isBlank() || request.idempotencyKey().length()>80)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"缺少有效的继续生成提交标识");
        Prepared prepared=prepare(userId, taskId);
        Quote quote=prepared.quote();
        if (!quote.blockers().isEmpty()) throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED,String.join("；",quote.blockers()),quote);
        if (request.expectedTotalMicro()==null || request.expectedTotalMicro()!=quote.totalMicro())
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"未交付数量或价格已变化，请重新确认",quote);
        if (!Objects.equals(request.expectedReview(),quote.review()))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"内容验收授权已变化，请重新确认",quote);
        String key="generation-resume:"+taskId+":"+digest(request.idempotencyKey());
        List<AuthorizationRow> authorizations=new ArrayList<>();
        Map<Integer,AuthorizationRow> reviewAuths=new LinkedHashMap<>();
        TaskRow result;
        try {
            for (QuoteLine line:quote.lines()) {
                var authorization=billing.authorize(new AuthorizationRequest(userId,
                    key+":"+line.kind(),"SPEECH".equals(line.kind()) ? "SPEECH" : "GENERATION",prepared.source().projectId(),null,prepared.source().planVersionId(),
                    line.modelId(),line.priceVersionId(),line.subtotalMicro(),line.units(),line.unitPriceMicro(),line.isDev()));
                authorizations.add(authorization);
                if ("SETTLED".equals(authorization.status()) || "RELEASED".equals(authorization.status())) {
                    var next=continuations.next(taskId);
                    if (next.isPresent()) {
                        var child=owned(userId,next.get());
                        if (!key.equals(child.idempotencyKey())) authorizations.forEach(a->billing.releaseUnused(a.id()));
                        return child;
                    }
                    throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"上次继续确认已结束，请重新确认报价");
                }
            }
            if (quote.review()!=null) {
                if (quality==null) throw new IllegalStateException("内容验收配置不可用");
                var q=quote.review();
                for (var unit:quote.units()) if ("VIDEO".equals(unit.stepType()))
                    reviewAuths.put(unit.stepNo(),billing.authorize(new AuthorizationRequest(userId,key+":review:"+unit.stepNo(),
                            "VIDEO_REVIEW",prepared.source().projectId(),null,prepared.source().planVersionId(),q.modelId(),q.priceVersionId(),
                            q.unitBudgetMicro(),0,0,q.isDev())));
                for (var step:prepared.steps()) if (prepared.reviewReused().contains(step.id()))
                    reviewAuths.put(step.stepNo(),billing.authorize(new AuthorizationRequest(userId,key+":review:"+step.stepNo(),
                            "VIDEO_REVIEW",prepared.source().projectId(),null,prepared.source().planVersionId(),q.modelId(),q.priceVersionId(),
                            q.unitBudgetMicro(),0,0,q.isDev())));
            }
            result=transactions.execute(tx -> {
                TaskRow source=prepared.source();
                projects.lock(source.projectId()).filter(p->p.userId()==userId).orElseThrow(BusinessException::notFound);
                review.lockPlan(source.planVersionId()).orElseThrow(BusinessException::notFound);
                var next=continuations.next(taskId);
                if (next.isPresent()) return owned(userId,next.get());
                // 找回下载期间不允许收费续跑抢先建立 child；完成找回后旧报价也必须重新确认。
                Prepared latest=prepare(userId,taskId);
                if (!sameRecoveryAndQuote(prepared,latest))
                    throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"原请求结果或未交付数量已变化，请重新确认继续报价",latest.quote());
                guardOtherGeneration(userId,source.projectId());
                // 项目锁与提交/取消共用；最终再次验证冻结源任务，未知单位绝不重新请求。
                TaskRow locked=tasks.lockTask(taskId).orElseThrow(BusinessException::notFound);
                requireTerminal(locked,tasks.lockSteps(taskId));
                var now=clock.instant();
                GeneratedId target=new GeneratedId();
                boolean dev=source.isDev() && quote.lines().stream().allMatch(QuoteLine::isDev);
                String status=quote.units().isEmpty() && prepared.reviewReused().isEmpty() ? "SUCCEEDED" : "QUEUED";
                creation.create(target,new TaskRow(0,userId,source.projectId(),null,"GENERATE",status,key,
                        source.planVersionId(),null,null,null,null,prepared.reused().size(),prepared.steps().size(),
                        null,null,null,null,dev,now,now),now);
                for (int i=0;i<quote.lines().size();i++) tasks.insertTaskAuthorization(target.value(),quote.lines().get(i).kind(),authorizations.get(i).id());
                Map<Long,Long> mapped=new HashMap<>();
                for (StepRow step:prepared.steps()) {
                    InputRow frozen=prepared.inputs().get(step.id());
                    GeneratedId id=new GeneratedId();
                    tasks.insertStep(id,target.value(),step.stepNo(),step.stepType(),step.shotId(),"model:"+frozen.modelId());
                    boolean reuse=prepared.reused().containsKey(step.id());
                    Long dependency=frozen.sourceStepId()==null ? null : mapped.get(frozen.sourceStepId());
                    if (frozen.sourceStepId()!=null && dependency==null) throw new BusinessException(ErrorCode.VERSION_CONFLICT,"原任务的分段依赖不完整");
                    String nextPrompt=!reuse && "VIDEO".equals(step.stepType()) && "PREVIOUS_VIDEO_LAST_FRAME".equals(frozen.inputMode())
                            ? VideoPromptCompiler.continuationPrompt(frozen.prompt()) : frozen.prompt();
                    inputs.insert(new InputRow(id.value(),frozen.stage(),frozen.modelId(),nextPrompt,frozen.durationMs(),frozen.shotNo(),
                            reuse && quote.review()!=null ? frozen.inputObjectId() : reuse || dependency!=null ? null : frozen.inputObjectId(),
                            reuse && quote.review()!=null ? frozen.inputKind() : reuse || dependency!=null ? null : frozen.inputKind(),
                            reuse || dependency!=null ? null : frozen.sourceCandidateId(),reuse && quote.review()==null ? "[]" : frozen.referenceObjectIds(),
                            now,dependency,frozen.inputMode(),frozen.aspectRatio(),frozen.executionJson()));
                    if ((!reuse || prepared.reviewReused().contains(step.id())) && "VIDEO".equals(step.stepType()) && quote.review()!=null) {
                        var auth=reviewAuths.get(step.stepNo());
                        quality.insert(new GenerationQualityMapper.Row(id.value(),target.value(),userId,auth.id(),quote.review().modelId(),
                                json.writeValueAsString(quote.review()),null,"PENDING",null,now,now));
                    }
                    var approved=prepared.approvedReused().get(step.id());
                    if (approved!=null) {
                        // 不复用旧验收子任务ID（唯一键），保留已核验内容、原授权与人工/代理取舍状态。
                        quality.insert(new GenerationQualityMapper.Row(id.value(),target.value(),userId,approved.authorizationId(),approved.modelId(),
                                approved.policyJson(),null,approved.state(),approved.reportJson(),now,now));
                    }
                    mapped.put(step.id(),id.value());
                    if (reuse) {
                        CandidateRow candidate=prepared.reused().get(step.id());
                        // 确认过程中可能被用户丢弃或过期，复查后才能沿用，不延长原保留期限。
                        var current=tasks.lockCandidate(userId,candidate.id()).orElseThrow(BusinessException::notFound);
                        var object=requireCandidate(current,step);
                        tasks.updateStep(id.value(),"SUCCEEDED",null,"REUSED_RESULT","沿用已生成结果，不重复计费",now);
                        GeneratedId copied=new GeneratedId();
                        tasks.insertCandidate(copied,new CandidateRow(0,userId,source.projectId(),target.value(),id.value(),
                                current.shotNo(),current.kind(),current.title(),object.id(),current.textContent(),current.status(),false,
                                current.isDev(),current.generatedAt(),current.expiresAt()));
                        if ("SAVED".equals(current.status())) continuations.reusedCandidate(copied.value(),media.savedSource(userId,current.id()));
                    }
                }
                automatic.insert(target.value(),userId,source.projectId(),source.planVersionId(),prepared.mode(),now);
                if(sourceAudio!=null&&sourceAudio.frozen(source))sourceAudio.inherit(source,tasks.find(target.value()).orElseThrow());
                continuations.insert(taskId,target.value(),now);
                GeneratedId message=new GeneratedId();
                projects.insertMessage(message,source.projectId(),"AGENT","TASK",
                        "继续生成：沿用 "+prepared.reused().size()+" 个已完成结果，仅重新生成 "+quote.units().size()+" 个未交付单位，完成后自动拼接。",
                        json.writeValueAsString(new GenerationService.TaskCard(target.value())),null,"DONE",now);
                tasks.link(target.value(),message.value(),null,null,null,now);
                projects.updateStatus(source.projectId(),"GENERATING",now);
                return tasks.find(target.value()).orElseThrow();
            });
        } catch (RuntimeException failure) {
            authorizations.forEach(a->billing.releaseUnused(a.id()));
            reviewAuths.values().forEach(a->billing.releaseUnused(a.id()));
            if (failure instanceof BusinessException business && business.code()==ErrorCode.CREDIT_INSUFFICIENT)
                throw new BusinessException(ErrorCode.CREDIT_INSUFFICIENT,"积分不足",
                        new BillingService.Shortfall(quote.availableMicro(),quote.totalMicro(),quote.shortfallMicro()));
            throw failure;
        }
        if (!key.equals(result.idempotencyKey())) {
            authorizations.forEach(a->billing.releaseUnused(a.id()));
            reviewAuths.values().forEach(a->billing.releaseUnused(a.id()));
        }
        if ("QUEUED".equals(result.status())) runner.start(result.id());
        return result;
    }

    private Prepared prepare(long userId,long taskId) {
        TaskRow source=owned(userId,taskId);
        if (continuations.next(taskId).isPresent()) throw new BusinessException(ErrorCode.TASK_ALREADY_SUBMITTED,"该任务已经继续，请查看后续任务");
        if (lateRecoveries!=null && lateRecoveries.checking(taskId,clock.instant()))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"正在核实并找回原请求结果，请完成后再确认继续生成");
        guardOtherGeneration(userId,source.projectId());
        var run=automatic.find(taskId).orElseThrow(()->new BusinessException(ErrorCode.BAD_REQUEST,"该任务不是可继续的自动成片任务"));
        if ("SUCCEEDED".equals(source.status()) && !"FAILED".equals(run.state()))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"自动成片已完成或仍在合成，请查看原任务");
        List<StepRow> steps=tasks.steps(taskId).stream().sorted(Comparator.comparingInt(StepRow::stepNo)).toList();
        requireTerminal(source,steps);
        Map<Long,InputRow> frozen=new LinkedHashMap<>();
        Map<Long,CandidateRow> reused=new HashMap<>();
        Set<Long> reviewReused=new HashSet<>();
        Map<Long,GenerationQualityMapper.Row> approvedReused=new HashMap<>();
        List<UnitPlan> missing=new ArrayList<>();
        List<String> blockers=new ArrayList<>();
        if ("AUDIO_TIMING_BLOCKED".equals(source.errorCode()) && (speechTiming==null || !speechTiming.canAutoResume(source)))
            blockers.add("配音长度不适合原镜头，请调整时长或语速并保存新方案；已交付结果与冻结时码保留，不能按旧时码直接续跑视频");
        var qualityRows=quality==null ? List.<GenerationQualityMapper.Row>of() : quality.byTask(taskId);
        if (qualityRows.stream().anyMatch(r->"REWORK".equals(r.state())))
            blockers.add("有片段内容验收未通过，请查看验收意见；修改方案重新生成，或试听预览后明确接受该片段再继续");
        Map<String,Long> models=new HashMap<>();
        var candidates=tasks.candidatesByTask(taskId);
        Map<Long,Long> recovered=new HashMap<>();
        if (lateRecoveries!=null) lateRecoveries.byTask(taskId).stream()
                .filter(r->r.userId()==userId && "RECOVERED".equals(r.state()) && r.candidateId()!=null)
                .forEach(r->recovered.put(r.stepId(),r.candidateId()));
        for (StepRow step:steps) {
            InputRow row=inputs.find(step.id()).orElseThrow(()->new BusinessException(ErrorCode.BAD_REQUEST,"旧任务缺少冻结输入，无法安全继续，请创建新方案"));
            frozen.put(step.id(),row);
            if ("SUCCEEDED".equals(step.status()) || recovered.containsKey(step.id())) {
                CandidateRow candidate=candidates.stream().filter(c->c.userId()==userId && c.projectId()==source.projectId()
                        && Objects.equals(c.stepId(),step.id())
                        && (!recovered.containsKey(step.id()) || c.id()==recovered.get(step.id()))).findFirst()
                        .orElseThrow(()->new BusinessException(ErrorCode.BAD_REQUEST,"已生成结果已不可用，请先恢复结果或创建新方案"));
                requireCandidate(candidate,step); reused.put(step.id(),candidate);
                // 迟到找回只证明文件交付，不能沿用已取消或尚未完成的内容验收。
                if ("VIDEO".equals(step.stepType())) {
                    var approved=approvedReview(source,step,candidate);
                    if (approved!=null) approvedReused.put(step.id(),approved);
                    else if (!qualityRows.isEmpty()) reviewReused.add(step.id());
                }
                continue;
            }
            Long previous=models.putIfAbsent(step.stepType(),row.modelId());
            if (previous!=null && previous!=row.modelId()) throw new BusinessException(ErrorCode.BAD_REQUEST,"原任务使用多个同类模型，暂不能一起继续");
            if (row.sourceStepId()==null && row.inputObjectId()!=null) requireObject(userId,row.inputObjectId());
            Long[] refs=json.readValue(row.referenceObjectIds(),Long[].class);
            for (long id:refs) requireObject(userId,id);
            var model=catalog.model(row.modelId());
            int limit="IMAGE".equals(step.stepType()) ? MediaReferencePolicy.imageInputs(model.protocol()) : MediaReferencePolicy.videoReferences(model.protocol());
            int count=refs.length+("IMAGE".equals(step.stepType()) && (row.inputObjectId()!=null || row.sourceStepId()!=null) ? 1 : 0);
            if (count>limit) blockers.add("镜头 "+row.shotNo()+" 的冻结参考图超过当前协议上限，请创建新方案");
            String method="SPEECH".equals(step.stepType()) ? "TEXT_TO_SPEECH" : "IMAGE".equals(step.stepType())
                    ? row.inputObjectId()==null && row.sourceStepId()==null ? "TEXT_TO_IMAGE" : "IMAGE_EDIT" : "IMAGE_TO_VIDEO";
            String prompt="VIDEO".equals(step.stepType()) && "PREVIOUS_VIDEO_LAST_FRAME".equals(row.inputMode())
                    ? VideoPromptCompiler.continuationPrompt(row.prompt()) : row.prompt();
            missing.add(new UnitPlan(step.stepNo(),step.stepType(),step.shotId(),row.shotNo(),method,null,false,prompt,
                    row.durationMs(),List.of(),row.sourceCandidateId(),null,row.inputMode(),row.executionJson()));
        }
        Quote quote=reviewReused.isEmpty()
                ? planner.quoteRetry(userId,source.planVersionId(),missing,models.get("IMAGE"),models.get("VIDEO"),models.get("SPEECH"),run.mode(),blockers,!qualityRows.isEmpty())
                : planner.quoteRetry(userId,source.planVersionId(),missing,models.get("IMAGE"),models.get("VIDEO"),models.get("SPEECH"),run.mode(),blockers,true,reviewReused.size());
        return new Prepared(source,run.mode(),steps,frozen,reused,Set.copyOf(reviewReused),Map.copyOf(approvedReused),quote);
    }

    /** 兼容旧续跑未复制验收行的链；只接受同用户、项目、方案且实际文件完全相同的前代证明。 */
    private GenerationQualityMapper.Row approvedReview(TaskRow source,StepRow step,CandidateRow candidate) {
        if (quality==null) return null;
        String hash=media.resolve(source.userId(),candidate.id()).sha256();
        TaskRow current=source; Set<Long> visited=new HashSet<>();
        for (int depth=0;depth<100 && visited.add(current.id());depth++) {
            var oldStep=tasks.steps(current.id()).stream().filter(s->s.stepNo()==step.stepNo() && "VIDEO".equals(s.stepType())).findFirst().orElse(null);
            if (oldStep==null) return null;
            var row=quality.byTask(current.id()).stream().filter(r->r.stepId()==oldStep.id()).findFirst().orElse(null);
            if (row!=null) {
                if (!Set.of("PASS","ACCEPTED").contains(row.state())) return null;
                boolean same=tasks.candidatesByTask(current.id()).stream().filter(c->Objects.equals(c.stepId(),oldStep.id()) && c.objectId()!=null)
                        .anyMatch(c->{try{return hash.equals(storage.object(c.objectId()).sha256());}catch(BusinessException missing){return false;}});
                return same ? row : null;
            }
            var previous=continuations.previous(current.id());
            if (previous.isEmpty()) return null;
            var parent=tasks.find(previous.get()).orElse(null);
            if (parent==null || parent.userId()!=source.userId() || !Objects.equals(parent.projectId(),source.projectId())
                    || !Objects.equals(parent.planVersionId(),source.planVersionId())) return null;
            current=parent;
        }
        return null;
    }

    private TaskRow owned(long userId,long id) {
        return tasks.find(id).filter(t->t.userId()==userId && t.projectId()!=null && t.planVersionId()!=null).orElseThrow(BusinessException::notFound);
    }
    private void guardOtherGeneration(long userId,long projectId) {
        if (projects.hasActiveMediaGeneration(userId,projectId))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"项目中仍有生成或合成任务，请先查看原任务，避免重复生成");
    }
    private static void requireTerminal(TaskRow task,List<StepRow> steps) {
        if (!Set.of("FAILED","PARTIAL","CANCELLED","SUCCEEDED").contains(task.status()) || steps.isEmpty()
                || steps.stream().anyMatch(s->!Set.of("SUCCEEDED","FAILED","CANCELLED").contains(s.status())))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"原任务仍在执行或核实，请先查看原请求结果，不要重复提交");
    }
    private com.vimix.asset.model.StorageRows.ObjectRow requireCandidate(CandidateRow candidate,StepRow step) {
        if (!candidate.kind().equals("SPEECH".equals(step.stepType()) ? "AUDIO" : step.stepType()) || candidate.objectId()==null
                || !("SAVED".equals(candidate.status()) || "AVAILABLE".equals(candidate.status()) && candidate.expiresAt().isAfter(clock.instant())))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"已生成结果已过期或移除，请先恢复结果或创建新方案");
        var object=media.resolve(candidate.userId(),candidate.id());
        if (!object.kind().name().equals(candidate.kind()))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"已生成结果的文件类型不一致，无法安全继续");
        return object;
    }
    private void requireObject(long userId,long id) {
        var object=storage.object(id);
        if (object.ownerUserId()!=userId || !storage.exists(object)) throw new BusinessException(ErrorCode.BAD_REQUEST,"原任务的输入或已生成文件已不可用，请创建新方案");
    }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0,32); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static boolean sameRecoveryAndQuote(Prepared before,Prepared after) {
        Map<Long,Long> a=new HashMap<>(),b=new HashMap<>();
        before.reused().forEach((id,c)->a.put(id,c.id())); after.reused().forEach((id,c)->b.put(id,c.id()));
        return a.equals(b) && before.reviewReused().equals(after.reviewReused()) && before.approvedReused().equals(after.approvedReused()) && before.quote().totalMicro()==after.quote().totalMicro()
                && before.quote().units().equals(after.quote().units()) && before.quote().lines().equals(after.quote().lines())
                && Objects.equals(before.quote().review(),after.quote().review())
                && after.quote().blockers().isEmpty();
    }
}
