package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.util.*;
import org.junit.jupiter.api.*;

/** Read-only terminal proof unlocks a different plan without allowing a child to create a new budget. */
class AutomaticRepairChildVisibilityTest {
    GenerationAutoRepairEligibilityTest f;Root root;Attempt attempt;
    @BeforeEach void fixture(){f=new GenerationAutoRepairEligibilityTest();f.fixture();
        root=new Root(90,7,3,39,"SMART",10_600_000,3_300_000,"NEEDS_CONFIRMATION","canvas","audio","{}",20,40,"high",1,null,f.now,f.now);
        attempt=new Attempt(90,1,"NEEDS_CONFIRMATION",130L,40L,100L,null,"{}",null,f.now,f.now);
        when(f.repairs.byGeneration(100)).thenReturn(Optional.of(attempt));when(f.repairs.find(90)).thenReturn(Optional.of(root));
        when(f.tasks.find(90)).thenReturn(Optional.of(parent(7,3L,39L,false)));
    }
    TaskRow parent(long user,Long project,Long plan,boolean dev){return new TaskRow(90,user,project,null,"GENERATE","PARTIAL","root",plan,null,null,null,null,0,1,null,null,"VIDEO_QUALITY_BLOCKED",null,dev,f.now,f.now);}
    @Test void aProvenStoppedChildRemainsVisibleButItsOnlyLinkLeadsToItsOriginalRoot(){
        assertTrue(f.service.canDisplay(7,100));assertFalse(f.service.eligibility(7,100).eligible());
        var view=f.service.get(7,100);assertEquals(100,view.sourceTaskId());assertFalse(view.canStart());assertEquals("NEEDS_CONFIRMATION",view.state());assertEquals(90,view.generationTaskId());assertEquals(10_600_000,view.maxMicro());assertEquals(3_300_000,view.spentMicro());assertTrue(view.errorMessage().contains("90"));
        assertThrows(BusinessException.class,()->f.service.start(7,100,new AutomaticRepairService.StartRequest(10_600_000L)));
        verify(f.repairs,never()).insert(any());verify(f.repairs,never()).updateRoot(anyLong(),anyString(),anyLong(),anyInt(),any(),any());
    }
    @Test void runningUnknownIncompleteAndUnfrozenChildrenNeverReceiveDisplayProof(){
        for(var status:List.of("RUNNING","QUEUED","CANCEL_REQUESTED","UNKNOWN")){
            when(f.tasks.find(100)).thenReturn(Optional.of(f.task(100,7,"GENERATE",status,"VIDEO_QUALITY_BLOCKED",null,null)));assertFalse(f.service.canDisplay(7,100),status);
        }
        when(f.tasks.find(100)).thenReturn(Optional.of(f.source));when(f.inputs.find(1)).thenReturn(Optional.empty());assertFalse(f.service.canDisplay(7,100));
        when(f.inputs.find(1)).thenReturn(Optional.of(mock(com.vimix.workbench.mapper.GenerationInputMapper.InputRow.class)));
        when(f.tasks.steps(100)).thenReturn(List.of(new StepRow(1,100,1,"VIDEO",11L,"UNKNOWN",null,null,null,null,f.now,f.now)));assertFalse(f.service.canDisplay(7,100));
        when(f.tasks.steps(100)).thenReturn(List.of());assertFalse(f.service.canDisplay(7,100));
    }
    @Test void foreignRootWrongProjectWrongPlanAndForgedAttemptCannotUnlockAnotherPlansMedia(){
        assertThrows(BusinessException.class,()->f.service.canDisplay(8,100));
        when(f.tasks.find(90)).thenReturn(Optional.of(parent(8,3L,39L,false)));assertFalse(f.service.canDisplay(7,100));assertThrows(BusinessException.class,()->f.service.get(7,100));
        when(f.tasks.find(90)).thenReturn(Optional.of(parent(7,4L,39L,false)));assertFalse(f.service.canDisplay(7,100));
        when(f.tasks.find(90)).thenReturn(Optional.of(parent(7,3L,38L,false)));assertFalse(f.service.canDisplay(7,100));
        when(f.tasks.find(90)).thenReturn(Optional.of(parent(7,3L,39L,false)));
        when(f.repairs.byGeneration(100)).thenReturn(Optional.of(new Attempt(90,1,"FAILED",130L,41L,100L,null,"{}",null,f.now,f.now)));assertFalse(f.service.canDisplay(7,100));
        when(f.repairs.byGeneration(100)).thenReturn(Optional.of(new Attempt(90,2,"FAILED",130L,40L,100L,null,"{}",null,f.now,f.now)));assertFalse(f.service.canDisplay(7,100));
    }
    @Test void aRunningParentRepairDoesNotHideItsEarlierProvenStoppedChild(){
        when(f.projects.hasUnfinishedWork(7,3)).thenReturn(true);assertTrue(f.service.canDisplay(7,100));assertFalse(f.service.canStart(7,100));
        when(f.quality.byTask(100)).thenReturn(List.of());assertFalse(f.service.canDisplay(7,100));
    }
}
