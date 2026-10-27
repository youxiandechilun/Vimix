package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.GeneratedId;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Replays the actual new migration against a private pre-column dataset. */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectWorkspaceMigrationMysqlTest extends ProjectConversationMysqlFixture {
    @Test void backfillUsesStudioEvidenceKeepsRealChatAndRetainsAllHistoricalContent() throws Exception {
        long owner=user();
        var docOnly=project(owner);var markedPlan=project(owner);var aiOnly=project(owner);var mixedUser=project(owner);
        var mixedChatTask=project(owner);var oldVideoOnly=project(owner);var blank=project(owner);
        for(var source:List.of(docOnly,mixedUser,mixedChatTask))
            jdbc.update("INSERT INTO project_studio_document(project_id,revision,document_json,updated_at) VALUES(?,1,'{}',UTC_TIMESTAMP(3))",source.id());
        // Old studio videos predate project_studio_plan; the saved studio document is the reliable evidence.
        plan(docOnly.id(),1);
        plans.markStudio(plan(markedPlan.id(),1));
        plan(oldVideoOnly.id(),1);
        long aiTask=task(owner,aiOnly.id(),"STUDIO","SUCCEEDED");
        jdbc.update("INSERT INTO project_studio_ai(task_id,project_id,operation,source_revision,request_hash,source_document,created_at,updated_at)"
                + " VALUES(?,?,'ASSETS',1,?,'{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",aiTask,aiOnly.id(),"a".repeat(64));
        projects.insertMessage(new GeneratedId(),mixedUser.id(),"USER","TEXT","工作台原聊天",null,key(),"DONE",clock.instant());
        task(owner,mixedChatTask.id(),"CHAT","SUCCEEDED");
        service.archive(owner,docOnly.id(),true);
        var before=List.of(jdbc.queryForObject("SELECT COUNT(*) FROM project_message",Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM plan_version",Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM business_task",Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM project_studio_document",Long.class));
        jdbc.execute("ALTER TABLE project DROP CHECK chk_project_workspace");
        jdbc.execute("DROP INDEX idx_project_workspace_user_updated ON project");
        jdbc.execute("ALTER TABLE project DROP COLUMN workspace");
        Path root=Files.isDirectory(Path.of("database"))?Path.of("database"):Path.of("..","database");
        try(var connection=jdbc.getDataSource().getConnection();Reader source=Files.newBufferedReader(root.resolve("upgrade/038_project_workspace.sql"))) {
            var runner=new ScriptRunner(connection);runner.setLogWriter(null);runner.setStopOnError(true);runner.runScript(source);
        }
        for(var source:List.of(docOnly,markedPlan,aiOnly))assertEquals("STUDIO",projectService.get(owner,source.id()).workspace());
        for(var source:List.of(mixedUser,mixedChatTask,oldVideoOnly,blank))assertEquals("WORKBENCH",projectService.get(owner,source.id()).workspace());
        assertEquals(before,List.of(jdbc.queryForObject("SELECT COUNT(*) FROM project_message",Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM plan_version",Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM business_task",Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM project_studio_document",Long.class)));
        assertEquals(docOnly.updatedAt(),projectService.get(owner,docOnly.id()).updatedAt());
        assertEquals(1,projectService.manage(owner,true,null,1,20).total());
        assertEquals(0,service.archived(owner,1,20).total());
        assertEquals(1,count("project_studio_document",mixedUser.id()));
    }
}
