package com.vimix.workbench.service;

import com.vimix.analysis.service.AnalysisEvidence;
import com.vimix.common.web.*;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Bounded durable rework, always within the original confirmed chain maximum. */
@Service
public class AutomaticRepairService {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(AutomaticRepairService.class);
    private static final long MIN_REVIEW_MICRO=1_000_000L;
    public record Eligibility(boolean eligible,String reason,long maxMicro,long spentMicro) { }
    public record View(long sourceTaskId,String state,boolean canStart,Long planTaskId,Long correctedPlanId,Long generationTaskId,Long composeTaskId,long maxMicro,long spentMicro,String errorMessage) { }
    public record StartRequest(Long expectedMaxMicro) { }
    private final AutomaticVideoRepairMapper repairs;private final TaskMapper tasks;private final ProjectMapper projects;
    private final PlanService plans;private final GenerationPlanner planner;private final BillingMapper billing;
    private final GenerationInputMapper inputs;private final GenerationQualityMapper quality;private final AutomaticVideoMapper automatic;
    private final ElementCanvasService canvas;private final ModelCatalogService catalog;private final SourceAudioStrategy sourceAudio;
    private final ObjectProvider<ChatService> chats;private final ObjectProvider<GenerationService> generations;
    private final TransactionTemplate tx;private final JsonMapper json;private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ProjectImportEvidenceMapper importedEvidence;
    private final Set<Long> driving=ConcurrentHashMap.newKeySet();
    public AutomaticRepairService(AutomaticVideoRepairMapper repairs,TaskMapper tasks,ProjectMapper projects,PlanService plans,GenerationPlanner planner,
            BillingMapper billing,GenerationInputMapper inputs,GenerationQualityMapper quality,AutomaticVideoMapper automatic,ElementCanvasService canvas,
            ModelCatalogService catalog,SourceAudioStrategy sourceAudio,ObjectProvider<ChatService> chats,ObjectProvider<GenerationService> generations,
            TransactionTemplate tx,JsonMapper json,Clock clock){this.repairs=repairs;this.tasks=tasks;this.projects=projects;this.plans=plans;this.planner=planner;
        this.billing=billing;this.inputs=inputs;this.quality=quality;this.automatic=automatic;this.canvas=canvas;this.catalog=catalog;this.sourceAudio=sourceAudio;
        this.chats=chats;this.generations=generations;this.tx=tx;this.json=json;this.clock=clock;}

    public boolean canStart(long user,long source){return eligibility(user,source).eligible();}
    /** An existing repair remains visible while its own planning/media task is running. */
    public boolean canDisplay(long user,long source){var task=tasks.find(source).filter(t->t.userId()==user).orElseThrow(BusinessException::notFound);
        try{terminalProof(task);var root=repairs.find(source).orElse(null);if(root!=null)return root.userId()==user&&Objects.equals(task.projectId(),root.projectId());
            var child=repairs.byGeneration(source).orElse(null);if(child!=null)return linkedRoot(task,child)!=null;
            return eligibility(user,source).eligible();}catch(BusinessException ex){return false;}}
    /** A stopped child can be inspected and followed, but cannot mint another repair maximum. */
    private Root linkedRoot(TaskRow task,Attempt child){
        var root=repairs.find(child.rootTaskId()).filter(r->r.userId()==task.userId()&&Objects.equals(task.projectId(),r.projectId())&&r.rootTaskId()!=task.id()
                &&Objects.equals(child.generationTaskId(),task.id())&&Objects.equals(child.correctedPlanId(),task.planVersionId())
                &&!Objects.equals(child.correctedPlanId(),r.rootPlanId())&&child.attemptNo()>=1&&child.attemptNo()<=2&&child.attemptNo()<=r.attemptNo()).orElseThrow(BusinessException::notFound);
        tasks.find(root.rootTaskId()).filter(t->t.userId()==task.userId()&&Objects.equals(t.projectId(),task.projectId())&&Objects.equals(t.planVersionId(),root.rootPlanId())&&!t.isDev()&&"GENERATE".equals(t.taskType())).orElseThrow(BusinessException::notFound);
        return root;
    }
    public Eligibility eligibility(long user,long source){
        var task=tasks.find(source).filter(t->t.userId()==user).orElseThrow(BusinessException::notFound);
        long cap=0,spent=0;
        try{
            if(repairs.byGeneration(source).isPresent())throw stop("本任务属于原自动返工链，请在原任务查看统一进度，不能另开费用上限");
            strictSource(task);
            var root=repairs.find(source).orElse(null);
            var auths=root==null?repairs.sourceAuthorizations(source):repairs.chainAuthorizations(source);
            cap=root==null?sumMax(auths):root.maxMicro();spent=settled(auths,user,true);
            if(root!=null){if(root.userId()!=user||root.projectId()!=task.projectId())throw BusinessException.notFound();
                if(!List.of("READY","WATCHING","NEEDS_CONFIRMATION").contains(root.state())||root.attemptNo()>=2)throw stop("原自动返工已启动或达到次数限制");checkScope(root);if("NEEDS_CONFIRMATION".equals(root.state()))closedAttempts(root);}
            var captured=root==null?capture(task,cap,"READY"):root;checkScope(captured);
            var limits=limits(task,captured);long minimum=Math.addExact(1_000_000,estimatedMedia(captured,limits.path("maxShots").asInt()));
            if(Math.subtractExact(cap,spent)<minimum)throw stop("原确认上限不足以覆盖文字修复、视频和逐镜验收，请重新确认");
            return new Eligibility(true,null,cap,spent);
        }catch(BusinessException|ArithmeticException blocked){return new Eligibility(false,blocked.getMessage(),cap,spent);}
    }
    public View get(long user,long source){
        var sourceTask=tasks.find(source).filter(t->t.userId()==user).orElseThrow(BusinessException::notFound);
        var child=repairs.byGeneration(source).orElse(null);if(child!=null){var parent=linkedRoot(sourceTask,child);
            return new View(source,"NEEDS_CONFIRMATION",false,null,null,parent.rootTaskId(),null,parent.maxMicro(),parent.spentMicro(),"本任务属于原自动返工链 "+parent.rootTaskId()+"，请在原任务查看统一进度，不能另开费用上限");}
        var root=repairs.find(source).orElse(null);
        if(root==null){var eligible=eligibility(user,source);return new View(source,"READY",eligible.eligible(),null,null,null,null,eligible.maxMicro(),eligible.spentMicro(),eligible.reason());}
        if(root.userId()!=user)throw BusinessException.notFound();var attempt=root.attemptNo()==0?null:repairs.attempt(source,root.attemptNo()).orElse(null);
        var eligibility=List.of("READY","NEEDS_CONFIRMATION").contains(root.state())?eligibility(user,source):null;
        boolean start=eligibility!=null&&eligibility.eligible();
        return new View(source,root.state(),start,attempt==null?null:attempt.planTaskId(),attempt==null?null:attempt.correctedPlanId(),attempt==null?null:attempt.generationTaskId(),attempt==null?null:attempt.composeTaskId(),root.maxMicro(),start?eligibility.spentMicro():root.spentMicro(),start?null:eligibility!=null&&eligibility.reason()!=null?eligibility.reason():root.errorMessage());
    }
    public View start(long user,long source,StartRequest request){
        var e=eligibility(user,source);if(!e.eligible())throw stop(e.reason());if(request==null||request.expectedMaxMicro()==null||request.expectedMaxMicro()!=e.maxMicro())throw stop("原确认的自动返工上限已变化，请重新核对");
        tx.executeWithoutResult(status->{var task=tasks.find(source).filter(t->t.userId()==user).orElseThrow(BusinessException::notFound);
            projects.lock(task.projectId()).filter(p->p.userId()==user).orElseThrow(BusinessException::notFound);
            strictSource(task);var root=repairs.lock(source).orElse(null);var currentAuths=root==null?repairs.sourceAuthorizations(source):repairs.chainAuthorizations(source);
            long currentCap=root==null?sumMax(currentAuths):root.maxMicro();long currentSpent=settled(currentAuths,user,true);if(currentCap!=e.maxMicro()||currentSpent!=e.spentMicro())throw stop("原确认费用已变化，请重新核对");
            if(root==null){root=capture(task,e.maxMicro(),"READY");repairs.insert(root);repairs.updateRoot(source,"WATCHING",currentSpent,0,null,clock.instant());}else if(List.of("READY","NEEDS_CONFIRMATION").contains(root.state())){
                if(root.attemptNo()>=2)throw stop("已达到原确认的两次返工限制");checkScope(root);closedAttempts(root);
                var limit=limits(task,root);if(Math.subtractExact(currentCap,currentSpent)<Math.addExact(1_000_000,estimatedMedia(root,limit.path("maxShots").asInt())))throw stop("原确认剩余额度不足以覆盖完整返工");
                repairs.updateRoot(source,"WATCHING",currentSpent,root.attemptNo(),null,clock.instant());
            }else if(!"WATCHING".equals(root.state()))throw stop("原返工状态已变化，请核实原请求");});
        return get(user,source);
    }
    /** New automatic confirmations opt into the same bounded recovery, without extra authorization. */
    public void onGenerationCreated(long user,PlanRow plan,GenerationPlanner.Quote quote,GenerationService.ConfirmRequest request,TaskRow task){
        var child=repairs.byCorrectedPlan(plan.id()).orElse(null);
        if(child!=null){var root=repairs.lock(child.rootTaskId()).filter(r->r.userId()==user&&r.projectId()==plan.projectId()).orElseThrow(BusinessException::notFound);
            // Recheck after reservation under the project/root locks. The new child has not been linked
            // to this chain yet, so its own just-created reservations are deliberately excluded.
            guardRework(user,plan,quote);
            if(repairs.attachGeneration(root.rootTaskId(),child.attemptNo(),task.id(),clock.instant())!=1)throw stop("原返工生成任务已变化");
            sourceAudio.inherit(tasks.find(root.rootTaskId()).orElseThrow(),task);repairs.updateRoot(root.rootTaskId(),"GENERATING",root.spentMicro(),child.attemptNo(),null,clock.instant());return;}
        if(!GenerationPlanner.automatic(quote.stage())||task.isDev()||repairs.find(task.id()).isPresent())return;
        try{repairs.insert(capture(task,quote.totalMicro(),"WATCHING"));}catch(BusinessException unsupported){/* Ordinary generation remains available if a complete recovery proof cannot be frozen. */}
    }
    /** Must run before billing.authorize, never after the new child has reserved its own units. */
    public void guardRework(long user,PlanRow plan,GenerationPlanner.Quote quote){
        var attempt=repairs.byCorrectedPlan(plan.id()).orElse(null);if(attempt==null)return;
        var root=repairs.find(attempt.rootTaskId()).filter(r->r.userId()==user&&r.projectId()==plan.projectId()).orElseThrow(BusinessException::notFound);
        if(root.attemptNo()!=attempt.attemptNo()||!"SUBMITTING".equals(root.state())||attempt.generationTaskId()!=null)throw stop("原返工阶段已变化");
        checkScope(root);long spent=settled(repairs.chainAuthorizations(root.rootTaskId()),user,true);
        if(quote.totalMicro()>Math.subtractExact(root.maxMicro(),spent))throw stop("原确认上限不足以覆盖返工和验收");
        checkQuote(root,quote);var context=json.readTree(attempt.contextJson());long expected=context.has("reviewUnitBudgetMicro")?context.path("reviewUnitBudgetMicro").asLong():json.readTree(root.modelsJson()).path("review").path("unitBudgetMicro").asLong();
        if(quote.review().unitBudgetMicro()!=expected)throw stop("返工验收授权上限与已冻结预算不同");
    }
    private void strictSource(TaskRow task){
        terminalProof(task);
        if(projects.hasUnfinishedWork(task.userId(),task.projectId()))throw stop("当前项目仍有运行或未知任务");
        if(projects.hasPausedGenerationBlockingPlan(task.userId(),task.projectId()))throw stop("原项目仍有不可安全恢复的暂停或未知任务");
    }
    /** Closed billing alone does not turn a still-running/unknown child into a retryable attempt. */
    private void closedAttempts(Root root){for(int number=1;number<=root.attemptNo();number++){
        var attempt=repairs.attempt(root.rootTaskId(),number).orElseThrow(()->stop("缺少原返工记录，不能恢复额度"));
        for(var id:new Long[]{attempt.planTaskId(),attempt.generationTaskId(),attempt.composeTaskId()})if(id!=null){
            var task=tasks.find(id).filter(t->t.userId()==root.userId()&&Objects.equals(t.projectId(),root.projectId())).orElseThrow(BusinessException::notFound);
            if(!List.of("SUCCEEDED","PARTIAL","FAILED","CANCELLED").contains(task.status())||tasks.steps(id).stream().anyMatch(s->!List.of("SUCCEEDED","FAILED","CANCELLED").contains(s.status())))throw stop("原返工任务仍在执行或结果未知，不能发起后续请求");
        }
    }}
    private void terminalProof(TaskRow task){
        if(task.isDev()||task.projectId()==null||task.planVersionId()==null||!"GENERATE".equals(task.taskType())||!List.of("PARTIAL","FAILED").contains(task.status())||!"VIDEO_QUALITY_BLOCKED".equals(task.errorCode()))throw stop("只有内容验收暂停的正式自动生成任务可以自动返工");
        var run=automatic.find(task.id()).orElseThrow(()->stop("原任务不是完整自动成片流程"));if(run.userId()!=task.userId()||run.projectId()!=task.projectId()||!GenerationPlanner.automatic(run.mode()))throw stop("原自动任务归属不匹配");
        var steps=tasks.steps(task.id());if(steps.isEmpty()||steps.stream().anyMatch(s->!List.of("SUCCEEDED","FAILED","CANCELLED").contains(s.status())||inputs.find(s.id()).isEmpty()))throw stop("原任务仍在运行、结果未知或缺少冻结输入");
        if(quality.byTask(task.id()).stream().noneMatch(r->r.userId()==task.userId()&&List.of("REWORK","NEEDS_REVIEW").contains(r.state())&&r.reportJson()!=null))throw stop("缺少正式失败验收证据");
    }
    private Root capture(TaskRow task,long cap,String state){
        var routes=repairs.sourceAuthorizations(task.id());if(routes.isEmpty()||cap<=0)throw stop("原确认授权不可恢复");
        var text=repairs.sourceText(task.userId(),task.planVersionId()).orElseThrow(()->stop("原方案缺少可证明的文字模型来源"));
        if(text.modelConfigId()==null||text.priceVersionId()==null||text.isDev())throw stop("原文字模型来源不可用");
        var models=json.createObjectNode();var lines=models.putArray("lines");var kinds=new HashSet<String>();
        for(var route:routes){if(route.userId()!=task.userId()||route.isDev())throw stop("原模型授权不可用");String kind=catalog.model(route.modelConfigId()).kind();
            if(!"VIDEO_REVIEW".equals(route.purpose())&&kinds.add(kind)){var value=lines.addObject();value.put("kind",kind);value.put("modelId",route.modelConfigId());value.put("priceVersionId",route.priceVersionId());value.put("unitPriceMicro",route.mediaUnitPriceMicro());value.put("signature",modelSignature(route.modelConfigId()));}}
        String review=repairs.reviewPolicy(task.id());if(review==null)throw stop("原逐镜验收策略不可用");models.set("review",json.readTree(review));
        models.put("reviewSignature",modelSignature(models.path("review").path("modelId").asLong()));
        models.put("textSignature",modelSignature(text.modelConfigId()));
        var view=canvas.view(task.userId(),task.projectId());if(!"REFERENCE".equals(view.source()))throw stop("当前自动返工需要参考视频物理切镜证据");
        models.put("canvasInputSignature",canvas.inputRevision(task.userId(),task.projectId()));
        models.put("userInputSignature",canvasHash(Objects.toString(repairs.latestUserInput(task.projectId()),"")));
        if("READY".equals(state)){if(repairs.changedLegacyBindings(task.id())>0)throw stop("原确认之后画布绑定已变化，请重新确认方案");validateReplacementRefs(task.userId(),task.projectId(),plans.detail(task.userId(),task.planVersionId()));validateLegacyReplacementProof(task.userId(),task.projectId(),plans.detail(task.userId(),task.planVersionId()));}
        var now=clock.instant();String effort=models.path("review").path("reasoningEffort").asString(null);
        return new Root(task.id(),task.userId(),task.projectId(),task.planVersionId(),automatic.find(task.id()).orElseThrow().mode(),cap,0,state,view.revision(),audioFingerprint(task.projectId()),json.writeValueAsString(models),text.modelConfigId(),text.priceVersionId(),effort,0,null,now,now);
    }
    private long settled(List<AuthorizationRow> auths,long user,boolean closed){
        if(auths.isEmpty())throw stop("缺少原任务授权");long result=0;var seen=new HashSet<Long>();
        for(var auth:auths)if(seen.add(auth.id())){if(auth.userId()!=user||auth.isDev())throw stop("授权归属无效");
            if(closed&&(!List.of("SETTLED","RELEASED").contains(auth.status())||billing.allocations(auth.id()).stream().anyMatch(a->a.reservedMicro()<0||a.settledMicro()<0||a.releasedMicro()<0||Math.subtractExact(Math.subtractExact(a.reservedMicro(),a.settledMicro()),a.releasedMicro())!=0)||repairs.unsafeSdk(auth.id())>0||repairs.unsafeUsage(auth.id())>0||repairs.unsafeMedia(auth.id())>0))throw stop("原费用或供应商结果尚未闭合，不能新增返工请求");
            long actual=Math.addExact(auth.settledTextMicro(),auth.settledMediaMicro());if(auth.maxMicro()<0||auth.settledTextMicro()<0||auth.settledMediaMicro()<0||actual>auth.maxMicro())throw stop("原费用账目无法安全核对");result=Math.addExact(result,actual);}
        return result;
    }
    private long sumMax(List<AuthorizationRow> auths){long result=0;var seen=new HashSet<Long>();for(var a:auths)if(seen.add(a.id()))result=Math.addExact(result,a.maxMicro());return result;}
    private String modelSignature(long id){var model=catalog.model(id);if(!model.enabled()||model.isDev())throw stop("原模型已停用或不可用");return canvasHash(Map.of("model",json.valueToTree(model),"connection",Objects.toString(repairs.connectionVersion(id),"")));}
    private String canvasHash(Object value){try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(canonical(json.valueToTree(value)))));}catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}}
    private JsonNode canonical(JsonNode node){if(node.isObject()){var result=json.createObjectNode();var names=new TreeSet<String>();node.propertyNames().forEach(names::add);for(var name:names)result.set(name,canonical(node.path(name)));return result;}if(node.isArray()){var result=json.createArrayNode();for(var v:node)result.add(canonical(v));return result;}return node;}
    private String audioFingerprint(long project){return canvasHash(Objects.toString(repairs.audioState(project),"null"));}
    private void checkScope(Root root){var models=json.readTree(root.modelsJson());if(!Objects.equals(models.path("canvasInputSignature").asString(null),canvas.inputRevision(root.userId(),root.projectId()))||!root.audioFingerprint().equals(audioFingerprint(root.projectId())))throw stop("画布或声音策略已变化，请重新确认");
        if(!models.path("userInputSignature").asString().equals(canvasHash(Objects.toString(repairs.latestUserInput(root.projectId()),""))))throw stop("用户已提交新创作要求，请重新确认");
        if(!models.path("textSignature").asString().equals(modelSignature(root.textModelId())))throw stop("文字模型配置已变化");
        long reviewer=models.path("review").path("modelId").asLong();if(!models.path("reviewSignature").asString().equals(modelSignature(reviewer))||catalog.resolve(root.userId(),Kind.TEXT,reviewer).price().id()!=models.path("review").path("priceVersionId").asLong())throw stop("原验收模型配置或价格已变化");
        var text=catalog.resolve(root.userId(),Kind.TEXT,root.textModelId());if(text.price().id()!=root.textPriceVersionId())throw stop("文字模型价格已变化");
        for(var line:models.path("lines")){if(!line.path("signature").asString().equals(modelSignature(line.path("modelId").asLong())))throw stop("原媒体模型配置已变化");var resolved=catalog.resolve(root.userId(),Kind.valueOf(line.path("kind").asString()),line.path("modelId").asLong());if(resolved.price().id()!=line.path("priceVersionId").asLong())throw stop("原媒体模型价格已变化");}}
    private JsonNode limits(TaskRow task,Root root){
        var view=canvas.view(task.userId(),task.projectId());if(view.analysis()==null)throw stop("缺少参考片物理切镜证据");
        String stored;
        if(view.analysis().taskId()==null){
            var analysis=view.analysis();
            if(importedEvidence==null||analysis.userId()!=task.userId())throw stop("缺少已验证的导入物理切镜证据");
            stored=importedEvidence.find(task.userId(),analysis.id(),analysis.referenceVideoId());
        }else{
            var analysis=tasks.find(view.analysis().taskId()).filter(t->t.userId()==root.userId()).orElseThrow(BusinessException::notFound);
            stored=repairs.analysisEvidence(root.userId(),analysis.id());
        }
        var cuts=AnalysisEvidence.shots(json,stored);if(cuts.isEmpty())throw stop("缺少原始物理切镜证据");
        var model=json.readTree(root.modelsJson()).path("lines");long video=0;for(var line:model)if("VIDEO".equals(line.path("kind").asString()))video=line.path("modelId").asLong();
        Integer max=catalog.model(video).maxDurationSeconds();if(max==null||max<1)throw stop("原视频模型时长能力不可用");
        long target=plans.detail(root.userId(),root.rootPlanId()).totalDurationMs();var result=json.createObjectNode();var ends=result.putArray("physicalCutEndsMs");long previous=0;int jobs=0;
        for(var cut:cuts){long start=Math.round(cut.startSec()*1000),end=Math.round(cut.endSec()*1000);if(start!=previous||end<=start)throw stop("物理切镜时码不连续");jobs=Math.addExact(jobs,(int)((end-start+max*1000L-1)/(max*1000L)));ends.add(end);previous=end;}
        if(previous!=target||jobs<1||jobs>120)throw stop("物理切镜与原片总时长不匹配");result.put("sourceTaskId",root.rootTaskId());result.put("sourcePlanId",root.rootPlanId());result.put("maxShots",jobs);result.put("targetDurationMs",target);result.put("maxShotDurationMs",max*1000);result.put("expectedCanvasRevision",view.revision());return result;
    }
    private long estimatedMedia(Root root,int jobs){var models=json.readTree(root.modelsJson());if(models.path("review").path("unitBudgetMicro").asLong()<MIN_REVIEW_MICRO)throw stop("原验收上限不足以支持一次完整模型请求");long each=MIN_REVIEW_MICRO;for(var line:models.path("lines"))each=Math.addExact(each,line.path("unitPriceMicro").asLong());return Math.multiplyExact(each,jobs);}
    private void checkQuote(Root root,GenerationPlanner.Quote quote){if(!root.stage().equals(quote.stage()))throw stop("返工执行方式与原确认不同");var models=json.readTree(root.modelsJson());for(var line:quote.lines()){boolean match=false;for(var original:models.path("lines"))if(line.kind().equals(original.path("kind").asString())&&line.modelId()==original.path("modelId").asLong()&&line.priceVersionId()==original.path("priceVersionId").asLong())match=true;if(!match||line.isDev())throw stop("返工模型或价格与原确认不同");}
        var r=quote.review();var old=models.path("review");if(r==null||r.isDev()||r.modelId()!=old.path("modelId").asLong()||r.priceVersionId()!=old.path("priceVersionId").asLong()||r.unitBudgetMicro()<MIN_REVIEW_MICRO||r.unitBudgetMicro()>old.path("unitBudgetMicro").asLong()||!Objects.equals(r.reasoningEffort(),old.path("reasoningEffort").asString(null)))throw stop("返工验收策略已变化");}

    @Scheduled(fixedDelay=3000,initialDelay=7000)
    public void resumePending(){for(var root:repairs.pending())advance(root.rootTaskId());}

    /** Durable state drives only normal platform planning, confirmation and composition. */
    public void advance(long id){if(!driving.add(id))return;try{var root=repairs.find(id).orElseThrow();
        switch(root.state()){
            case "WATCHING" -> watch(root);
            case "PLANNING" -> plan(root);
            case "SUBMITTING" -> submit(root);
            case "GENERATING" -> generated(root);
            default -> { }
        }
    }catch(BusinessException blocked){var root=repairs.find(id).orElse(null);if(root!=null)finish(root,"NEEDS_CONFIRMATION",blocked.getMessage());
    }catch(RuntimeException failure){log.error("自动返工推进失败 root={}",id,failure);var root=repairs.find(id).orElse(null);if(root!=null)finish(root,"FAILED","自动返工未能继续，请查看原任务与返工记录");
    }finally{driving.remove(id);}}

    private void watch(Root root){var attempt=current(root);long taskId=attempt!=null&&attempt.generationTaskId()!=null?attempt.generationTaskId():root.rootTaskId();
        var task=tasks.find(taskId).filter(t->t.userId()==root.userId()).orElseThrow(BusinessException::notFound);
        if(active(task))return;
        if("SUCCEEDED".equals(task.status())){completeComposition(root,attempt,task);return;}
        strictSource(task);checkScope(root);long spent=settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);
        if(root.attemptNo()>=2){finish(root,"FAILED","已完成两次自动返工，仍未通过内容验收；失败记录和已交付结果已保留");return;}
        var context=(tools.jackson.databind.node.ObjectNode)limits(task,root);long available=Math.subtractExact(root.maxMicro(),spent);
        long textBudget=Math.min(2_000_000L,Math.subtractExact(available,estimatedMedia(root,context.path("maxShots").asInt())));
        if(textBudget<1_000_000L)throw stop("原确认上限不足以覆盖文字返工及全部生成验收");
        context.put("planningMaxPoints",textBudget/1_000_000);context.put("failedGenerationTaskId",taskId);context.put("maxMicro",root.maxMicro());context.put("spentMicro",spent);
        context.put("reviewMinimumUnitBudgetMicro",MIN_REVIEW_MICRO);context.put("originalReviewUnitBudgetMicro",json.readTree(root.modelsJson()).path("review").path("unitBudgetMicro").asLong());
        context.set("confirmedIntent",json.valueToTree(canvas.planningIntent(canvas.view(root.userId(),root.projectId()))));
        var reports=context.putArray("failedReviews");for(var row:quality.byTask(taskId).stream().filter(r->r.userId()==root.userId()&&List.of("REWORK","NEEDS_REVIEW").contains(r.state())&&r.reportJson()!=null).limit(12).toList()){var entry=reports.addObject();entry.put("stepId",row.stepId());entry.put("state",row.state());entry.set("report",json.readTree(row.reportJson()));}
        context.put("instruction","只修复失败动作、构图、人物场景一致性与验收问题。参考原始物理切镜合并过短分镜，保持总时长和已确认替换素材；人物场景替换图的整体外观优先，不把原人物衣着当成新人物强制要求。保留当前声音策略，不能修改元素画布或增删配音。保存完整新方案，不重新分析或提交媒体。");
        tx.executeWithoutResult(status->{projects.lock(root.projectId()).filter(p->p.userId()==root.userId()).orElseThrow(BusinessException::notFound);var locked=repairs.lock(root.rootTaskId()).orElseThrow();
            if(!"WATCHING".equals(locked.state())||locked.attemptNo()!=root.attemptNo())return;checkScope(locked);int number=locked.attemptNo()+1;
            var now=clock.instant();repairs.insertAttempt(new Attempt(root.rootTaskId(),number,"PLANNING",null,null,null,null,json.writeValueAsString(context),null,now,now));
            repairs.updateRoot(root.rootTaskId(),"PLANNING",spent,number,null,now);});
    }
    private void plan(Root root){var attempt=requiredAttempt(root);checkScope(root);
        if(attempt.planTaskId()==null){var context=json.readTree(attempt.contextJson());long spent=settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);
            long plannedText=Math.multiplyExact(context.path("planningMaxPoints").asLong(),1_000_000L);if(plannedText<1_000_000L||plannedText>2_000_000L||Math.addExact(plannedText,estimatedMedia(root,context.path("maxShots").asInt()))>Math.subtractExact(root.maxMicro(),spent))throw stop("原确认额度不足以覆盖本轮文字修复与后续生成验收");
            var request=new ChatService.SendRequest(
                "依据平台自动返工上下文修正未通过验收的视频方案，保留用户已确认人物、场景、商品和声音设置，并保存完整可执行新方案。",
                "repair-"+root.rootTaskId()+"-"+attempt.attemptNo(),root.textModelId(),root.reasoningEffort(),context.path("planningMaxPoints").asLong(),null,List.of(),null,List.of(),"CANVAS_PLAN",List.of());
            chats.getObject().sendAutomaticRepair(root.userId(),root.projectId(),root.rootTaskId(),attempt.attemptNo(),request);return;}
        var task=tasks.find(attempt.planTaskId()).filter(t->t.userId()==root.userId()).orElseThrow(BusinessException::notFound);if(active(task))return;
        settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);
        if(!"SUCCEEDED".equals(task.status())){retryOrFail(root,attempt,"文字返工未保存完整方案");return;}
        Long plan=repairs.savedPlanTask(root.userId(),task.id());if(plan==null){retryOrFail(root,attempt,"文字返工没有保存完整新方案");return;}
        var detail=plans.detail(root.userId(),plan);validateCorrected(root,attempt,detail);
        var preliminary=quoteForPlan(root,detail);if(!preliminary.blockers().isEmpty())throw stop(String.join("；",preliminary.blockers()));checkQuote(root,preliminary);
        tx.executeWithoutResult(status->{projects.lock(root.projectId()).orElseThrow();var locked=repairs.lock(root.rootTaskId()).orElseThrow();if(!"PLANNING".equals(locked.state())||locked.attemptNo()!=attempt.attemptNo())return;
            checkScope(locked);long spent=settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);
            long unitBudget=adaptiveReviewBudget(locked,preliminary,spent);
            var context=(tools.jackson.databind.node.ObjectNode)json.readTree(attempt.contextJson());context.put("reviewUnitBudgetMicro",unitBudget);
            context.put("reviewMediaBaseMicro",mediaBase(preliminary));context.put("reviewCount",preliminary.review().units());context.put("budgetSpentMicro",spent);
            if(repairs.updateAttemptContext(root.rootTaskId(),attempt.attemptNo(),json.writeValueAsString(context),clock.instant())!=1)throw stop("返工预算已变化，请核实原请求");
            if(repairs.attachCorrectedPlan(root.rootTaskId(),attempt.attemptNo(),plan,clock.instant())!=1)throw stop("返工方案关联已变化");
            repairs.updateAttempt(root.rootTaskId(),attempt.attemptNo(),"SUBMITTING",null,clock.instant());repairs.updateRoot(root.rootTaskId(),"SUBMITTING",spent,attempt.attemptNo(),null,clock.instant());});
    }
    private long mediaBase(GenerationPlanner.Quote quote){long result=0;for(var line:quote.lines()){if(line.subtotalMicro()<0)throw stop("返工媒体报价无效");result=Math.addExact(result,line.subtotalMicro());}return result;}
    private long adaptiveReviewBudget(Root root,GenerationPlanner.Quote quote,long spent){checkQuote(root,quote);int count=quote.review().units();
        if(count<1||quote.units().stream().filter(unit->"VIDEO".equals(unit.stepType())).count()!=count)throw stop("返工验收数量与实际视频单元不一致");
        long available=Math.subtractExact(Math.subtractExact(root.maxMicro(),spent),mediaBase(quote));
        long maximum=json.readTree(root.modelsJson()).path("review").path("unitBudgetMicro").asLong();long each=Math.min(maximum,available/count);
        if(each<MIN_REVIEW_MICRO)throw stop("原确认剩余额度不足以为每段验收预留一次完整模型请求，已保留方案和原结果");return each;
    }
    private GenerationPlanner.Quote quoteForPlan(Root root,PlanService.PlanDetail detail){var lines=json.readTree(root.modelsJson()).path("lines");Long image=null,video=null;
        for(var line:lines){long id=line.path("modelId").asLong();if("IMAGE".equals(line.path("kind").asString()))image=id;else if("VIDEO".equals(line.path("kind").asString()))video=id;}
        return planner.quote(root.userId(),detail,detail.shots(),image,video,root.stage(),Map.of());
    }
    private void submit(Root root){var attempt=requiredAttempt(root);if(attempt.correctedPlanId()==null)throw stop("返工方案尚未关联");
        var detail=plans.detail(root.userId(),attempt.correctedPlanId());validateCorrected(root,attempt,detail);checkScope(root);
        var lines=json.readTree(root.modelsJson()).path("lines");Long image=null,video=null,speech=null;for(var line:lines){long id=line.path("modelId").asLong();switch(line.path("kind").asString()){case "IMAGE"->image=id;case "VIDEO"->video=id;case "SPEECH"->speech=id;default->{}}}
        var quote=quoteForPlan(root,detail);guardRework(root.userId(),detail.plan(),quote);
        generations.getObject().confirm(root.userId(),detail.plan().id(),new GenerationService.ConfirmRequest("repair-"+root.rootTaskId()+"-"+attempt.attemptNo(),image,video,quote.totalMicro(),root.stage(),List.of(),quote.review(),speech));
    }
    private void generated(Root root){var attempt=requiredAttempt(root);if(attempt.generationTaskId()==null)throw stop("返工生成任务尚未关联");
        var task=tasks.find(attempt.generationTaskId()).filter(t->t.userId()==root.userId()).orElseThrow(BusinessException::notFound);if(active(task))return;
        settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);
        if("SUCCEEDED".equals(task.status())){completeComposition(root,attempt,task);return;}
        if("VIDEO_QUALITY_BLOCKED".equals(task.errorCode())){retryOrFail(root,attempt,"返工视频仍未通过内容验收");return;}
        finish(root,"FAILED",Objects.toString(task.errorMessage(),"返工生成未完成，原结果已保留"));
    }
    private void completeComposition(Root root,Attempt attempt,TaskRow generation){var run=automatic.find(generation.id()).orElseThrow(()->stop("缺少原自动合成记录"));
        if(run.composeTaskId()==null){if("FAILED".equals(run.state()))finish(root,"FAILED",run.errorMessage());return;}
        if(attempt!=null&&attempt.composeTaskId()==null)repairs.attachCompose(root.rootTaskId(),attempt.attemptNo(),run.composeTaskId(),clock.instant());
        var task=tasks.find(run.composeTaskId()).filter(t->t.userId()==root.userId()).orElseThrow(BusinessException::notFound);if(active(task))return;
        settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);finish(root,"SUCCEEDED".equals(task.status())?(attempt==null?"NOT_NEEDED":"SUCCEEDED"):"FAILED",task.errorMessage());
    }
    private void retryOrFail(Root root,Attempt attempt,String reason){repairs.updateAttempt(root.rootTaskId(),attempt.attemptNo(),"FAILED",reason,clock.instant());
        long spent=settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),true);repairs.updateRoot(root.rootTaskId(),root.attemptNo()<2?"WATCHING":"FAILED",spent,root.attemptNo(),reason,clock.instant());}
    private void finish(Root root,String state,String reason){long spent=root.spentMicro();try{spent=settled(repairs.chainAuthorizations(root.rootTaskId()),root.userId(),false);}catch(BusinessException|ArithmeticException ignored){}
        var attempt=current(root);if(attempt!=null)repairs.updateAttempt(root.rootTaskId(),attempt.attemptNo(),state,reason,clock.instant());repairs.updateRoot(root.rootTaskId(),state,spent,root.attemptNo(),reason==null?null:reason.substring(0,Math.min(1000,reason.length())),clock.instant());}
    private Attempt current(Root root){return root.attemptNo()==0?null:repairs.attempt(root.rootTaskId(),root.attemptNo()).orElse(null);}
    private Attempt requiredAttempt(Root root){var attempt=current(root);if(attempt==null)throw stop("缺少返工记录");return attempt;}
    private boolean active(TaskRow task){if("UNKNOWN".equals(task.status()))throw stop("供应商结果未知，已停止新增返工请求");return List.of("QUEUED","RUNNING","WAITING","CANCEL_REQUESTED").contains(task.status());}
    private void validateCorrected(Root root,Attempt attempt,PlanService.PlanDetail detail){var context=json.readTree(attempt.contextJson());
        var original=plans.detail(root.userId(),root.rootPlanId());
        if(detail.plan().projectId()!=root.projectId()||detail.plan().isDev()||detail.plan().id()==root.rootPlanId()
                ||!"VIDEO".equals(detail.plan().outputKind())||!Objects.equals(detail.plan().aspectRatio(),original.plan().aspectRatio())
                ||detail.shots().isEmpty()||detail.shots().size()>context.path("maxShots").asInt()||detail.totalDurationMs()!=context.path("targetDurationMs").asLong())throw stop("返工方案时长、画幅、归属或镜头数量不符合原确认");
        long start=0;for(var shot:detail.shots()){long end=Math.addExact(start,shot.durationMs());if(shot.durationMs()<1||shot.durationMs()>context.path("maxShotDurationMs").asLong())throw stop("返工单镜时长超出原模型能力");for(var cut:context.path("physicalCutEndsMs"))if(cut.asLong()>start&&cut.asLong()<end)throw stop("返工镜头跨越原片物理切镜");start=end;}
        validateReplacementRefs(root.userId(),root.projectId(),detail);
        validateReworkReferences(root,original,detail);
    }
    private void validateReplacementRefs(long user,long project,PlanService.PlanDetail detail){var view=canvas.view(user,project);if(view.elements()==null)return;
        var required=replacementImageAssets(view);
        if(required.isEmpty())return;var actual=new HashSet<Long>();if(detail.shotAssets()!=null)detail.shotAssets().values().forEach(actual::addAll);if(!actual.containsAll(required))throw stop("返工方案未绑定已确认的替换素材");
    }
    private Set<Long> replacementImageAssets(ElementCanvasService.CanvasView view){
        var required=new HashSet<Long>();
        if(view.elements()==null)return required;
        for(var element:view.elements())if(Set.of("CHARACTER","SCENE","PRODUCT").contains(element.element().type())
                &&"REPLACE".equals(element.action())&&!element.stale()&&element.replacement()!=null){
            var replacement=element.replacement();
            if("ASSET".equals(replacement.kind())&&replacement.id()!=null)required.add(replacement.id());
            if(replacement.assetIds()!=null)required.addAll(replacement.assetIds());
        }
        return required;
    }
    private void validateLegacyReplacementProof(long user,long project,PlanService.PlanDetail original){
        var required=replacementImageAssets(canvas.view(user,project));
        var recorded=new HashSet<Long>();
        if(original.shotAssets()!=null)original.shotAssets().values().forEach(recorded::addAll);
        // Legacy tasks have no immutable binding-input signature. Only an unambiguous,
        // unchanged set of explicitly replaced images may opt into the old maximum.
        if(!recorded.equals(required))throw stop("旧任务缺少完整画布快照，当前替换素材与原确认不能逐项对应，请重新确认新方案");
    }
    /** Regrouping must retain every overlapping shot's confirmed identity and scene, without inventing new assets. */
    private void validateReworkReferences(Root root,PlanService.PlanDetail original,PlanService.PlanDetail corrected){
        var required=replacementImageAssets(canvas.view(root.userId(),root.projectId()));
        var allowed=new HashSet<Long>(required);
        if(original.shotAssets()!=null)original.shotAssets().values().forEach(allowed::addAll);
        if(original.firstFrameAssets()!=null)allowed.addAll(original.firstFrameAssets().values());
        for(var selected:projects.selections(root.projectId()))if("ASSET".equals(selected.itemType()))allowed.add(selected.itemId());
        long newStart=0;
        for(var shot:corrected.shots()){
            long newEnd=Math.addExact(newStart,shot.durationMs());
            var actual=new HashSet<Long>(corrected.shotAssets()==null?List.of():corrected.shotAssets().getOrDefault(shot.id(),List.of()));
            Long frame=corrected.firstFrameAssets()==null?null:corrected.firstFrameAssets().get(shot.id());
            if(!allowed.containsAll(actual)||frame!=null&&!allowed.contains(frame))throw stop("返工方案增加了原确认范围外的参考素材，请重新确认");
            long oldStart=0;
            for(var old:original.shots()){
                long oldEnd=Math.addExact(oldStart,old.durationMs());
                if(oldStart<newEnd&&oldEnd>newStart){
                    var needed=new HashSet<Long>(original.shotAssets()==null?List.of():original.shotAssets().getOrDefault(old.id(),List.of()));
                    needed.retainAll(required);
                    if(!actual.containsAll(needed))throw stop("返工方案有镜头遗漏了原时段已确认的人物或场景素材");
                }
                oldStart=oldEnd;
            }
            newStart=newEnd;
        }
    }
    private static BusinessException stop(String message){return new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,message);}
}
