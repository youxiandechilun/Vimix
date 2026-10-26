package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.service.GenerationPlanner.ReviewQuote;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 每镜视觉验收的文字费用单独列授权上限，按真实usage结算；绝不藏在媒体固定单价里。 */
@Service
public class GenerationQualityPolicy {
    private final PlanMapper plans;
    private final ProjectMapper projects;
    private final ModelCatalogService models;
    private final long budget;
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
            String fingerprint=hash(model.id()+":"+model.updatedAt()+":"+resolved.price().id()+":"+budget+":"+count+":"+project.reasoningEffort());
            return new ReviewQuote(model.id(),model.displayName(),resolved.price().id(),budget,count,budget*count,
                    project.reasoningEffort(),fingerprint,model.isDev());
        } catch (BusinessException unavailable) { blockers.add("内容验收模型："+unavailable.getMessage()); return null; }
    }
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
