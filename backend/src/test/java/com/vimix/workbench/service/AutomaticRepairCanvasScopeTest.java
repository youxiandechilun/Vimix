package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.asset.service.*;
import com.vimix.asset.model.AssetRows.*;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AutomaticRepairCanvasScopeTest {
    final ElementBindingMapper bindings=mock(ElementBindingMapper.class);final ProjectService projects=mock(ProjectService.class);
    final ElementCanvasSourceService sources=mock(ElementCanvasSourceService.class);final CreativeStateService outputs=mock(CreativeStateService.class);
    final AssetService assets=mock(AssetService.class);final ProfileService profiles=mock(ProfileService.class);final StorageService storage=mock(StorageService.class);
    final List<ElementBindingRow> selected=new ArrayList<>();final List<SelectionRow> selections=new ArrayList<>();
    ElementCanvasService service;ElementCanvasSourceService.Source source;ProjectRow project;
    @BeforeEach void fixture(){
        project=new ProjectRow(3,7,null,"REFERENCE","BOTH","项目","DRAFT",23L,null,null,9L,"high",Instant.EPOCH,Instant.EPOCH);
        when(projects.get(7,3)).thenReturn(project);when(projects.selections(7,3)).thenAnswer(c->List.copyOf(selections));
        when(bindings.list(3)).thenAnswer(c->List.copyOf(selected));selected.add(new ElementBindingRow(3,"P1",124L,"CHARACTER","REPLACE",41L,null,null,Instant.EPOCH));
        source=mock(ElementCanvasSourceService.Source.class);when(source.source()).thenReturn("REFERENCE");when(source.referenceId()).thenReturn(23L);when(source.planId()).thenReturn(56L);when(source.revisionSeed()).thenReturn("original-output");
        var analysis=mock(AnalysisRow.class);when(analysis.id()).thenReturn(124L);when(source.analysis()).thenReturn(analysis);when(source.analysisId()).thenReturn(124L);
        when(sources.load(7,project)).thenReturn(source);
        when(assets.get(eq(7L),anyLong())).thenAnswer(c->{long id=c.getArgument(1,Long.class);return new AssetRow(id,7,"IMAGE","图片",null,id+100,null,"UPLOAD",null,Instant.EPOCH,Instant.EPOCH);});
        service=new ElementCanvasService(bindings,projects,mock(ReferenceService.class),sources,assets,profiles,storage,Clock.systemUTC(),outputs);
    }
    @Test void newAiPlanAndOutputOnlyFieldsChangeRawRevisionButPreserveApprovedInputScope(){
        String before=service.inputRevision(7,3),raw=service.revision(7,3);
        when(source.planId()).thenReturn(57L);when(source.revisionSeed()).thenReturn("new-candidates-new-signed-preview-urls");
        assertNotEquals(raw,service.revision(7,3));assertEquals(before,service.inputRevision(7,3));verifyNoInteractions(outputs);
    }
    @Test void userReplacementAndExplicitSelectionChangesInvalidateTheInputScope(){
        String before=service.inputRevision(7,3);selected.set(0,new ElementBindingRow(3,"P1",124L,"CHARACTER","REPLACE",42L,null,null,Instant.EPOCH.plusSeconds(1)));
        assertNotEquals(before,service.inputRevision(7,3));String replaced=service.inputRevision(7,3);selections.add(new SelectionRow(3,"ASSET",100));
        assertNotEquals(replaced,service.inputRevision(7,3));
    }
    @Test void inputSelectionOrderingDoesNotChangeTheScopeButNewAnalysisDoes(){
        selections.add(new SelectionRow(3,"ASSET",100));selections.add(new SelectionRow(3,"ASSET",101));String before=service.inputRevision(7,3);
        Collections.reverse(selections);assertEquals(before,service.inputRevision(7,3));when(source.analysisId()).thenReturn(125L);assertNotEquals(before,service.inputRevision(7,3));
    }
    @Test void profileFactsOrAssociatedImagesChangeScopeButRotatingSignedUrlsDoesNot(){
        selected.set(0,new ElementBindingRow(3,"P1",124L,"CHARACTER","REPLACE",null,5L,null,Instant.EPOCH));
        var first=new ProfileService.ProfileDetail(new ProfileRow(5,7,"PERSON","人物","人物说明","原事实",Instant.EPOCH,Instant.EPOCH),List.of(new ProfileItemRow(5,41,"正面",1,"IMAGE","人物图",141L)));
        when(profiles.get(7,5)).thenReturn(first);String before=service.inputRevision(7,3);
        when(storage.signedUrl(anyLong())).thenReturn("/different-signed-preview");assertEquals(before,service.inputRevision(7,3));
        when(profiles.get(7,5)).thenReturn(new ProfileService.ProfileDetail(new ProfileRow(5,7,"PERSON","人物","人物说明","改变后的事实",Instant.EPOCH,Instant.EPOCH),first.items()));assertNotEquals(before,service.inputRevision(7,3));
        when(profiles.get(7,5)).thenReturn(new ProfileService.ProfileDetail(first.profile(),List.of(new ProfileItemRow(5,42,"正面",1,"IMAGE","新人物图",142L))));assertNotEquals(before,service.inputRevision(7,3));
    }
}
