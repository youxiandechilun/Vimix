package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.agent.service.AgentUnitService.TextRouteProof;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.CreationStudioAiMapper;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.CreationStudioAiModels.*;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Bounded, explicitly authorized studio text operations; results never overwrite live drafts. */
@Service
public class CreationStudioAiService implements CompletionHandler {
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    private final CreationStudioAiMapper rows;
    private final CreationStudioMapper documents;
    private final ProjectMapper projectRows;
    private final ProjectService projects;
    private final TaskMapper tasks;
    private final TaskCreationService creation;
    private final ModelCatalogService catalog;
    private final BillingService billing;
    private final AgentUnitService units;
    private final TransactionTemplate transactions;
    private final TransactionTemplate continuationTransactions;
    private final JsonMapper json;
    private final Clock clock;
    private final BillingMapper billingRows;

    public CreationStudioAiService(CreationStudioAiMapper rows,CreationStudioMapper documents,ProjectMapper projectRows,
            ProjectService projects,TaskMapper tasks,TaskCreationService creation,ModelCatalogService catalog,
            BillingService billing,@Lazy AgentUnitService units,TransactionTemplate transactions,JsonMapper json,Clock clock) {
        this(rows,documents,projectRows,projects,tasks,creation,catalog,billing,units,transactions,json,clock,null);
    }
    @Autowired
    public CreationStudioAiService(CreationStudioAiMapper rows,CreationStudioMapper documents,ProjectMapper projectRows,
            ProjectService projects,TaskMapper tasks,TaskCreationService creation,ModelCatalogService catalog,
            BillingService billing,@Lazy AgentUnitService units,TransactionTemplate transactions,JsonMapper json,Clock clock,
            BillingMapper billingRows) {
        this.rows=rows;this.documents=documents;this.projectRows=projectRows;this.projects=projects;this.tasks=tasks;
        this.creation=creation;this.catalog=catalog;this.billing=billing;this.units=units;this.transactions=transactions;
        this.json=json;this.clock=clock;this.billingRows=billingRows;
        // Parent serialization must not retain a repeatable-read snapshot created before waiting for its lock.
        this.continuationTransactions=transactions.getTransactionManager()==null?transactions:new TransactionTemplate(transactions.getTransactionManager());
        if(this.continuationTransactions!=transactions) {
            this.continuationTransactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            this.continuationTransactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }
    }

    public Quote quote(long userId,long projectId,QuoteRequest request) {
        projects.get(userId,projectId);
        if(request==null)throw bad("请选择创作操作");
        checkOperation(request.operation());
        validateParentOperation(request.operation(),request.parentTaskId());
        if(request.parentTaskId()!=null)return continuationTransactions.execute(ignored->{
            var task=tasks.find(request.parentTaskId()).filter(value->value.userId()==userId&&java.util.Objects.equals(value.projectId(),projectId))
                    .orElseThrow(BusinessException::notFound);
            var parent=rows.find(projectId,task.id()).orElseThrow(BusinessException::notFound);
            var source=json.readValue(parent.sourceDocument(),MAP);
            if(!(source.get(continuationContext(request.operation())) instanceof Map<?,?> context))
                throw bad("历史首轮缺少冻结调用记录，不能扩展第二轮；原结果已保留");
            long modelId=number(context.get("textModelId")),priceId=number(context.get("priceVersionId")),total=number(context.get("maxPoints"));
            if(modelId<1||priceId<1||!(context.get("reasoningEffort")==null||context.get("reasoningEffort") instanceof String))
                throw bad("首轮冻结调用记录无效");
            String effort=(String)context.get("reasoningEffort");points(total);
            Resolved selected=selection(userId,modelId,effort);
            if(selected.price().id()!=priceId)throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"首轮模型价格已变化，不能自动换价修正");
            var continuation=continuation(userId,projectId,request.operation(),task.id(),modelId,priceId,effort,total,
                    json.readValue(documents.find(projectId).orElseThrow(CreationStudioAiService::conflict).documentJson(),MAP),selected.model());
            var price=selected.price();
            return new Quote(request.operation(),modelId,selected.model().displayName(),priceId,effort,total,
                    price.rateUncachedInput(),price.rateOutput(),price.rateCacheRead(),price.rateCacheWrite(),selected.model().isDev(),
                    task.id(),OriginalReorderContinuationBudgetPolicy.requestKey(request.operation(),task.id()),continuation.remainingMicro());
        });
        if(fullStoryboard(request.operation()))documents.find(projectId).ifPresent(document->
                StudioScriptTimingPolicy.preflightStoryboard(json.readValue(document.documentJson(),MAP)));
        long points=points(request.maxPoints());
        Resolved selected=selection(userId,request.textModelId(),request.reasoningEffort());
        var price=selected.price();
        return new Quote(request.operation(),selected.model().id(),selected.model().displayName(),price.id(),
                request.reasoningEffort(),points,price.rateUncachedInput(),price.rateOutput(),price.rateCacheRead(),
                price.rateCacheWrite(),selected.model().isDev());
    }

    public Job run(long userId,long projectId,RunRequest request) {
        var project=projects.get(userId,projectId);
        if(request==null)throw bad("创作请求不能为空");
        checkOperation(request.operation());points(request.maxPoints());
        validateParentOperation(request.operation(),request.parentTaskId());
        if(descriptionOperation(request.operation())) {
            if(request.targetAssetId()==null||request.targetAssetId().isBlank()||request.targetAssetId().length()>100)
                throw bad("请选择需要优化描述的设定");
        } else if(request.targetAssetId()!=null)throw bad("当前操作不支持指定单项设定");
        if("STORYBOARD_REFINE".equals(request.operation())||promptWriting(request.operation())) {
            if(request.targetShotIds()==null||request.targetShotIds().isEmpty()||request.targetShotIds().size()>300
                    ||request.targetShotIds().stream().anyMatch(id->id==null||id.isBlank()||id.length()>100)
                    ||new java.util.HashSet<>(request.targetShotIds()).size()!=request.targetShotIds().size())
                throw bad("请选择1至300个不重复的待优化分镜");
        } else if(request.targetShotIds()!=null)throw bad("当前操作不支持指定分镜范围");
        if(request.expectedRevision()<1 || request.clientRequestId()==null
                || !request.clientRequestId().matches("[A-Za-z0-9_-]{8,64}"))throw bad("请先保存剧本并提供有效请求标识");
        if(request.parentTaskId()==null&&OriginalReorderContinuationBudgetPolicy.reservedKey(request.clientRequestId())
                ||request.parentTaskId()!=null&&!OriginalReorderContinuationBudgetPolicy.requestKey(request.operation(),request.parentTaskId()).equals(request.clientRequestId()))
            throw bad("修正请求标识必须由服务器从同类首轮任务生成");
        String key="studio:"+projectId+":"+request.clientRequestId(),hash=Tokens.sha256(json.writeValueAsString(request));
        var previous=tasks.findByKey(userId,key).orElse(null);
        if(previous!=null)return identical(userId,projectId,previous.id(),hash);
        if("ORIGINAL_STORYBOARD_REORDER".equals(request.operation())&&projectRows.hasActiveMediaGeneration(userId,projectId))
            throw new BusinessException(ErrorCode.CONFLICT,"请先等已提交的图片或视频完成，再重排问题镜头");
        if(rows.active(projectId).isPresent()) {
            var acknowledged=tasks.findByKey(userId,key).orElse(null);
            if(acknowledged!=null)return identical(userId,projectId,acknowledged.id(),hash);
            throw new BusinessException(ErrorCode.CONFLICT,"本项目已有识别或分镜文字任务，请查看原任务，避免重复提交");
        }
        Resolved selected=selection(userId,request.textModelId(),request.reasoningEffort());
        if(request.priceVersionId()==null || selected.price().id()!=request.priceVersionId())
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"文字模型价格已变化，请重新查看并确认授权");
        var source=documents.find(projectId).orElseThrow(()->bad("请先保存当前剧本"));
        if(source.revision()!=request.expectedRevision())throw conflict();
        Map<String,Object> sourceDocument=json.readValue(source.documentJson(),MAP);
        Continuation continuation=request.parentTaskId()==null?null:continuationTransactions.execute(ignored->continuation(userId,projectId,request.operation(),
                request.parentTaskId(),selected.model().id(),selected.price().id(),request.reasoningEffort(),request.maxPoints(),sourceDocument,selected.model()));
        TextRouteProof expectedRouteProof=continuable(request.operation())
                ?continuation==null?units.resolveTextRouteProof(selected.model()):continuation.routeProof():null;
        if(continuable(request.operation())&&expectedRouteProof==null)
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,"无法核实本次服务连接，尚未提交文字任务");
        // Task metadata is derived from the stored authoring document, never trusted from imported JSON.
        sourceDocument.remove("targetShots");
        if(scriptCreation(request.operation())) {
            sourceDocument.putIfAbsent("script","");
            var brief=CreationStudioScriptPolicy.brief(sourceDocument.get("scriptBrief"),true);
            sourceDocument.put("scriptBrief",brief);
            if("SCRIPT_CREATE".equals(request.operation()))sourceDocument.put(StudioScriptTimingPolicy.AUTHORING_BUDGET,
                    StudioScriptTimingPolicy.authoringBudget((int)brief.get("durationSeconds"),videoDurationLimit(userId)));
        }
        sourceDocument.remove("originalRequest");
        sourceDocument.remove("continuation");
        sourceDocument.remove("originalReorderContext");
        sourceDocument.remove("originalCalibrationContext");
        sourceDocument.remove("resolvedOriginalSystem");
        sourceDocument.remove(CompatibleStoryboardPolicy.contextKey());
        if(original(request.operation())) {
            validateOriginalRequest(request.originalRequest(),sourceDocument,continuation!=null);
            if(continuable(request.operation())) {
                validateContinuationBinding(request.operation(),request.originalRequest(),request.clientRequestId(),projectId,request.textModelId());
                if(continuation!=null)validateContinuationRequest(request.originalRequest(),continuation);
                sourceDocument.put(continuationContext(request.operation()),reorderContext(request,selected.model(),expectedRouteProof));
                if(continuation!=null)sourceDocument.put("continuation",continuation.metadata());
            }
            if("ORIGINAL_ASSET_DESCRIPTION".equals(request.operation())) {
                var target=validateOriginalDescriptionSource(request.originalRequest(),sourceDocument);
                var frozen=request.originalRequest();var input=(Map<?,?>)frozen.get("input");var originalProject=(Map<?,?>)input.get("project");
                if(!target.id().equals(request.targetAssetId())||!request.clientRequestId().equals(frozen.get("singleRequestKey"))
                        ||!String.valueOf(request.textModelId()).equals(frozen.get("modelId"))||!String.valueOf(projectId).equals(originalProject.get("id")))
                    throw bad("原描述优化消息与目标、项目、模型或请求身份不一致");
            }
            if(request.originalRequest().get("maxOutputTokens") instanceof Number limit
                    && (selected.model().maxOutputTokens()==null||limit.intValue()>selected.model().maxOutputTokens()))
                throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED,"当前模型的输出上限不足以执行原请求，请选择支持该输出长度的模型");
            boolean assetMode=Set.of("asset-extraction-fast","asset-extraction-single").contains(java.util.Objects.toString(request.originalRequest().get("mode"),""));
            boolean coverageMode=request.originalRequest().get("outputContract") instanceof Map<?,?> contract&&"asset-coverage".equals(contract.get("kind"));
            if("ORIGINAL_ASSET_COVERAGE".equals(request.operation())!=coverageMode || "ORIGINAL_ASSETS".equals(request.operation())!=assetMode
                    ||("ORIGINAL_STORYBOARD_REORDER".equals(request.operation()) != "original-reorder-v1".equals(request.originalRequest().get("mode")))
                    ||("ORIGINAL_STORYBOARD_CALIBRATION".equals(request.operation()) != "original-storyboard-calibration-v1".equals(request.originalRequest().get("mode")))
                    ||("ORIGINAL_ASSET_DESCRIPTION".equals(request.operation()) != "original-asset-description-v1".equals(request.originalRequest().get("mode"))))throw bad("原创作操作与冻结消息不一致");
            sourceDocument.put("originalRequest",request.originalRequest());
        } else if(request.originalRequest()!=null)throw bad("当前操作不支持原版分镜请求");
        if(descriptionOperation(request.operation()))sourceDocument.put("targetAsset",target(sourceDocument,request.targetAssetId(),!"ORIGINAL_ASSET_DESCRIPTION".equals(request.operation())));
        if(storyboard(request.operation())) {
            sourceDocument.remove("storyboardVideoLimitSeconds");
            Integer videoLimit=videoDurationLimit(userId);
            if(videoLimit!=null)sourceDocument.put("storyboardVideoLimitSeconds",videoLimit);
        }
        if(targeted(request.operation()))sourceDocument.put("targetShots",refinementTargets(sourceDocument,request.targetShotIds()));
        if(promptWriting(request.operation()))sourceDocument.remove("storyboardVideoLimitSeconds");
        if(storyboard(request.operation())||promptWriting(request.operation()))sourceDocument.put(CompatibleStoryboardPolicy.contextKey(),CompatibleStoryboardPolicy.freeze(request.operation(),sourceDocument,
                sourceDocument.get("storyboardVideoLimitSeconds") instanceof Number limit?limit.intValue():null));
        if(fullStoryboard(request.operation()))StudioScriptTimingPolicy.preflightStoryboard(sourceDocument);
        String input=original(request.operation())?(String)request.originalRequest().get("content"):input(request.operation(),sourceDocument);
        var outputSchema=original(request.operation())?null:CreationStudioOutputSchema.forOperation(request.operation());
        String system=original(request.operation())?OriginalStoryboardStaticFrames.instructions(request.operation(),request.originalRequest()):CreationStudioOutputSchema.instructions(request.operation());
        if(original(request.operation())&&!system.equals(request.originalRequest().get("system")))sourceDocument.put("resolvedOriginalSystem",system);
        String sourceSnapshot=original(request.operation())||scriptCreation(request.operation())||"ASSET_DESCRIPTION".equals(request.operation())||storyboard(request.operation())||promptWriting(request.operation())
                ?json.writeValueAsString(sourceDocument):source.documentJson();
        if(((long)input.length()+system.length()+(outputSchema==null?0:json.writeValueAsString(outputSchema).length()))*2+2000>selected.model().contextWindow())
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED,"当前模型上下文不足以处理完整剧本，请分集处理或选择更大上下文模型");
        var authorizationRequest=new AuthorizationRequest(userId,key,"STUDIO",projectId,null,null,
                selected.model().id(),selected.price().id(),continuation==null?request.maxPoints()*CreditModels.MICRO:continuation.remainingMicro(),0,0,selected.model().isDev());
        // Serialize only this parent's single child authorization across backend processes before the existing key lookup/insert.
        var authorization=continuation==null?billing.authorize(authorizationRequest):continuationTransactions.execute(ignored->{
            var parent=continuation(userId,projectId,request.operation(),request.parentTaskId(),selected.model().id(),selected.price().id(),
                    request.reasoningEffort(),request.maxPoints(),null,selected.model());
            if(!parent.metadata().equals(continuation.metadata()))throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"首轮结算快照已变化，未提交新请求");
            return billing.authorize(authorizationRequest);
        });
        if(!"RESERVED".equals(authorization.status())) {
            var acknowledged=tasks.findByKey(userId,key).orElse(null);
            if(acknowledged!=null)return identical(userId,projectId,acknowledged.id(),hash);
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"上次授权已结束，请重新确认后提交");
        }
        record Created(long id,boolean fresh) { }
        Created created;
        try {
            created=(continuation==null?transactions:continuationTransactions).execute(ignored->{
                if(continuation!=null) {
                    var parent=continuation(userId,projectId,request.operation(),request.parentTaskId(),selected.model().id(),selected.price().id(),
                            request.reasoningEffort(),request.maxPoints(),null,selected.model());
                    if(!parent.metadata().equals(continuation.metadata()))throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"首轮结算快照已变化，未提交新请求");
                }
                var lockedAuthorization=billing.lockAuthorization(authorization.id());
                projectRows.lock(projectId).filter(p->p.userId()==userId).orElseThrow(BusinessException::notFound);
                if("ORIGINAL_STORYBOARD_REORDER".equals(request.operation())&&projectRows.hasActiveMediaGeneration(userId,projectId))
                    throw new BusinessException(ErrorCode.CONFLICT,"请先等已提交的图片或视频完成，再重排问题镜头");
                var existing=tasks.findByKey(userId,key).orElse(null);
                if(existing!=null){identical(userId,projectId,existing.id(),hash);return new Created(existing.id(),false);}
                if(!"RESERVED".equals(lockedAuthorization.status()))
                    throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"文字授权已结束，请重新确认后提交");
                var current=documents.lock(projectId).orElseThrow(CreationStudioAiService::conflict);
                if(current.revision()!=request.expectedRevision())throw conflict();
                if(continuation!=null)requireContinuationSource(request.operation(),continuation.source(),json.readValue(current.documentJson(),MAP));
                if(rows.active(projectId).isPresent())throw new BusinessException(ErrorCode.CONFLICT,"本项目已有识别或分镜文字任务，请查看原任务，避免重复提交");
                var now=clock.instant();GeneratedId id=new GeneratedId();
                creation.create(id,new TaskRow(0,userId,projectId,null,"STUDIO","RUNNING",key,null,null,
                        authorization.id(),selected.model().id(),selected.price().id(),0,1,null,null,null,null,
                        selected.model().isDev(),now,now),now);
                if(rows.insert(new Row(id.value(),projectId,request.operation(),current.revision(),hash,sourceSnapshot,null,now,now),now)!=1)
                    throw new IllegalStateException("创作文字任务快照保存失败");
                return new Created(id.value(),true);
            });
        } catch(RuntimeException failure) {
            // A concurrent retry may already own this shared authorization; never release its budget.
            transactions.executeWithoutResult(ignored->{
                var currentAuthorization=billing.lockAuthorization(authorization.id());
                projectRows.lock(projectId);
                if(tasks.findByKey(userId,key).isEmpty()&&"RESERVED".equals(currentAuthorization.status()))
                    billing.releaseUnused(authorization.id());
            });
            throw failure;
        }
        if(created==null)throw new IllegalStateException("创作文字任务创建失败");
        if(created.fresh()) {
            TaskRow task=tasks.find(created.id()).orElseThrow();
            try {
                units.start(new StartRequest(userId,task,projectId,"STUDIO",null,project.creatorId(),null,
                        selected.model(),request.reasoningEffort(),system,
                        input,List.of(),List.of(),List.of(),List.of(),4,
                        original(request.operation())&&request.originalRequest().get("maxOutputTokens") instanceof Number tokens?tokens.intValue():null,
                        original(request.operation()),expectedRouteProof,outputSchema));
            } catch(RuntimeException failure) {
                transactions.executeWithoutResult(ignored->{
                    billing.lockAuthorization(authorization.id());
                    var current=tasks.lockTask(task.id()).orElseThrow();
                    if(!"RUNNING".equals(current.status()))return;
                    if(tasks.unitByTask(task.id()).isPresent()) {
                        // The host may have accepted a request whose acknowledgement was lost.
                        tasks.updateStatus(task.id(),"UNKNOWN","STUDIO_START_UNKNOWN","文字任务启动结果待核实，请查看原任务，不要重复提交",clock.instant());
                    } else {
                        billing.releaseUnused(authorization.id());
                        tasks.updateStatus(task.id(),"FAILED","STUDIO_NOT_STARTED","文字模型未启动，已释放本次授权，请重新选择后提交",clock.instant());
                    }
                });
            }
        }
        return get(userId,projectId,created.id());
    }

    public Job get(long userId,long projectId,long taskId) {
        projects.get(userId,projectId);
        Row row=rows.find(projectId,taskId).orElseThrow(BusinessException::notFound);
        TaskRow task=tasks.find(taskId).filter(t->t.userId()==userId && t.projectId()!=null && t.projectId()==projectId)
                .orElseThrow(BusinessException::notFound);
        var source=json.readValue(row.sourceDocument(),MAP);
        String prefix="studio:"+projectId+":";
        String clientRequestId=task.idempotencyKey().startsWith(prefix)?task.idempotencyKey().substring(prefix.length()):null;
        Map<String,Object> result=row.resultJson()==null?null:json.readValue(row.resultJson(),MAP);
        if(result!=null) {
            result.remove("validatedRecoveredResult");result.remove("recoveryCandidate");
            if("STUDIO".equals(task.taskType())&&"FAILED".equals(task.status())&&"STUDIO_RESULT_INVALID".equals(task.errorCode())) {
                if((storyboard(row.operation())||promptWriting(row.operation()))&&CompatibleStoryboardPolicy.enabled(source)||"SCRIPT_CREATE".equals(row.operation()))
                    CompatibleStoryboardPolicy.diagnose(row.operation(),row.sourceDocument(),result);
                var unit=task.sdkUnitId()==null?tasks.unitByTask(task.id()):tasks.unit(task.sdkUnitId());
                if(unit.filter(value->value.taskId()==task.id()&&value.userId()==userId&&java.util.Objects.equals(value.projectId(),task.projectId())
                        &&(task.sdkUnitId()==null||task.sdkUnitId().equals(value.unitId()))
                        &&"STUDIO".equals(value.purpose())&&"COMPLETED".equals(value.status())).isPresent())
                    LegacyStudioResultCandidate.recover(row.operation(),row.sourceDocument(),result).ifPresent(candidate->{
                        result.put("validatedRecoveredResult",candidate);
                        result.put("recoveryCandidate",Map.of("kind","legacy-single-json-v1","taskId",task.id(),"sourceRevision",row.sourceRevision(),
                                "sourceFingerprint",Tokens.sha256(row.sourceDocument()),"modelResponseSha256",Tokens.sha256((String)result.get("modelResponse")),
                                "message","已按原任务冻结的原文、素材和当前结构校验找回候选；可先查看，应用前仍须核对当前草稿是否变化"));
                    });
            }
        }
        return new Job(task.id(),projectId,clientRequestId,row.operation(),row.sourceRevision(),(String)source.get("script"),task.status(),
                task.modelConfigId(),task.priceVersionId(),task.isDev(),result,
                task.errorCode(),safeError(task,result),row.createdAt(),task.updatedAt(),
                descriptionOperation(row.operation())?snapshotTarget(source.get("targetAsset")):null,
                targeted(row.operation())?maps(source.get("targetShots")):null,
                "ASSET_AUDIT".equals(row.operation())?maps(source.getOrDefault("assets",List.of())):null,
                original(row.operation())?originalRequest(source):null,
                source.get("continuation") instanceof Map<?,?> metadata&&metadata.get("parentTaskId") instanceof Number parent?parent.longValue():null,
                scriptCreation(row.operation())?CreationStudioScriptPolicy.brief(source.get("scriptBrief"),true):null,
                scriptCreation(row.operation())?java.util.Objects.toString(source.get("scriptDraft"),""):null,
                progressText(task));
    }

    private String progressText(TaskRow task) {
        if ("UNKNOWN".equals(task.status())) return "正在核实原模型请求…";
        if (!"RUNNING".equals(task.status()) && !"QUEUED".equals(task.status()) && !"CANCEL_REQUESTED".equals(task.status())) return null;
        if ("CANCEL_REQUESTED".equals(task.status())) return "正在等待原模型任务结束…";
        var unit = tasks.unitByTask(task.id()).filter(value -> value.userId()==task.userId() && "STUDIO".equals(value.purpose())
                && value.projectId()!=null && value.projectId().equals(task.projectId()));
        if (unit.isEmpty()) return "正在准备模型请求…";
        if ("STARTING".equals(unit.get().status())) return "正在启动模型任务…";
        return StudioProgressText.safe(unit.get().progressText());
    }

    public List<Job> recent(long userId,long projectId) {
        projects.get(userId,projectId);
        return rows.recent(projectId).stream().map(row->get(userId,projectId,row.taskId())).toList();
    }

    private Job identical(long userId,long projectId,long id,String hash) {
        Row previous=rows.find(projectId,id).orElseThrow(BusinessException::notFound);
        if(!previous.requestHash().equals(hash))throw new BusinessException(ErrorCode.CONFLICT,"请求标识已用于其他内容，请查看原任务或重新确认新请求");
        return get(userId,projectId,id);
    }

    private record Continuation(long parentTaskId,Map<String,Object> source,Map<String,Object> original,
            String raw,long initialCapMicro,long firstSettledMicro,long remainingMicro,TextRouteProof routeProof) {
        Map<String,Object> metadata() { return Map.of("parentTaskId",parentTaskId,"initialCapMicro",initialCapMicro,
                "firstSettledMicro",firstSettledMicro,"remainingMicro",remainingMicro); }
    }
    private static void validateParentOperation(String operation,Long parentTaskId) {
        if(parentTaskId!=null&&(parentTaskId<1||!continuable(operation)))
            throw bad("只有局部重排或全片校准第二轮可以关联有效首轮任务");
    }
    private static boolean continuable(String operation) {
        return "ORIGINAL_STORYBOARD_REORDER".equals(operation)||"ORIGINAL_STORYBOARD_CALIBRATION".equals(operation);
    }
    private static String continuationContext(String operation) {
        return "ORIGINAL_STORYBOARD_CALIBRATION".equals(operation)?"originalCalibrationContext":"originalReorderContext";
    }
    /** Called inside short transactions. Parent authorization is always locked before parent task and child authorization. */
    private Continuation continuation(long userId,long projectId,String operation,long parentTaskId,long modelId,long priceId,String effort,
            long maxPoints,Map<String,Object> currentSource,ModelRow selectedModel) {
        if(billingRows==null)throw new IllegalStateException("缺少重排账本读取器");
        var before=tasks.find(parentTaskId).filter(task->task.userId()==userId&&java.util.Objects.equals(task.projectId(),projectId))
                .orElseThrow(BusinessException::notFound);
        if(before.authorizationId()==null)throw bad("首轮任务没有预算记录，不能建立修正任务");
        var auth=billing.lockAuthorization(before.authorizationId());
        var task=tasks.lockTask(parentTaskId).filter(value->value.userId()==userId&&java.util.Objects.equals(value.projectId(),projectId)
                &&java.util.Objects.equals(value.authorizationId(),auth.id())).orElseThrow(BusinessException::notFound);
        var parent=rows.find(projectId,parentTaskId).orElseThrow(BusinessException::notFound);
        Map<String,Object> source=json.readValue(parent.sourceDocument(),MAP),original=originalRequest(source);
        if(!operation.equals(parent.operation())||!continuable(operation)||source.containsKey("continuation")||original==null)
            throw bad("只能从同类首轮建立一次修正任务");
        validateOriginalRequest(original,source);
        if(!"SUCCEEDED".equals(task.status())||!("SETTLED".equals(auth.status())||"RELEASED".equals(auth.status())))
            throw new BusinessException(ErrorCode.CONFLICT,"首轮任务或费用仍待核实，请查询原任务后继续");
        if(parent.resultJson()==null||!(json.readValue(parent.resultJson(),MAP).get("originalResponse") instanceof String raw)||raw.isBlank())
            throw bad("首轮原始回包缺失，不能建立修正任务");
        if(!(source.get(continuationContext(operation)) instanceof Map<?,?> context))
            throw bad("历史首轮缺少冻结调用记录，不能扩展第二轮；原结果已保留");
        var routeProof=TextRouteProof.retained(context.get("resolvedRouteProof"));
        if(!routeProof.equals(units.resolveTextRouteProof(selectedModel)))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"首轮服务连接已变化，不能自动换上游修正；原结果已保留");
        if(auth.userId()!=userId||!java.util.Objects.equals(auth.projectId(),projectId)||auth.modelConfigId()!=modelId||auth.priceVersionId()!=priceId
                ||!java.util.Objects.equals(task.modelConfigId(),modelId)||!java.util.Objects.equals(task.priceVersionId(),priceId)
                ||number(context.get("textModelId"))!=modelId||number(context.get("priceVersionId"))!=priceId
                ||number(context.get("maxPoints"))!=maxPoints||auth.maxMicro()!=maxPoints*CreditModels.MICRO
                ||!java.util.Objects.equals(context.get("reasoningEffort"),effort)
                ||!java.util.Objects.equals(context.get("physicalRoute"),physicalRoute(selectedModel,original)))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"修正必须沿用首轮模型、价格、思考强度和总预算");
        if(!(context.get("clientRequestId") instanceof String contextKey))throw bad("首轮请求身份不完整，不能建立修正任务");
        String parentKey="studio:"+projectId+":"+contextKey;
        if(!parentKey.equals(task.idempotencyKey()))throw bad("首轮请求身份不完整，不能建立修正任务");
        validateContinuationBinding(operation,original,contextKey,projectId,modelId);
        long remaining=OriginalReorderContinuationBudgetPolicy.remainingMicro(auth,billingRows.allocations(auth.id()));
        if(currentSource!=null)requireContinuationSource(operation,source,currentSource);
        return new Continuation(parentTaskId,source,original,raw,auth.maxMicro(),auth.settledMicro(),remaining,routeProof);
    }
    private static long number(Object value) {
        return value instanceof Number number&&Double.isFinite(number.doubleValue())&&number.doubleValue()==number.longValue()?number.longValue():Long.MIN_VALUE;
    }
    private static Map<String,Object> reorderContext(RunRequest request,ModelRow model,TextRouteProof routeProof) {
        var context=new java.util.LinkedHashMap<String,Object>();
        context.put("textModelId",request.textModelId());context.put("priceVersionId",request.priceVersionId());
        context.put("maxPoints",request.maxPoints());context.put("reasoningEffort",request.reasoningEffort());
        context.put("clientRequestId",request.clientRequestId());context.put("physicalRoute",physicalRoute(model,request.originalRequest()));
        context.put("resolvedRouteProof",routeProof.snapshot());return context;
    }
    private static Map<String,Object> physicalRoute(ModelRow model,Map<String,Object> original) {
        var route=new java.util.LinkedHashMap<String,Object>();
        route.put("modelCode",model.code());route.put("model",model.modelId());route.put("adapter",model.protocol());
        route.put("contextWindow",model.contextWindow());
        route.put("maxOutputTokens",original.get("maxOutputTokens") instanceof Number tokens?Math.min(model.maxOutputTokens(),tokens.intValue()):model.maxOutputTokens());
        return route;
    }
    private static void requireContinuationSource(String operation,Map<String,Object> source,Map<String,Object> current) {
        if("ORIGINAL_STORYBOARD_CALIBRATION".equals(operation)) {
            validateCalibrationSource(originalRequest(source),current);
            return;
        }
        for(String key:List.of("script","assets","settings","shots","originalStoryboard"))
            if(!java.util.Objects.equals(source.get(key),current.get(key)))
                throw new BusinessException(ErrorCode.VERSION_CONFLICT,"剧本、设定、分镜或媒体已变化，首轮结果已保留");
    }
    private static void validateReorderBinding(Map<String,Object> original,String requestKey,long projectId,long modelId) {
        if(requestKey==null||!requestKey.equals(original.get("singleRequestKey"))
                ||!String.valueOf(modelId).equals(original.get("modelId"))||!(original.get("input") instanceof Map<?,?> input)
                ||!requestKey.equals(input.get("singleRequestKey"))||!String.valueOf(modelId).equals(input.get("modelId"))
                ||!(input.get("project") instanceof Map<?,?> project)||!String.valueOf(projectId).equals(project.get("id")))
            throw bad("局部重排消息与任务模型、项目或请求标识不一致");
    }
    private static void validateContinuationBinding(String operation,Map<String,Object> original,String requestKey,long projectId,long modelId) {
        if("ORIGINAL_STORYBOARD_REORDER".equals(operation)) {
            validateReorderBinding(original,requestKey,projectId,modelId);return;
        }
        if(requestKey==null||!requestKey.equals(original.get("singleRequestKey"))
                ||!String.valueOf(modelId).equals(original.get("modelId"))||!(original.get("input") instanceof Map<?,?> input)
                ||!(input.get("scope") instanceof Map<?,?> scope)||!String.valueOf(modelId).equals(scope.get("modelId"))
                ||!(input.get("project") instanceof Map<?,?> project)||!String.valueOf(projectId).equals(project.get("id")))
            throw bad("全片校准消息与任务模型、项目或请求标识不一致");
    }
    private static void validateContinuationRequest(Map<String,Object> child,Continuation parent) {
        if(number(child.get("attempt"))!=2||!java.util.Objects.equals(child.get("priorResponses"),List.of(parent.raw())))
            throw bad("第二轮只能重放服务器保存的首轮原始回包");
        var first=new java.util.LinkedHashMap<>(parent.original());var second=new java.util.LinkedHashMap<>(child);
        for(String key:List.of("attempt","priorResponses","singleRequestKey","parentTaskId","system","content","input")) { first.remove(key);second.remove(key); }
        if(!first.equals(second))throw bad("修正的原始来源、范围或设置与首轮不一致");
        var firstInput=new java.util.LinkedHashMap<>((Map<?,?>)parent.original().get("input"));
        var secondInput=new java.util.LinkedHashMap<>((Map<?,?>)child.get("input"));
        // R5 binds its per-round transport key inside input; TR's input stays completely frozen.
        if("original-reorder-v1".equals(child.get("mode"))) { firstInput.remove("singleRequestKey");secondInput.remove("singleRequestKey"); }
        if(!firstInput.equals(secondInput))throw bad("修正的原始镜头输入与首轮不一致");
        if("original-storyboard-calibration-v1".equals(child.get("mode"))&&number(child.get("parentTaskId"))!=parent.parentTaskId())
            throw bad("校准修正缺少服务器生成的首轮任务身份");
        // Exact yC/gC prompt derivation is verified in the frontend original driver, the same trust boundary as phase one.
    }

    private Resolved selection(long userId,Long modelId,String effort) {
        if(modelId==null)throw bad("请明确选择本次文字模型");
        Resolved selected=catalog.resolve(userId,Kind.TEXT,modelId);
        if(effort!=null && !selected.model().efforts().contains(effort))
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED,"当前文字模型不支持所选思考强度");
        if(selected.model().contextWindow()==null || selected.model().contextWindow()<=0
                || selected.model().maxOutputTokens()==null || selected.model().maxOutputTokens()<=0)
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,"文字模型缺少上下文或输出上限配置");
        return selected;
    }

    private String input(String operation,Map<String,Object> document) {
        Object value=document.get("script");
        if(scriptCreation(operation)) {
            var input=new java.util.LinkedHashMap<String,Object>();input.put("operation",operation);
            input.put("scriptBrief",CreationStudioScriptPolicy.brief(document.get("scriptBrief"),true));
            if("SCRIPT_CREATE".equals(operation)){
                input.put("script",value instanceof String script?script:"");
                input.put(StudioScriptTimingPolicy.AUTHORING_BUDGET,document.get(StudioScriptTimingPolicy.AUTHORING_BUDGET));
            }
            return json.writeValueAsString(input);
        }
        if(!(value instanceof String script)||script.isBlank()||script.length()>50000)throw bad("请提供1至50000字的剧本");
        if(promptWriting(operation))return videoPromptInput(document);
        if(storyboard(operation) && (!script.equals(document.get("analysedScript"))
                || !(document.get("beats") instanceof List<?> beats)||beats.isEmpty()))
            throw bad("请先识别当前剧本的原文段落并保存，再生成分镜");
        var input=new java.util.LinkedHashMap<String,Object>();
        input.put("operation",operation);input.put("script",script);
        input.put("assets",document.getOrDefault("assets",List.of()));
        input.put("settings",document.getOrDefault("settings",Map.of()));
        if(storyboard(operation)) {
            input.put("assets",CompatibleStoryboardPolicy.providerAssets(document.getOrDefault("assets",List.of())));
            var providerSettings=CompatibleStoryboardPolicy.providerSettings(document.getOrDefault("settings",Map.of()));
            Double target=StudioTargetDuration.resolve(document);
            if(target!=null){input.put("targetDurationSeconds",target);providerSettings.put("targetDurationSeconds",target);}
            else providerSettings.remove("targetDurationSeconds");
            input.put("settings",providerSettings);
            if(target!=null&&!refinement(operation))input.put("dialogueBudget",StudioScriptTimingPolicy.dialogueBudget(script,target));
            if(refinement(operation)) {
                Double local=StudioTargetDuration.scope(operation,document);if(local!=null)input.put("scopeDurationSeconds",local);
            }
            input.put("beats",CompatibleStoryboardPolicy.providerBeats(document.get("beats")));
            input.put("compatibility",document.get(CompatibleStoryboardPolicy.contextKey()));
            input.put("currentStoryboards",CompatibleStoryboardPolicy.providerShots(document.getOrDefault("shots",List.of())));
            if(document.get("storyboardVideoLimitSeconds") instanceof Number limit) {
                int max=Math.min(30,limit.intValue());input.put("maxShotDurationSeconds",max);
                if(input.get("settings") instanceof Map<?,?> settings) {
                    var boundedSettings=new java.util.LinkedHashMap<String,Object>();
                    settings.forEach((key,item)->boundedSettings.put(String.valueOf(key),item));
                    if(settings.get("durationSeconds") instanceof Number duration&&Double.isFinite(duration.doubleValue())&&duration.doubleValue()>0)
                        boundedSettings.put("durationSeconds",Math.min(duration.doubleValue(),max));
                    input.put("settings",boundedSettings);
                }
            }
        }
        if("ASSET_AUDIT".equals(operation))input.put("sourceRows",CreationStudioAiResult.sourceRows(script));
        if(refinement(operation))input.put("targetShots",CompatibleStoryboardPolicy.providerShots(document.get("targetShots")));
        if("STORYBOARD_REGENERATE".equals(operation))input.put("originalStoryboards",CompatibleStoryboardPolicy.providerShots(document.getOrDefault("shots",List.of())));
        if("ASSET_DESCRIPTION".equals(operation))input.put("targetAsset",document.get("targetAsset"));
        String serialized=json.writeValueAsString(input);
        if(serialized.length()>95000)throw bad("剧本和设定合计过长，请按剧集拆分后再识别");
        return serialized;
    }

    private static DescriptionTarget target(Map<String,Object> document,String id,boolean protectFixed) {
        if(!(document.get("assets") instanceof List<?> assets))throw bad("目标设定不存在，请刷新当前项目");
        var matches=assets.stream().filter(item->item instanceof Map<?,?> asset&&id.equals(asset.get("id"))).toList();
        if(matches.size()!=1)throw bad("目标设定不存在或编号重复，请刷新当前项目");
        if(protectFixed&&matches.getFirst() instanceof Map<?,?> asset&&Boolean.TRUE.equals(asset.get("identityLocked")))throw bad("设定已固定，请先解锁再优化描述");
        return snapshotTarget(matches.getFirst());
    }
    private List<Map<String,Object>> refinementTargets(Map<String,Object> document,List<String> requested) {
        if(!java.util.Objects.equals(document.get("script"),document.get("storyboardSourceScript")))throw bad("现有分镜对应旧剧本，请先重新编排");
        List<Map<String,Object>> shots=maps(document.get("shots"));
        if(shots.isEmpty()||shots.size()>300)throw bad("请先编排分镜再进行细化或优化");
        var allIds=new java.util.HashSet<String>();
        for(var shot:shots)if(!(shot.get("id") instanceof String id)||id.isBlank()||id.length()>100||!allIds.add(id))
            throw bad("分镜编号无效或重复，请重新保存");
        if(requested!=null&&!allIds.containsAll(requested))throw bad("选中的分镜不存在，请刷新当前项目");
        return shots.stream().filter(shot->requested==null||requested.contains(shot.get("id"))).toList();
    }
    private static List<Map<String,Object>> maps(Object value) {
        if(!(value instanceof List<?> list))throw bad("创作快照结构无效，请重新保存");
        var result=new java.util.ArrayList<Map<String,Object>>();
        for(Object item:list) {
            if(!(item instanceof Map<?,?> map)||map.keySet().stream().anyMatch(key->!(key instanceof String)))throw bad("创作快照结构无效，请重新保存");
            var copy=new java.util.LinkedHashMap<String,Object>();map.forEach((key,v)->copy.put((String)key,v));result.add(copy);
        }
        return result;
    }
    private static boolean scriptCreation(String operation){return "SCRIPT_CREATE".equals(operation)||"SCRIPT_RECOMMEND".equals(operation);}
    static boolean storyboard(String operation){return Set.of("STORYBOARD","STORYBOARD_SPLIT","STORYBOARD_DETAIL","STORYBOARD_REFINE","STORYBOARD_REGENERATE").contains(java.util.Objects.toString(operation,""));}
    static boolean refinement(String operation){return "STORYBOARD_DETAIL".equals(operation)||"STORYBOARD_REFINE".equals(operation);}
    static boolean promptWriting(String operation){return "VIDEO_PROMPT".equals(operation);}
    static boolean targeted(String operation){return refinement(operation)||promptWriting(operation);}
    private String videoPromptInput(Map<String,Object> document){
        StudioVideoPrompt.frozenTargets(document);
        var input=new java.util.LinkedHashMap<String,Object>();input.put("operation","VIDEO_PROMPT");input.put("script",document.get("script"));
        input.put("assets",CompatibleStoryboardPolicy.providerAssets(document.getOrDefault("assets",List.of())));
        var settings=CompatibleStoryboardPolicy.providerSettings(document.getOrDefault("settings",Map.of()));
        Double target=StudioTargetDuration.resolve(document);if(target!=null){input.put("targetDurationSeconds",target);settings.put("targetDurationSeconds",target);}else settings.remove("targetDurationSeconds");
        Double scope=StudioTargetDuration.scope("VIDEO_PROMPT",document);if(scope!=null)input.put("scopeDurationSeconds",scope);input.put("settings",settings);
        input.put("beats",CompatibleStoryboardPolicy.providerBeats(document.get("beats")));
        var targets = CompatibleStoryboardPolicy.providerShots(document.get("targetShots"));
        String referenceMode=StudioFirstFrameDecision.referenceMode(document);
        input.put("referenceMode", "text".equals(referenceMode) ? "first" : referenceMode);
        var predecessorById = StudioFirstFrameDecision.predecessors(document);
        var allowedModes = StudioFirstFrameDecision.allowedForTargets(document);
        var authoredTargets = maps(document.get("targetShots"));
        var manualFrames = new java.util.HashSet<Object>();
        for (var shot : authoredTargets) {
            if (StudioFirstFrameDecision.hasManualFrame(shot)) manualFrames.add(shot.get("id"));
        }
        for (var shot : targets) {
            // A fresh rewrite uses the author's direction, not the old generated prose.
            shot.remove("videoPrompt");
            var modes=allowedModes.get(shot.get("id"));
            shot.put("allowedFirstFrameModes", modes);
            if (!modes.contains("PREVIOUS_TAIL")) {
                if (manualFrames.contains(shot.get("id"))) shot.put("hasManualFirstFrame", true);
                continue;
            }
            var previous = predecessorById.get(shot.get("id"));
            if (previous == null) continue;
            var endState = new java.util.LinkedHashMap<String,Object>();
            for (String field : List.of("id", "sceneName", "episodeId", "characters", "characterLooks", "endState")) {
                if (previous.containsKey(field)) endState.put(field, previous.get(field));
            }
            shot.put("previousShotEndState", endState);
        }
        input.put("targetShots", targets);
        input.put("compatibility",document.get(CompatibleStoryboardPolicy.contextKey()));
        var references=new java.util.ArrayList<Map<String,Object>>();
        for(var asset:maps(document.getOrDefault("assets",List.of()))){
            var metadata=new java.util.LinkedHashMap<String,Object>();
            for(String field:List.of("id","kind","name","identityId","lookStage","assetId","mainReferenceAssetId","referenceAssetIds"))if(asset.containsKey(field))metadata.put(field,asset.get(field));
            references.add(metadata);
        }
        input.put("referenceImageMetadata",references);
        String serialized=json.writeValueAsString(input);if(serialized.length()>95000)throw bad("选中镜头和设定过长，请缩小视频正文编写范围");return serialized;
    }
    private Integer videoDurationLimit(long userId) {
        // Reading a configured video model's capability never authorizes or starts video generation.
        try {
            Resolved selected=catalog.resolve(userId,Kind.VIDEO,null);
            if(selected!=null&&!selected.model().isDev()&&selected.model().maxDurationSeconds()!=null&&selected.model().maxDurationSeconds()>0)
                return selected.model().maxDurationSeconds();
        } catch(BusinessException unavailable) { /* Standalone text storyboarding remains available. */ }
        return null;
    }
    private static DescriptionTarget snapshotTarget(Object value) {
        // The exact original text is retained for the client's stale-result check.
        if(value instanceof DescriptionTarget target)return target;
        if(!(value instanceof Map<?,?> asset)||!(asset.get("id") instanceof String id)||id.isBlank()||id.length()>100
                ||!(asset.get("kind") instanceof String kind)||!Set.of("character","scene","prop").contains(kind)
                ||!(asset.get("name") instanceof String name)||name.isBlank()||name.length()>100
                ||!(asset.get("description") instanceof String description)||description.length()>2000)
            throw bad("目标设定格式无效，请检查名称与描述");
        return new DescriptionTarget(id,kind,name,description);
    }

    @Override public boolean supports(String purpose){return "STUDIO".equals(purpose);}

    @Override public void complete(AgentUnitRow unit,TaskRow task,UnitResult result) {
        if(unit.projectId()==null || task.projectId()==null || !unit.projectId().equals(task.projectId()))
            throw BusinessException.notFound();
        Row row=rows.find(task.projectId(),task.id()).orElseThrow(BusinessException::notFound);
        if("completed".equals(result.status())) {
            Map<String,Object> normalized;
            try {
                normalized=CreationStudioAiResult.validate(json,row.operation(),row.sourceDocument(),result.finalText());
            } catch(RuntimeException invalid) {
                var source=json.readValue(row.sourceDocument(),MAP);String reason="模型结果未通过结构或原文校验";
                if((storyboard(row.operation())||promptWriting(row.operation()))&&CompatibleStoryboardPolicy.enabled(source)||"SCRIPT_CREATE".equals(row.operation())) {
                    var retained=CompatibleStoryboardPolicy.failure(source,result.finalText(),invalid);
                    String controlled=CompatibleStoryboardPolicy.diagnosticMessage(retained);if(controlled!=null)reason=controlled;
                    rows.result(task.id(),json.writeValueAsString(retained),clock.instant());
                }
                tasks.updateStatus(task.id(),"FAILED","STUDIO_RESULT_INVALID",reason+"，原草稿未修改；本轮已产生的文字用量按实际结算",clock.instant());
                return;
            }
            rows.result(task.id(),json.writeValueAsString(normalized),clock.instant());
            tasks.updateStatus(task.id(),"SUCCEEDED",null,null,clock.instant());
            tasks.updateProgress(task.id(),1,1,clock.instant());
        } else {
            boolean cancelled="cancelled".equals(result.status());
            var upstream=com.vimix.agent.model.TextModelFailure.from(result.error());
            boolean timeout=!cancelled && result.error()!=null && java.util.regex.Pattern.compile("(?i)(?:run\\s*time limit|recovery time limit|timeout|timed out)").matcher(result.error()).find();
            tasks.updateStatus(task.id(),cancelled?"CANCELLED":"FAILED",cancelled?null:upstream!=null?upstream.code():timeout?"STUDIO_MODEL_TIMEOUT":"STUDIO_MODEL_FAILED",
                    cancelled?null:upstream!=null?upstream.message():timeout?"模型响应超时，本轮未保存新的创作结果，原草稿未修改；已产生的用量按实际结算":"本轮文字模型未完成，原草稿未修改；已产生的用量按实际结算",clock.instant());
        }
    }

    @Scheduled(fixedDelay=60000L,initialDelay=30000L)
    public void recoverUnstarted() {
        for(long id:rows.interrupted(clock.instant().minusSeconds(60))) {
            TaskRow task=tasks.find(id).orElse(null);if(task==null||task.authorizationId()==null)continue;
            transactions.executeWithoutResult(ignored->{
                billing.lockAuthorization(task.authorizationId());
                var current=tasks.lockTask(id).orElse(null);
                if(current==null||!"RUNNING".equals(current.status())||current.sdkUnitId()!=null)return;
                billing.releaseUnused(task.authorizationId());
                tasks.updateStatus(id,"FAILED","STUDIO_NOT_STARTED","服务重启中断了文字准备，未启动模型，已释放授权",clock.instant());
            });
        }
    }

    private static String safeError(TaskRow task,Map<String,Object> result) {
        if(task.errorCode()==null)return null;
        if("STUDIO_RESULT_INVALID".equals(task.errorCode())) {
            String controlled=CompatibleStoryboardPolicy.diagnosticMessage(result);
            if(controlled!=null)return controlled+"；原草稿未修改，已产生的文字用量按实际结算";
        }
        var upstream=com.vimix.agent.model.TextModelFailure.from(task.errorCode());
        if(upstream!=null)return upstream.message();
        return switch(task.errorCode()) {
            case "WAITING_STOPPED"->"已结束原结果等待，已有内容保留；原用量仍待核实，可重新授权继续";
            case "STUDIO_MODEL_TIMEOUT"->"模型响应超时，本轮未保存新的创作结果，原草稿未修改；已产生的用量按实际结算";
            case "STUDIO_RESULT_INVALID"->"模型结果未通过结构或原文校验，原草稿未修改；已产生的文字用量按实际结算";
            case "STUDIO_NOT_STARTED"->"文字模型未启动，已释放授权，请重新确认后提交";
            case "STUDIO_START_UNKNOWN","UNIT_STALE"->"文字任务结果待核实，请查看原任务，不要重复提交";
            default->"本轮文字任务未完成，原草稿未修改；已产生的用量按实际结算";
        };
    }
    private static boolean descriptionOperation(String operation) {return "ASSET_DESCRIPTION".equals(operation)||"ORIGINAL_ASSET_DESCRIPTION".equals(operation);}
    private static boolean fullStoryboard(String operation){return Set.of("STORYBOARD","STORYBOARD_SPLIT","STORYBOARD_REGENERATE").contains(operation);}
    private static void checkOperation(String value){if(!Set.of("SCRIPT_CREATE","SCRIPT_RECOMMEND","ASSETS","ASSET_AUDIT","ASSET_DESCRIPTION","VIDEO_PROMPT","ORIGINAL_ASSET_DESCRIPTION","ORIGINAL_STORYBOARD","ORIGINAL_STORYBOARD_REORDER","ORIGINAL_STORYBOARD_CALIBRATION","ORIGINAL_ASSETS","ORIGINAL_ASSET_COVERAGE").contains(java.util.Objects.toString(value,""))&&!storyboard(value))throw bad("请选择剧本创作、设定识别、素材校对、描述优化、分镜或视频正文操作");}
    private static boolean original(String operation) { return "ORIGINAL_ASSET_DESCRIPTION".equals(operation)||"ORIGINAL_STORYBOARD".equals(operation)||"ORIGINAL_STORYBOARD_REORDER".equals(operation)||"ORIGINAL_STORYBOARD_CALIBRATION".equals(operation)||"ORIGINAL_ASSETS".equals(operation)||"ORIGINAL_ASSET_COVERAGE".equals(operation); }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> originalRequest(Map<String,Object> source) {
        return source.get("originalRequest") instanceof Map<?,?> map?(Map<String,Object>)map:null;
    }
    /** These are the original client's portable legacy requests. The private
     * segment/director-staged server protocols must never be sent to a text model. */
    static void validateOriginalRequest(Map<String,Object> request,Map<String,Object> source) {
        validateOriginalRequest(request,source,false);
    }
    /** TR's Od/ys guards use semantic inputs, not R5's full authoring/backup snapshot lock.
     * The original frontend driver replays/validates the exact A5/gC messages; this admission
     * policy only binds their retained evidence to the saved owner/project document. */
    private static void validateCalibrationSource(Map<String,Object> request,Map<String,Object> source) {
        OriginalCalibrationSourcePolicy.validate(request,source);
    }
    private static void validateOriginalRequest(Map<String,Object> request,Map<String,Object> source,boolean continuation) {
        if(request!=null&&"original-storyboard-calibration-v1".equals(request.get("mode"))) {
            validateCalibrationSource(request,source);
            if(number(request.get("attempt"))!=(continuation?2:1)
                    ||!(request.get("priorResponses") instanceof List<?> replies)||(continuation?replies.size()!=1:!replies.isEmpty())
                    ||!continuation&&request.get("parentTaskId")!=null
                    ||continuation&&number(request.get("parentTaskId"))<1)
                throw bad("全片校准只支持首轮及其一次原回包修正");
            return;
        }
        boolean reorder=request!=null&&"original-reorder-v1".equals(request.get("mode"));
        boolean coverage=request!=null&&request.get("outputContract") instanceof Map<?,?> contract&&"asset-coverage".equals(contract.get("kind"));
        boolean assets=request!=null&&Set.of("asset-extraction-fast","asset-extraction-single").contains(java.util.Objects.toString(request.get("mode"),""));
        boolean description=request!=null&&"original-asset-description-v1".equals(request.get("mode"));
        var templates=reorder?Set.of("智能导演分镜","短剧专用15秒分镜","短剧专用30秒分镜","短剧15秒分镜专用","老马AI短剧","短剧专用","首尾帧（弯弓重排）","标准分镜","自由创作")
                :Set.of("短剧15秒分镜专用","老马AI短剧","短剧专用","首尾帧（弯弓重排）","标准分镜","自由创作");
        if(request==null || !(request.get("version") instanceof Number version) || version.doubleValue()!=1.0
                || request.get("mode")!=null&&!reorder&&!assets&&!description
                || !assets&&!coverage&&!description&&!templates.contains(java.util.Objects.toString(request.get("template"),""))
                || !(request.get("system") instanceof String system) || system.isBlank() || system.length()>300000
                || !(request.get("content") instanceof String content) || content.isBlank() || content.length()>500000
                || !java.util.Objects.equals(request.get("sourceScript"),source.get("script"))
                || !java.util.Objects.equals(request.get("sourceAssets"),source.getOrDefault("assets",List.of()))
                || !java.util.Objects.equals(request.get("sourceSettings"),source.get("settings"))
                || !(request.get("input") instanceof Map<?,?>))throw bad("原版分镜请求与当前保存版本不一致，尚未提交");
        Object output=request.get("maxOutputTokens");
        if(output!=null&&(!(output instanceof Number limit)||limit.doubleValue()!=limit.intValue()||limit.intValue()<1||limit.intValue()>1000000))throw bad("原消息输出上限无效，尚未提交");
        if(description)validateOriginalDescriptionSource(request,source);
        if(reorder && (!(request.get("attempt") instanceof Number attempt)||attempt.doubleValue()!=(continuation?2.0:1.0)
                ||!(request.get("priorResponses") instanceof List<?> replies)||(continuation?replies.size()!=1:!replies.isEmpty())
                ||!continuation&&!java.util.Objects.equals(request.get("flowKey"),request.get("singleRequestKey"))
                ||!java.util.Objects.equals(request.get("sourceShots"),source.get("shots"))
                ||!java.util.Objects.equals(request.get("sourceOriginalState"),source.get("originalStoryboard"))
                ||!(request.get("sourceOriginalState") instanceof Map<?,?>)
                ||!(request.get("targetShotIds") instanceof List<?> ids)||ids.isEmpty()||ids.size()>8
                ||ids.stream().anyMatch(id->!(id instanceof String text)||text.isBlank())||new java.util.HashSet<>(ids).size()!=ids.size()))
            throw bad("局部重排只能使用当前原始分镜快照和首轮授权，未提交新请求");
    }
    private static DescriptionTarget validateOriginalDescriptionSource(Map<String,Object> request,Map<String,Object> source) {
        if(number(request.get("maxOutputTokens"))!=8192||request.containsKey("parentTaskId")||request.containsKey("attempt")||request.containsKey("priorResponses")
                ||!(request.get("input") instanceof Map<?,?> input)||!(input.get("project") instanceof Map<?,?> project)
                ||!java.util.Objects.equals(project.get("scriptText"),source.get("script"))
                ||!(input.get("target") instanceof Map<?,?> requested)||!(requested.get("id") instanceof String id)||id.isBlank()
                ||!(request.get("outputContract") instanceof Map<?,?> contract)||!"asset-description".equals(contract.get("kind"))
                ||!(contract.get("visualStyle") instanceof Map<?,?> style)||!java.util.Objects.equals(style,project.get("visualStyle"))
                ||!(style.get("presetId") instanceof String preset)||preset.isBlank()||!(style.get("customPrompt") instanceof String custom)||custom.length()>20000)
            throw bad("原描述优化冻结消息不完整，尚未提交");
        String kind=switch(java.util.Objects.toString(requested.get("kind"),"")) {case "characters"->"character";case "scenes"->"scene";case "props"->"prop";default->throw bad("原描述优化素材类型无效");};
        var actual=target(source,id,false);
        if(!actual.kind().equals(kind)||!actual.name().equals(requested.get("name"))||!actual.description().equals(requested.get("description"))
                ||!java.util.Objects.equals(contract.get("assetKind"),requested.get("kind"))||!actual.name().equals(contract.get("assetName")))
            throw bad("原描述优化目标与当前保存设定不一致，尚未提交");
        for(var entry:Map.of("characters","character","scenes","scene","props","prop").entrySet()) {
            var assets=maps(source.get("assets")).stream().filter(asset->entry.getValue().equals(asset.get("kind"))).toList();
            if(!java.util.Objects.equals(assets,project.get(entry.getKey())))throw bad("原描述优化输入与冻结素材不一致，尚未提交");
        }
        return actual;
    }
    private static long points(Long value){if(value==null||value<1||value>500)throw bad("请明确确认1至500积分的文字授权上限");return value;}
    private static BusinessException bad(String text){return new BusinessException(ErrorCode.BAD_REQUEST,text);}
    private static BusinessException conflict(){return new BusinessException(ErrorCode.VERSION_CONFLICT,"剧本已更新，请保存当前版本后重新确认文字任务");}
}
