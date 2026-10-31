package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.ProjectMapper;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Publish the saved artifact immediately; task completion and billing remain independent. */
@Service
public class PlanArtifactPublisher {
    private final ProjectMapper projects;
    private final PlanService plans;
    private final JsonMapper json;
    private final Clock clock;

    public PlanArtifactPublisher(ProjectMapper projects, PlanService plans, JsonMapper json, Clock clock) {
        this.projects = projects; this.plans = plans; this.json = json; this.clock = clock;
    }

    @Transactional
    public void publish(long userId, long projectId, long planId) {
        projects.lock(projectId).filter(project -> project.userId() == userId).orElseThrow(BusinessException::notFound);
        var plan = plans.planRow(planId);
        if (plan.projectId() != projectId) throw new BusinessException(ErrorCode.CONFLICT, "方案与当前项目不一致");
        String key = "agent-plan-ready:" + planId;
        if (projects.messageByClientId(projectId, key).isEmpty()) {
            projects.insertMessage(new GeneratedId(), projectId, "AGENT", "PLAN",
                    "VIDEO".equals(plan.outputKind()) ? "文案与分镜已准备好" : "图片设计已准备好，等待确认生成",
                    json.writeValueAsString(new ChatService.PlanCard(planId)), key, "DONE", clock.instant());
        }
        projects.updateStatus(projectId, "PLAN_READY", clock.instant());
    }
}
