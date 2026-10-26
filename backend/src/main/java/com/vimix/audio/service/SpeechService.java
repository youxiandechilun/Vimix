package com.vimix.audio.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.mapper.AudioMapper;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.*;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.ModelOption;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationService.TaskCard;
import com.vimix.workbench.service.MediaTaskCompletionService;
import com.vimix.workbench.service.GenerationRunner;
import com.vimix.workbench.service.ProjectService;
import com.vimix.workbench.service.TaskCreationService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 独立口播生成复用现有计费授权、任务、候选和五分钟未交付释放策略。 */
@Service
public class SpeechService {
    public record Request(Long modelId,String text,String voice,double speed) { }
    public record Quote(long modelId,String displayName,long priceVersionId,long unitPriceMicro,long maxMicro,int characters,String fingerprint) { }
    public record Submit(Long modelId,String text,String voice,double speed,Quote quote,String idempotencyKey) { }
    public record Options(List<ModelOption> models,List<String> voices,int maxCharacters) { }
    private record Frozen(Request request,String modelVersion,java.time.Instant connectionVersion,long priceVersionId) { }
    private record Accepted(TaskRow task,boolean created) { }
    private static final Logger log=LoggerFactory.getLogger(SpeechService.class);
    private final ProjectService projects;
    private final ProjectMapper projectMapper;
    private final ModelCatalogService catalog;
    private final ModelConnectionMapper connections;
    private final TaskMapper tasks;
    private final TaskCreationService taskCreation;
    private final AudioMapper audio;
    private final BillingService billing;
    private final MediaTaskCompletionService completion;
    private final SecretResolver secrets;
    private final OpenAiSpeechClient client;
    private final StorageService storage;
    private final VimixProperties properties;
    private final TransactionTemplate transactions;
    private final Executor executor;
    private final Clock clock;
    private final JsonMapper json;
    private final GenerationRunner recovery;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private LocalSpeechAvailability availability;
    public SpeechService(ProjectService projects,ProjectMapper projectMapper,ModelCatalogService catalog,ModelConnectionMapper connections,
            TaskMapper tasks,TaskCreationService taskCreation,AudioMapper audio,BillingService billing,MediaTaskCompletionService completion,
            SecretResolver secrets,OpenAiSpeechClient client,StorageService storage,VimixProperties properties,TransactionTemplate transactions,
            @Qualifier("jobExecutor") Executor executor,Clock clock,JsonMapper json,GenerationRunner recovery) {
        this.projects=projects; this.projectMapper=projectMapper; this.catalog=catalog; this.connections=connections;
        this.tasks=tasks; this.taskCreation=taskCreation; this.audio=audio; this.billing=billing; this.completion=completion;
        this.secrets=secrets; this.client=client; this.storage=storage; this.properties=properties; this.transactions=transactions;
        this.executor=executor; this.clock=clock; this.json=json;
        this.recovery=recovery;
    }
    public Options options(long userId,long projectId) {
        projects.get(userId,projectId);
        return new Options(catalog.options(Kind.SPEECH),List.of("alloy","ash","ballad","coral","echo","fable","onyx","nova","sage","shimmer","verse","marin","cedar"),4096);
    }
    public Quote quote(long userId,long projectId,Request request) {
        projects.get(userId,projectId); validate(request);
        var resolved=catalog.resolve(userId,Kind.SPEECH,request.modelId());
        if (!"openai-speech".equals(resolved.model().protocol()) || resolved.model().isDev()) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED,"该模型未接入标准语音合成协议");
        }
        var model=resolved.model();
        String unavailable=availability==null ? null : availability.problem(model);
        if (unavailable!=null) throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,unavailable);
        var connection=model.connectionId()==null ? null : connections.find(model.connectionId()).orElseThrow(BusinessException::notFound).updatedAt();
        String fingerprint=hash(json.writeValueAsString(new Frozen(new Request(model.id(),request.text(),request.voice(),request.speed()),
                json.writeValueAsString(model),connection,resolved.price().id())));
        return new Quote(model.id(),model.displayName(),resolved.price().id(),resolved.price().unitPriceMicro(),
                resolved.price().unitPriceMicro(),request.text().codePointCount(0,request.text().length()),fingerprint);
    }
    public TaskRow submit(long userId,long projectId,Submit request) {
        if (request==null || request.quote()==null || request.idempotencyKey()==null
                || !request.idempotencyKey().matches("[A-Za-z0-9_-]{1,64}")) throw bad("语音提交参数无效");
        var input=new Request(request.modelId(),request.text(),request.voice(),request.speed()); validate(input);
        String key="speech:"+projectId+":"+request.idempotencyKey();
        Accepted accepted=transactions.execute(tx -> {
            projectMapper.lock(projectId).filter(p -> p.userId()==userId).orElseThrow(BusinessException::notFound);
            var existing=tasks.findByKey(userId,key);
            if (existing.isPresent()) {
                String previous=audio.speechFingerprint(existing.get().id()).orElseThrow();
                if (!previous.equals(hash(json.writeValueAsString(request)))) throw new BusinessException(ErrorCode.CONFLICT,"相同提交标识的语音内容已变化");
                return new Accepted(existing.get(),false);
            }
            Quote current=quote(userId,projectId,input);
            if (!current.equals(request.quote())) throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"语音内容、模型或价格已变化，请重新确认");
            var now=clock.instant(); GeneratedId id=new GeneratedId();
            taskCreation.create(id,new TaskRow(0,userId,projectId,null,"SPEECH","QUEUED",key,null,null,null,current.modelId(),
                    current.priceVersionId(),0,1,null,null,null,null,false,now,now),now);
            var auth=billing.authorize(new AuthorizationRequest(userId,"speech-task:"+id.value(),"SPEECH",projectId,null,null,
                    current.modelId(),current.priceVersionId(),current.maxMicro(),1,current.unitPriceMicro(),false));
            tasks.insertTaskAuthorization(id.value(),"SPEECH",auth.id());
            tasks.insertStep(new GeneratedId(),id.value(),1,"SPEECH",null,"openai-speech");
            GeneratedId message=new GeneratedId();
            projectMapper.insertMessage(message,projectId,"AGENT","TASK","已提交口播配音生成。",json.writeValueAsString(new TaskCard(id.value())),null,"DONE",now);
            tasks.link(id.value(),message.value(),null,null,auth.id(),now);
            audio.speech(id.value(),hash(json.writeValueAsString(request)),json.writeValueAsString(input));
            return new Accepted(tasks.find(id.value()).orElseThrow(),true);
        });
        if (accepted.created()) {
            try { executor.execute(() -> run(accepted.task(),input,request.quote())); }
            catch (RuntimeException ex) {
                log.warn("口播生成未能进入执行队列 task={} type={}",accepted.task().id(),ex.getClass().getSimpleName());
                recovery.interrupt(accepted.task().id());
            }
        }
        return tasks.find(accepted.task().id()).orElseThrow();
    }
    private void run(TaskRow task,Request request,Quote expected) {
        try {
            generate(task,request,expected);
        } catch (RuntimeException ex) {
            log.warn("口播任务状态暂未完成，将重试本机结算 task={} type={}",task.id(),ex.getClass().getSimpleName());
            // 首次读步骤、失败登记和最终结算都可能遇到暂时性数据库故障。
            // 共用runner的中断登记；watchdog只重试本机状态结算，绝不重新发送SPEECH请求。
            recovery.interrupt(task.id());
        } finally { Thread.interrupted(); }
    }
    private void generate(TaskRow task,Request request,Quote expected) {
        long stepId=tasks.steps(task.id()).getFirst().id();
        boolean submitted=false;
        try {
            if (tasks.claimQueued(task.id(),clock.instant())!=1 || !completion.begin(task.id(),stepId)) return;
            var model=catalog.model(task.modelConfigId());
            var credentials=secrets.forModel(model);
            if (!expected.equals(quote(task.userId(),task.projectId(),request))) {
                completion.finish(task.id(),stepId,"FAILED",null,"PROVIDER_FAILED","语音模型或价格在排队时发生变化，未发起生成、未扣积分"); return;
            }
            submitted=true;
            var result=client.generate(credentials,model.modelId(),request.text(),request.voice(),request.speed(),"speech-task-"+task.id());
            if (result.status()!=OpenAiSpeechClient.Status.COMPLETED) {
                completion.finish(task.id(),stepId,result.status()==OpenAiSpeechClient.Status.REJECTED ? "FAILED" : "UNKNOWN",null,
                        result.status()==OpenAiSpeechClient.Status.REJECTED ? "PROVIDER_REJECTED" : "RESULT_UNKNOWN",result.note());
                return;
            }
            var staged=storage.stage(new ByteArrayInputStream(result.audio()),32L*1024*1024);
            if (staged.probe().kind()!=MediaKind.AUDIO || staged.probe().durationMs()==null || staged.probe().durationMs()<=0) {
                storage.discard(staged.path());
                completion.finish(task.id(),stepId,"FAILED",null,"PROVIDER_FAILED","服务返回的内容无法作为音频使用，未扣积分"); return;
            }
            var object=storage.commit(task.userId(),Scope.TEMPORARY,staged);
            var now=clock.instant();
            if (!completion.deliver(new CandidateRow(0,task.userId(),task.projectId(),task.id(),stepId,null,"AUDIO","口播配音.mp3",
                    object.id(),request.text(),"AVAILABLE",false,false,now,now.plus(Duration.ofHours(properties.candidateTtlHours()))))) {
                storage.deleteIfUnreferenced(object.id());
            }
        } catch (RuntimeException ex) {
            log.warn("口播生成执行失败 task={} type={}",task.id(),ex.getClass().getSimpleName());
            completion.finish(task.id(),stepId,submitted ? "UNKNOWN" : "FAILED",null,submitted ? "RESULT_UNKNOWN" : "PROVIDER_FAILED",
                    submitted ? "语音交付尚未确认，将在期限内结束并释放未交付积分" : "语音配置不可用，未发起生成、未扣积分");
        } finally { completion.complete(task.id()); }
    }
    static void validate(Request request) {
        if (request==null || request.text()==null || request.text().isBlank() || request.text().codePointCount(0,request.text().length())>4096
                || request.voice()==null || !request.voice().matches("[A-Za-z0-9_.-]{1,80}")
                || !Double.isFinite(request.speed()) || request.speed()<.25 || request.speed()>4) throw bad("请填写 1—4096 字口播、有效音色及 0.25—4 倍语速");
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
