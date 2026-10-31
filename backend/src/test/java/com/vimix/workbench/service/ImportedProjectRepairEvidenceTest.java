package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.Root;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ImportedProjectRepairEvidenceTest {
    final TaskMapper tasks=mock(TaskMapper.class);final PlanService plans=mock(PlanService.class);
    final ElementCanvasService canvas=mock(ElementCanvasService.class);final ModelCatalogService models=mock(ModelCatalogService.class);
    final ProjectImportEvidenceMapper imported=mock(ProjectImportEvidenceMapper.class);final AutomaticVideoRepairMapper repairs=mock(AutomaticVideoRepairMapper.class);
    final AnalysisRow analysis=mock(AnalysisRow.class);final ElementCanvasService.CanvasView view=mock(ElementCanvasService.CanvasView.class);
    final Root root=mock(Root.class);AutomaticRepairService service;TaskRow task;
    final String evidence="{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":8.03},{\"startSec\":8.03,\"endSec\":11.6}]}}";
    @BeforeEach void setup(){
        service=new AutomaticRepairService(repairs,tasks,null,plans,null,null,null,null,null,canvas,models,null,null,null,null,JsonMapper.builder().build(),Clock.systemUTC());
        ReflectionTestUtils.setField(service,"importedEvidence",imported);
        task=new TaskRow(701,2,702L,null,"GENERATE","PARTIAL","new-owned-confirmation",703L,null,null,null,null,1,3,null,null,"VIDEO_QUALITY_BLOCKED",null,false,Instant.EPOCH,Instant.EPOCH);
        when(root.userId()).thenReturn(2L);when(root.rootTaskId()).thenReturn(701L);when(root.rootPlanId()).thenReturn(703L);when(root.modelsJson()).thenReturn("{\"lines\":[{\"kind\":\"VIDEO\",\"modelId\":11}]}");
        when(canvas.view(2,702)).thenReturn(view);when(view.analysis()).thenReturn(analysis);when(view.revision()).thenReturn("target-owned-inputs");
        when(analysis.userId()).thenReturn(2L);when(analysis.id()).thenReturn(704L);when(analysis.referenceVideoId()).thenReturn(705L);when(analysis.taskId()).thenReturn(null);
        when(imported.find(2,704,705)).thenReturn(evidence);var video=mock(ModelRow.class);when(video.maxDurationSeconds()).thenReturn(6);when(models.model(11)).thenReturn(video);
        when(plans.detail(2,703)).thenReturn(new PlanService.PlanDetail(mock(PlanRow.class),List.of(new ShotRow(706,703,1,11600,"动作","",null,null,"TEXT_TO_VIDEO","原要求",null,false)),Map.of()));
    }
    JsonNode limits(){return ReflectionTestUtils.invokeMethod(service,"limits",task,root);}
    @Test void aNewTargetOwnedGenerationUsesOnlyAuditedCopiedCutsAndKeepsItsOwnIdentity(){
        var result=limits();assertEquals(3,result.path("maxShots").asInt());assertEquals(11600,result.path("targetDurationMs").asInt());assertEquals(701,result.path("sourceTaskId").asInt());assertEquals(703,result.path("sourcePlanId").asInt());assertEquals(8030,result.path("physicalCutEndsMs").get(0).asInt());
        verifyNoInteractions(tasks,repairs);verify(imported).find(2,704,705);
    }
    @Test void missingUntrustedOrForeignImportedEvidenceDoesNotBorrowTheSourceAccount(){
        when(imported.find(2,704,705)).thenReturn(null);assertThrows(BusinessException.class,this::limits);
        when(imported.find(2,704,705)).thenReturn(evidence);when(analysis.userId()).thenReturn(1L);assertThrows(BusinessException.class,this::limits);verifyNoInteractions(tasks,repairs);
    }
    @Test void importedEvidenceStillRequiresContinuousCutsAndTheConfirmedFullDuration(){
        when(imported.find(2,704,705)).thenReturn("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":8.03},{\"startSec\":8,\"endSec\":11.6}]}}");assertThrows(BusinessException.class,this::limits);
        when(imported.find(2,704,705)).thenReturn("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":11}]}}");assertThrows(BusinessException.class,this::limits);
    }
    @Test void aNonNullAnalysisTaskNeverFallsBackAcrossAccountsToImportedEvidence(){
        when(analysis.taskId()).thenReturn(124L);when(tasks.find(124)).thenReturn(Optional.of(new TaskRow(124,1,null,null,"ANALYSIS","SUCCEEDED","source",null,null,null,null,null,1,1,null,null,null,null,false,Instant.EPOCH,Instant.EPOCH)));
        assertThrows(BusinessException.class,this::limits);verifyNoInteractions(imported);
    }
}
