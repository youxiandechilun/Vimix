package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper;
import com.vimix.workbench.service.GenerationPlanner.ReviewQuote;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 每镜视觉验收的文字费用单独列授权上限，按真实usage结算；绝不藏在媒体固定单价里。 */
@Service
public class GenerationQualityPolicy {
    private final PlanMapper plans;
    private final ProjectMapper projects;
    private final ModelCatalogService models;
    private final long budget;
    private final JsonMapper json=JsonMapper.builder().build();
    @Autowired(required=false) private AutomaticVideoRepairMapper repairs;
    public GenerationQualityPolicy(PlanMapper plans,ProjectMapper projects,ModelCatalogService models,
            @Value("${vimix.video-review-budget-micro:2000000}") long budget) {
        this.plans=plans; this.projects=projects; this.models=models; this.budget=budget;
    }
    public ReviewQuote quote(long userId,long planId,int count,List<String> blockers) {
        if (count<=0) return null;
        try {
            var plan=plans.find(planId).orElseThrow(BusinessException::notFound);
            var project=projects.find(userId,plan.projectId()).orElseThrow(BusinessException::notFound);
            var resolved=models.resolve(userId,Kind.TEXT,project.textModelId());
            var model=resolved.model();
            if (!model.acceptsImages()) { blockers.add("内容验收需要支持看图的对话模型，请在工作台选择可看图模型"); return null; }
            if (budget<=0) { blockers.add("内容验收授权上限未配置"); return null; }
            long unitBudget=frozenBudget(userId,planId,project.id(),model.id(),resolved.price().id(),project.reasoningEffort());
            String fingerprint=hash(model.id()+":"+model.updatedAt()+":"+resolved.price().id()+":"+unitBudget+":"+count+":"+project.reasoningEffort());
            return new ReviewQuote(model.id(),model.displayName(),resolved.price().id(),unitBudget,count,Math.multiplyExact(unitBudget,count),
                    project.reasoningEffort(),fingerprint,model.isDev());
        } catch (BusinessException unavailable) { blockers.add("内容验收模型："+unavailable.getMessage()); return null; }
        catch (ArithmeticException invalid) { blockers.add("内容验收授权上限超出可用范围");return null; }
    }
    /** Only a server-created, owned attempt may narrow its original review authorization maximum. */
    private long frozenBudget(long user,long plan,long project,long model,long price,String effort){
        if(repairs==null)return budget;
        var attempt=repairs.byCorrectedPlan(plan).orElse(null);String context=repairs.contextForCorrectedPlan(plan);
        if(attempt==null){if(context!=null)throw changed();return budget;}
        var root=repairs.find(attempt.rootTaskId()).filter(r->r.userId()==user&&r.projectId()==project).orElseThrow(BusinessException::notFound);
        if(!Objects.equals(attempt.correctedPlanId(),plan)||root.attemptNo()!=attempt.attemptNo()||attempt.attemptNo()<1||attempt.attemptNo()>2||context==null)throw changed();
        try{
            var frozen=json.readTree(context);if(!frozen.equals(json.readTree(attempt.contextJson())))throw changed();
            var cap=frozen.path("reviewUnitBudgetMicro");var original=json.readTree(root.modelsJson()).path("review");
            if(!cap.isIntegralNumber()||!cap.canConvertToLong())throw changed();
            long value=cap.asLong(),maximum=original.path("unitBudgetMicro").asLong();
            if(value<1_000_000L||value>maximum||value>budget||maximum<=0
                    ||original.path("modelId").asLong()!=model||original.path("priceVersionId").asLong()!=price
                    ||!Objects.equals(original.path("reasoningEffort").asString(null),effort))throw changed();
            return value;
        }catch(BusinessException blocked){throw blocked;}catch(RuntimeException invalid){throw changed();}
    }
    private static BusinessException changed(){return new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"本轮返工验收授权或模型已变化，请重新核对原链预算");}
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
