package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.CreationStudioCandidateLinksMapper;
import com.vimix.workbench.service.CreationStudioCandidateLinksService.*;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Real owner/project/plan/step joins in an isolated private MySQL database. No external media calls. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches="jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
class CreationStudioCandidateLinksMysqlTest extends ProjectConversationMysqlFixture {
    private CreationStudioCandidateLinksService links;
    private CreationStudioCandidateLinksMapper rows;
    @BeforeAll void candidateLinks(){
        rows=mapper(CreationStudioCandidateLinksMapper.class);var access=mock(CandidateMediaAccess.class);
        when(access.previewUrl(any())).thenAnswer(call->"/owned-candidate-"+((com.vimix.workbench.model.WorkbenchRows.CandidateRow)call.getArgument(0)).id());
        when(access.recovery(any())).thenReturn(new CandidateMediaAccess.Recovery(false,null));
        links=proxy(new CreationStudioCandidateLinksService(projectService,rows,access,clock),CreationStudioCandidateLinksService.class);
    }
    private record Fixture(long owner,long project,long plan,long shot,long task,long step) { }
    private Fixture source(){
        long owner=user(),project=project(owner).id();jdbc.update("UPDATE project SET workspace='STUDIO' WHERE id=?",project);
        long plan=plan(project,1);plans.markStudio(plan);long shot=plans.shots(plan).getFirst().id(),task=task(owner,project,"GENERATE","SUCCEEDED");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,task);
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,shot_id,status) VALUES (?,1,'VIDEO',?,'SUCCEEDED')",task,shot);
        long step=jdbc.queryForObject("SELECT id FROM task_step WHERE task_id=?",Long.class,task);return new Fixture(owner,project,plan,shot,task,step);
    }
    private long candidate(Fixture f,String kind,String status,Instant expires){
        jdbc.update("INSERT INTO candidate(user_id,project_id,task_id,step_id,shot_no,kind,title,status,is_dev,generated_at,expires_at) VALUES(?,?,?,?,1,?,'真实候选',?,FALSE,UTC_TIMESTAMP(3),?)",f.owner,f.project,f.task,f.step,kind,status,java.sql.Timestamp.from(expires));
        return jdbc.queryForObject("SELECT MAX(id) FROM candidate WHERE task_id=?",Long.class,f.task);
    }
    private Resolved resolve(Fixture f,String kind,Long candidate){return links.resolve(f.owner,f.project,new Request(List.of(new Link(f.plan,f.shot,kind,candidate)))).getFirst();}
    @Test void exactBindingFindsOldResultIndependentOfHistoryCountAndPersistsItsRealId(){
        var f=source();long original=candidate(f,"VIDEO","AVAILABLE",clock.instant().plusSeconds(3600));
        jdbc.batchUpdate("INSERT INTO candidate(user_id,project_id,task_id,step_id,shot_no,kind,title,status,is_dev,generated_at,expires_at) VALUES(?,?,?,?,1,'IMAGE','新候选','AVAILABLE',FALSE,UTC_TIMESTAMP(3),?)",
                java.util.Collections.nCopies(1201,new Object[]{f.owner,f.project,f.task,f.step,java.sql.Timestamp.from(clock.instant().plusSeconds(3600))}));
        assertEquals(original,resolve(f,"VIDEO",null).candidate().candidateId());assertEquals(original,resolve(f,"VIDEO",original).candidate().candidateId());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_authorization WHERE user_id=?",Long.class,f.owner));
    }
    @Test void anotherOwnerProjectPlanOrShotCannotResolveAResult(){
        var a=source();var b=source();candidate(a,"VIDEO","AVAILABLE",clock.instant().plusSeconds(3600));
        assertFalse(rows.ownedBinding(b.owner,a.project,a.plan,a.shot));assertFalse(rows.ownedBinding(a.owner,b.project,a.plan,a.shot));
        assertFalse(rows.ownedBinding(a.owner,a.project,b.plan,a.shot));assertFalse(rows.ownedBinding(a.owner,a.project,a.plan,b.shot));
        assertThrows(BusinessException.class,()->links.resolve(b.owner,a.project,new Request(List.of(new Link(a.plan,a.shot,"VIDEO",null)))));
        assertThrows(BusinessException.class,()->links.resolve(a.owner,a.project,new Request(List.of(new Link(b.plan,a.shot,"VIDEO",null)))));
    }
    @Test void explicitCandidateFromOtherKindOrPlanCannotSubstituteForTheRequestedIdentity(){
        var f=source();long image=candidate(f,"IMAGE","AVAILABLE",clock.instant().plusSeconds(3600));assertNull(resolve(f,"VIDEO",image).candidate());
        long otherPlan=plan(f.project,2);plans.markStudio(otherPlan);long otherShot=plans.shots(otherPlan).getFirst().id(),otherTask=task(f.owner,f.project,"GENERATE","SUCCEEDED");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",otherPlan,otherTask);
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,shot_id,status) VALUES (?,1,'VIDEO',?,'SUCCEEDED')",otherTask,otherShot);
        long otherStep=jdbc.queryForObject("SELECT id FROM task_step WHERE task_id=?",Long.class,otherTask),other=candidate(new Fixture(f.owner,f.project,otherPlan,otherShot,otherTask,otherStep),"VIDEO","AVAILABLE",clock.instant().plusSeconds(3600));
        assertNull(resolve(f,"VIDEO",other).candidate());
    }
    @Test void expiredExplicitResultIsReportedWhileLegacyLookupPrefersAnAvailableResult(){
        var f=source();long usable=candidate(f,"VIDEO","AVAILABLE",clock.instant().plusSeconds(3600)),expired=candidate(f,"VIDEO","AVAILABLE",clock.instant().minusSeconds(60));
        assertEquals(usable,resolve(f,"VIDEO",null).candidate().candidateId());var missing=resolve(f,"VIDEO",expired);
        assertEquals("EXPIRED",missing.candidate().status());assertNotNull(missing.unavailableReason());
    }
    @Test void workbenchAndUnregisteredStudioPlanAreNotAccepted(){
        var f=source();candidate(f,"VIDEO","AVAILABLE",clock.instant().plusSeconds(3600));
        jdbc.update("UPDATE project SET workspace='WORKBENCH' WHERE id=?",f.project);assertFalse(rows.ownedBinding(f.owner,f.project,f.plan,f.shot));
        assertThrows(BusinessException.class,()->resolve(f,"VIDEO",null));jdbc.update("UPDATE project SET workspace='STUDIO' WHERE id=?",f.project);
        jdbc.update("DELETE FROM project_studio_plan WHERE plan_id=?",f.plan);assertThrows(BusinessException.class,()->resolve(f,"VIDEO",null));
    }
    @Test void taskStepCannotBorrowAShotFromAnotherPlan(){
        var f=source();long id=candidate(f,"VIDEO","AVAILABLE",clock.instant().plusSeconds(3600)),otherPlan=plan(f.project,2),otherShot=plans.shots(otherPlan).getFirst().id();
        jdbc.update("UPDATE task_step SET shot_id=? WHERE id=?",otherShot,f.step);assertNull(resolve(f,"VIDEO",id).candidate());
    }
}
