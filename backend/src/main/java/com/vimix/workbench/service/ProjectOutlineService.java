package com.vimix.workbench.service;

import com.vimix.common.web.*;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.ProjectOutlineMapper;
import com.vimix.workbench.mapper.ProjectOutlineMapper.Row;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Text story planning has its own durable artifact and never writes an executable plan. */
@Service
public class ProjectOutlineService {
    public static final String STEP="PLAN_OUTLINE";
    public record Segment(String title,String content,double startSec,double endSec) {}
    public record Draft(String title,String summary,String script,double targetDurationSec,String aspectRatio,
            List<Segment> segments,String keepNotes,String changeNotes) {}
    public record Body(String title,String summary,String script,String scriptSource,double targetDurationSec,String aspectRatio,
            List<Segment> segments,String keepNotes,String changeNotes) {}
    public record View(long id,long projectId,String title,String summary,String script,String scriptSource,
            double targetDurationSec,String aspectRatio,List<Segment> segments,String keepNotes,String changeNotes,
            Long detailTaskId,Long detailedPlanId,String detailStatus) {}
    public record Card(long outlineId) {}
    private final ProjectOutlineMapper outlines;
    private final ProjectMapper projects;
    private final TaskMapper tasks;
    private final JsonMapper json;
    private final Clock clock;
    public ProjectOutlineService(ProjectOutlineMapper outlines,ProjectMapper projects,TaskMapper tasks,JsonMapper json,Clock clock) {
        this.outlines=outlines;this.projects=projects;this.tasks=tasks;this.json=json;this.clock=clock;
    }
    @Transactional
    public void snapshot(TaskRow task,ObjectNode context) {
        projects.lock(task.projectId()).filter(p->p.userId()==task.userId()).orElseThrow(BusinessException::notFound);
        if(outlines.bySourceTask(task.id()).isPresent()) return;
        outlines.snapshot(new GeneratedId(),task.userId(),task.projectId(),task.id(),json.writeValueAsString(context),
                context.path("sourceScript").asString(""),clock.instant());
    }
    @Transactional
    public View save(AgentUnitRow unit,Draft draft) {
        if(!"CHAT".equals(unit.purpose()) || unit.projectId()==null
                || tasks.steps(unit.taskId()).stream().noneMatch(s->STEP.equals(s.stepType()))) throw bad("本轮不是总体方案任务");
        projects.lock(unit.projectId()).filter(p->p.userId()==unit.userId()).orElseThrow(BusinessException::notFound);
        var task=tasks.lockTask(unit.taskId()).filter(t->t.userId()==unit.userId() && "RUNNING".equals(t.status()))
                .orElseThrow(()->bad("总体方案任务已结束"));
        Row row=outlines.bySourceTask(task.id()).filter(r->r.userId()==unit.userId() && r.projectId()==unit.projectId())
                .orElseThrow(()->bad("总体方案缺少冻结文字资料"));
        validate(draft);
        String script=draft.script()==null ? row.sourceScript() : draft.script();
        String source=draft.script()==null ? script.isBlank()?"GENERATED_FROM_SEGMENTS":"INHERITED":"PROVIDED";
        if("GENERATED_FROM_SEGMENTS".equals(source)) script=draft.segments().stream().map(Segment::content).reduce((a,b)->a+"\n\n"+b).orElse("");
        Body body=new Body(draft.title(),draft.summary(),script,source,draft.targetDurationSec(),draft.aspectRatio(),
                List.copyOf(draft.segments()),blank(draft.keepNotes()),blank(draft.changeNotes()));
        if(row.bodyJson()!=null) {
            if(!json.readTree(row.bodyJson()).equals(json.valueToTree(body))) throw new BusinessException(ErrorCode.CONFLICT,"本轮总体方案已经保存，修改请发起新一轮");
            return view(row);
        }
        outlines.save(row.id(),json.writeValueAsString(body),clock.instant());
        projects.insertMessage(new GeneratedId(),row.projectId(),"AGENT","OUTLINE","总体文字方案已准备好",
                json.writeValueAsString(new Card(row.id())),null,"DONE",clock.instant());
        return get(unit.userId(),row.id());
    }
    public View get(long userId,long id) { return view(ready(userId,id)); }
    public Row ready(long userId,long id) {
        Row row=outlines.find(userId,id).orElseThrow(BusinessException::notFound);
        projects.find(userId,row.projectId()).orElseThrow(BusinessException::notFound);
        if(row.bodyJson()==null) throw bad("总体方案尚未保存");
        return row;
    }
    public View savedForTask(long taskId) { return outlines.bySourceTask(taskId).filter(r->r.bodyJson()!=null).map(this::view).orElse(null); }
    public void requireCanvasRevision(long userId,long id,String revision) { requireCanvasRevision(ready(userId,id),revision); }
    private void requireCanvasRevision(Row row,String revision) {
        String frozen=json.readTree(row.sourceContextJson()).path("canvasRevision").asString("");
        if(frozen.isBlank() || !frozen.equals(revision))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"画布已更新，请重新生成总体方案");
    }
    public Long attempt(long userId,long id,String key) { ready(userId,id);return outlines.attempt(id,key).orElse(null); }
    public View attemptView(long userId,long id,String key) {
        Row row=ready(userId,id);Long task=outlines.attempt(id,key).orElseThrow(BusinessException::notFound);
        Long plan=Objects.equals(task,row.detailTaskId())?row.detailedPlanId():tasks.unitByTask(task).map(u->u.savedPlanId()).orElse(null);
        return view(new Row(row.id(),row.userId(),row.projectId(),row.sourceTaskId(),row.sourceContextJson(),row.sourceScript(),
                row.bodyJson(),task,plan,row.createdAt(),row.savedAt(),row.updatedAt()));
    }
    @Transactional
    public void attachDetail(long userId,long id,String key,long taskId) {
        Row row=outlines.lock(userId,id).orElseThrow(BusinessException::notFound);
        if(row.bodyJson()==null) throw bad("请先保存总体方案");
        if(row.detailedPlanId()!=null || active(row.detailTaskId())) throw new BusinessException(ErrorCode.CONFLICT,"该总体方案正在细化或已完成，请查看已有结果");
        outlines.addAttempt(id,key,taskId,clock.instant());
        outlines.detailTask(id,taskId,clock.instant());
    }
    public ObjectNode confirmedForTask(TaskRow task,ObjectNode context) {
        Row row=outlines.byDetailTask(task.id()).filter(r->r.userId()==task.userId() && Objects.equals(task.projectId(),r.projectId())).orElse(null);
        if(row==null) return context;
        // Validate the exact context being submitted, including changes after admission but before model start.
        requireCanvasRevision(row,context.path("canvas").path("revision").asString(""));
        context.set("confirmedOutline",json.valueToTree(json.readValue(row.bodyJson(),Body.class)));
        context.put("confirmedOutlineId",row.id());
        if(context.has("planDraftResume")) {
            String source=context.path("planDraftResume").path("unitId").asString("");
            boolean same=tasks.unit(source).flatMap(u->outlines.byDetailTask(u.taskId())).map(r->r.id()==row.id()).orElse(false);
            if(!same) context.remove("planDraftResume");
        }
        return context;
    }
    public void completedDetail(long taskId,Long planId) { if(planId!=null) outlines.detailed(taskId,planId,clock.instant()); }
    public boolean isDetailTask(long taskId) { return outlines.byDetailTask(taskId).isPresent(); }
    private boolean active(Long id) { return id!=null && tasks.find(id).map(t->List.of("QUEUED","RUNNING","UNKNOWN","CANCEL_REQUESTED").contains(t.status())).orElse(false); }
    private View view(Row row) {
        Body body=json.readValue(row.bodyJson(),Body.class);
        String state=row.detailedPlanId()!=null?"SUCCEEDED":row.detailTaskId()==null?"IDLE":tasks.find(row.detailTaskId())
                .map(t->List.of("SUCCEEDED","FAILED","CANCELLED").contains(t.status())?t.status():"RUNNING").orElse("FAILED");
        return new View(row.id(),row.projectId(),body.title(),body.summary(),body.script(),body.scriptSource(),body.targetDurationSec(),
                body.aspectRatio(),body.segments(),body.keepNotes(),body.changeNotes(),row.detailTaskId(),row.detailedPlanId(),state);
    }
    private static void validate(Draft d) {
        if(d==null) throw bad("缺少总体方案");
        text(d.title(),1,100,"标题");text(d.summary(),1,4000,"概要");
        if(d.script()!=null) text(d.script(),1,100000,"剧本");
        if(!Double.isFinite(d.targetDurationSec()) || d.targetDurationSec()<1 || d.targetDurationSec()>7200) throw bad("目标时长需为1—7200秒");
        if(!"9:16".equals(d.aspectRatio()) && !"16:9".equals(d.aspectRatio())) throw bad("请选择9:16或16:9画幅");
        if(d.segments()==null || d.segments().isEmpty() || d.segments().size()>20) throw bad("总体方案需包含1—20个粗段落");
        double end=0;
        for(Segment s:d.segments()) {
            if(s==null) throw bad("段落不能为空");text(s.title(),1,100,"段落标题");text(s.content(),1,4000,"段落内容");
            if(!Double.isFinite(s.startSec()) || !Double.isFinite(s.endSec()) || s.startSec()<end || s.endSec()<=s.startSec()
                    || s.endSec()>d.targetDurationSec()) throw bad("段落需按时间顺序排列，且范围不超过目标时长");
            end=s.endSec();
        }
        if(d.keepNotes()!=null) text(d.keepNotes(),0,4000,"保留要点");
        if(d.changeNotes()!=null) text(d.changeNotes(),0,4000,"修改要点");
    }
    private static void text(String s,int min,int max,String name) { if(s==null || s.strip().length()<min || s.length()>max) throw bad(name+"长度无效"); }
    private static String blank(String s) { return s==null?"":s; }
    private static BusinessException bad(String s) { return new BusinessException(ErrorCode.BAD_REQUEST,s); }
}
