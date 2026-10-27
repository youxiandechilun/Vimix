package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Lists use persistent creation scope even for empty projects or identical titles. */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectWorkspaceMysqlTest extends ProjectConversationMysqlFixture {
    @Test void emptyStudioProjectsAndWorkbenchChatsHaveIndependentListsCountsAndOwnership() {
        long owner=user(),other=user();
        var chat=project(owner);var studio=studio(owner);var foreign=studio(other);
        projectService.rename(owner,chat.id(),"相同名称"); projectService.rename(owner,studio.id(),"相同名称");
        assertEquals("WORKBENCH",projectService.get(owner,chat.id()).workspace());
        assertEquals("STUDIO",projectService.get(owner,studio.id()).workspace());
        assertEquals(0,count("project_studio_document",studio.id()));
        assertEquals(List.of(chat.id()),projectService.list(owner).stream().map(ProjectRow::id).toList());
        assertEquals(List.of(studio.id()),projectService.list(owner,ProjectService.Workspace.STUDIO).stream().map(ProjectRow::id).toList());
        var managed=projectService.manage(owner,false,"相同",1,1);
        assertEquals(1,managed.total()); assertEquals(studio.id(),managed.list().getFirst().id());
        assertTrue(projectService.manage(owner,false,null,2,1).list().isEmpty());
        assertEquals(List.of(foreign.id()),projectService.list(other,ProjectService.Workspace.STUDIO).stream().map(ProjectRow::id).toList());
    }

    @Test void archiveAndRestoreNeverPutStudioProjectsIntoArchivedChats() {
        long owner=user();var chat=project(owner);var studio=studio(owner);
        service.archive(owner,chat.id(),true); service.archive(owner,studio.id(),true);
        assertTrue(projectService.list(owner).isEmpty());
        assertTrue(projectService.list(owner,ProjectService.Workspace.STUDIO).isEmpty());
        var chats=service.archived(owner,1,1);var managed=projectService.manage(owner,true,null,1,1);
        assertEquals(1,chats.total());assertEquals(chat.id(),chats.list().getFirst().id());
        assertEquals(1,managed.total());assertEquals(studio.id(),managed.list().getFirst().id());
        service.archive(owner,studio.id(),false);
        assertEquals(1,service.archived(owner,1,1).total());
        assertEquals(0,projectService.manage(owner,true,null,1,1).total());
        assertEquals(List.of(studio.id()),projectService.list(owner,ProjectService.Workspace.STUDIO).stream().map(ProjectRow::id).toList());
        service.archive(owner,chat.id(),false);
        assertEquals(List.of(chat.id()),projectService.list(owner).stream().map(ProjectRow::id).toList());
    }

    @Test void sourceIsImmutableAcrossSetupEditsAndChatForksCannotUseStudioProjects() {
        long owner=user();var chat=project(owner);var studio=studio(owner);
        projectService.updateSetup(owner,chat.id(),setup("改名工作台",ProjectService.Workspace.STUDIO));
        projectService.updateSetup(owner,studio.id(),setup("改名创作空间",ProjectService.Workspace.WORKBENCH));
        assertEquals("WORKBENCH",projectService.get(owner,chat.id()).workspace());
        assertEquals("STUDIO",projectService.get(owner,studio.id()).workspace());
        String requestKey=key();
        assertEquals(ErrorCode.BAD_REQUEST,assertThrows(BusinessException.class,()->service.fork(owner,studio.id(),requestKey)).code());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM project_fork_request WHERE user_id=? AND idempotency_key=?",Integer.class,owner,requestKey));
        var fork=service.fork(owner,chat.id(),key());assertEquals("WORKBENCH",fork.workspace());
        assertEquals(2,projectService.list(owner).size());assertEquals(1,projectService.manage(owner,false,null,1,20).total());
    }

    @Test void studioTasksNeverLinkToChatEvenWhenLegacyMessageOrUnmarkedPlanExists() {
        long owner=user();var studio=studio(owner);var chat=project(owner);
        for(var source:List.of(studio,chat)) {
            long taskId=task(owner,source.id(),"GENERATE","SUCCEEDED");
            long msg=message(source.id(),"TASK","生成任务",null),planId=plan(source.id(),1);
            jdbc.update("UPDATE business_task SET message_id=?,plan_version_id=? WHERE id=?",msg,planId,taskId);
            userTasks.insertEntry(owner,taskId);
            assertEquals("WORKBENCH".equals(source.workspace()),userTasks.findOwned(owner,taskId).orElseThrow().hasConversation());
        }
    }

    private ProjectRow studio(long owner) { return projectService.create(owner,setup("创作空间测试",ProjectService.Workspace.STUDIO)); }
    private ProjectService.Setup setup(String title,ProjectService.Workspace workspace) {
        return new ProjectService.Setup(null,ProjectService.Mode.SAME_STYLE,ProjectService.ReplaceMode.NONE,title,null,null,workspace);
    }
}
