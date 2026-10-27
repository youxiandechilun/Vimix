package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioCandidateLinksMapper;
import com.vimix.workbench.model.CreativeStateModels.CandidateProjection;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.service.CreationStudioCandidateLinksService.*;
import java.time.*;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CreationStudioCandidateLinksServiceTest {
    private final Instant now=Instant.parse("2026-10-27T12:00:00Z");
    private final ProjectService projects=mock(ProjectService.class);
    private final CreationStudioCandidateLinksMapper links=mock(CreationStudioCandidateLinksMapper.class);
    private final CandidateMediaAccess media=mock(CandidateMediaAccess.class);
    private final CreationStudioCandidateLinksService service=new CreationStudioCandidateLinksService(projects,links,media,Clock.fixed(now,ZoneOffset.UTC));
    private final ProjectRow project=mock(ProjectRow.class);
    private Link link(){return new Link(20L,30L,"VIDEO",40L);}
    private CandidateProjection row(long owner,long projectId,long plan,long shot,String kind,long id,String status,boolean dev,Instant expires){
        return new CandidateProjection(id,owner,projectId,50,60L,1,kind,"实际结果",70L,null,status,false,dev,now,expires,"SUCCEEDED",plan,shot,false);
    }
    @BeforeEach void setup(){
        when(project.id()).thenReturn(4L);when(project.userId()).thenReturn(7L);when(project.workspace()).thenReturn("STUDIO");when(projects.get(7,4)).thenReturn(project);
        when(links.ownedBinding(eq(7L),eq(4L),anyLong(),anyLong())).thenReturn(true);
        when(links.resolve(eq(7L),eq(4L),eq(20L),eq(30L),eq("VIDEO"),any(),eq(now))).thenReturn(Optional.of(row(7,4,20,30,"VIDEO",40,"AVAILABLE",false,now.plusSeconds(60))));
        when(media.previewUrl(any())).thenReturn("/signed-owned-video");when(media.recovery(any())).thenReturn(new CandidateMediaAccess.Recovery(false,null));
    }
    @Test void resolvesExactOwnedBindingAndEchoesActualCandidateIdentityWithoutMutation(){
        var result=service.resolve(7,4,new Request(List.of(link()))).getFirst();assertEquals(20,result.planVersionId());assertEquals(30,result.shotId());assertEquals("VIDEO",result.kind());
        assertEquals(40,result.candidate().candidateId());assertNull(result.unavailableReason());verify(links).resolve(7,4,20,30,"VIDEO",40L,now);
        verify(media,never()).resolve(anyLong(),anyLong());
    }
    @Test void legacyBindingWithoutIdQueriesItsExactPlanShotAndKind(){
        var result=service.resolve(7,4,new Request(List.of(new Link(20L,30L,"VIDEO",null))));assertEquals(40,result.getFirst().candidate().candidateId());
        verify(links).resolve(7,4,20,30,"VIDEO",null,now);
    }
    @Test void missingResultIsExplicitAndDoesNotSubstituteAnotherBinding(){
        when(links.resolve(7,4,20,30,"VIDEO",40L,now)).thenReturn(Optional.empty());var result=service.resolve(7,4,new Request(List.of(link()))).getFirst();
        assertNull(result.candidate());assertNotNull(result.unavailableReason());verifyNoInteractions(media);
    }
    @Test void rejectsOtherOwnerProjectAndWorkbenchWorkspace(){
        when(project.userId()).thenReturn(8L);assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(link())))).code());
        when(project.userId()).thenReturn(7L);when(project.id()).thenReturn(5L);assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(link()))));
        when(project.id()).thenReturn(4L);when(project.workspace()).thenReturn("WORKBENCH");assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(link()))));
        verifyNoInteractions(links);
    }
    @Test void rejectsPlanOrShotOutsideTheOwnedStudioProjectBeforeReadingCandidate(){
        when(links.ownedBinding(7,4,20,30)).thenReturn(false);assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(link()))));
        verify(links,never()).resolve(anyLong(),anyLong(),anyLong(),anyLong(),anyString(),any(),any());
    }
    @Test void validatesEveryReturnedScopeFieldAndRequestedCandidateId(){
        for(var wrong:List.of(row(8,4,20,30,"VIDEO",40,"AVAILABLE",false,now.plusSeconds(60)),row(7,5,20,30,"VIDEO",40,"AVAILABLE",false,now.plusSeconds(60)),
                row(7,4,21,30,"VIDEO",40,"AVAILABLE",false,now.plusSeconds(60)),row(7,4,20,31,"VIDEO",40,"AVAILABLE",false,now.plusSeconds(60)),
                row(7,4,20,30,"IMAGE",40,"AVAILABLE",false,now.plusSeconds(60)),row(7,4,20,30,"VIDEO",41,"AVAILABLE",false,now.plusSeconds(60)))){
            when(links.resolve(7,4,20,30,"VIDEO",40L,now)).thenReturn(Optional.of(wrong));assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(link()))));
        }
        verifyNoInteractions(media);
    }
    @Test void expiresAvailableButPreservesSavedAndReportsMissingFilesOrDevelopmentResults(){
        when(links.resolve(7,4,20,30,"VIDEO",40L,now)).thenReturn(Optional.of(row(7,4,20,30,"VIDEO",40,"AVAILABLE",false,now.minusSeconds(1))));
        var expired=service.resolve(7,4,new Request(List.of(link()))).getFirst();assertEquals("EXPIRED",expired.candidate().status());assertNotNull(expired.unavailableReason());
        when(links.resolve(7,4,20,30,"VIDEO",40L,now)).thenReturn(Optional.of(row(7,4,20,30,"VIDEO",40,"SAVED",false,now.minusSeconds(1))));
        assertNull(service.resolve(7,4,new Request(List.of(link()))).getFirst().unavailableReason());
        when(media.previewUrl(any())).thenReturn(null);assertNotNull(service.resolve(7,4,new Request(List.of(link()))).getFirst().unavailableReason());
        when(links.resolve(7,4,20,30,"VIDEO",40L,now)).thenReturn(Optional.of(row(7,4,20,30,"VIDEO",40,"AVAILABLE",true,now.plusSeconds(60))));
        assertNotNull(service.resolve(7,4,new Request(List.of(link()))).getFirst().unavailableReason());
    }
    @Test void accepts600BindingsAndRejectsOverflowDuplicatesAndMalformedFields(){
        var sixHundred=IntStream.range(0,600).mapToObj(index->new Link(20L,100L+index,"VIDEO",null)).toList();assertEquals(600,service.resolve(7,4,new Request(sixHundred)).size());
        assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(IntStream.range(0,601).mapToObj(index->new Link(20L,100L+index,"VIDEO",null)).toList())));
        assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(link(),link()))));
        for(var bad:List.of(new Link(0L,30L,"VIDEO",null),new Link(20L,0L,"VIDEO",null),new Link(20L,30L,"TEXT",null),new Link(20L,30L,"VIDEO",0L),new Link(20L,30L,null,null)))
            assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(List.of(bad))));
        assertThrows(BusinessException.class,()->service.resolve(7,4,null));assertThrows(BusinessException.class,()->service.resolve(7,4,new Request(null)));
    }
}
