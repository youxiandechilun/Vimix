package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.CreationStudioModels.Row;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.CreationStudioLocalSnapshotService.Request;
import com.vimix.workbench.service.CreationStudioLocalSnapshotService.Selection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioLocalSnapshotServiceTest {
    private final Instant now=Instant.parse("2026-10-27T12:00:00Z");
    private final JsonMapper json=JsonMapper.builder().build();
    private final ProjectService projects=mock(ProjectService.class);
    private final CreationStudioMapper documents=mock(CreationStudioMapper.class);
    private final TaskMapper candidates=mock(TaskMapper.class);
    private final PlanMapper plans=mock(PlanMapper.class);
    private final CandidateMediaAccess access=mock(CandidateMediaAccess.class);
    private final AssetService assets=mock(AssetService.class);
    private final StorageService storage=mock(StorageService.class);
    private final CreationStudioLocalSnapshotService service=new CreationStudioLocalSnapshotService(projects,documents,candidates,plans,access,assets,storage,json,Clock.fixed(now,ZoneOffset.UTC));
    @BeforeEach void prepare(){
        when(projects.get(7,4)).thenReturn(project(7,"STUDIO"));
        document(List.of(),List.of());when(storage.exists(any())).thenReturn(true);
        when(storage.signedUrl(anyLong())).thenAnswer(invocation->"http://127.0.0.1:18080/api/v1/public/files/"+invocation.getArgument(0)+"?sig=owned");
    }
    private ProjectRow project(long owner,String workspace){return new ProjectRow(4,owner,null,"SAME_STYLE","NONE","项目","DRAFT",null,null,null,null,null,now,now,workspace);}
    private void document(List<?> definitions,List<?> shots){when(documents.find(4)).thenReturn(Optional.of(new Row(4,3,json.writeValueAsString(Map.of("schemaVersion",1,"script","真实原文","assets",definitions,"shots",shots,"settings",Map.of())),now)));}
    private ObjectRow object(long id,long owner,String kind){String mime=kind.equals("VIDEO")?"video/mp4":"image/png";return new ObjectRow(id,owner,"PERSISTENT","a".repeat(64),10,mime,"persistent/"+owner+"/aa/file-"+id,1,1,null,now);}
    private void asset(long id,long objectId){when(assets.get(7,id)).thenReturn(new AssetRow(id,7,"IMAGE","图片",null,objectId,null,"UPLOAD",null,now,now));when(storage.object(objectId)).thenReturn(object(objectId,7,"IMAGE"));}
    private void candidate(long id,long owner,long project,String kind,String status,Instant expires,boolean dev){when(candidates.candidate(7,id)).thenReturn(Optional.of(new CandidateRow(id,owner,project,60,61L,1,kind,"结果",80L,null,status,false,dev,now,expires)));when(access.resolve(7,id)).thenReturn(object(80,owner,kind));}

    @Test void manifestUsesOwnedIdentifiersAndFrozenPromptWithoutGeneratingOrFollowingRendererUrls(){
        asset(11,31);asset(12,32);candidate(22,7,4,"VIDEO","AVAILABLE",now.plusSeconds(60),false);
        when(candidates.candidateContext(7,22)).thenReturn(Optional.of(new TaskMapper.CandidateContext(30L,40L)));
        when(plans.shot(40)).thenReturn(Optional.of(new ShotRow(40,30,1,6000,"画面","","","","IMAGE_TO_VIDEO","实际冻结提示词",null,false)));
        document(List.of(Map.of("id","character-1","kind","character","name","人物","assetId",11,"imageUrl","https://evil.invalid/image","referenceAssetIds",List.of(12,11))),List.of(Map.of("id","shot-1","firstFrameAssetId",11,"videoCandidateId",22)));
        var result=service.prepare(7,4,new Request(3L,List.of()));assertEquals(7,result.userId());assertEquals(3,result.revision());assertEquals(3,result.resources().size());
        var definitions=(List<?>)result.project().get("characters");assertEquals("asset:11",((Map<?,?>)definitions.getFirst()).get("imageUrl"));assertEquals(List.of("asset:12","asset:11"),((Map<?,?>)definitions.getFirst()).get("referenceImages"));
        var shot=(Map<?,?>)((List<?>)result.project().get("storyboards")).getFirst();assertEquals("实际冻结提示词",shot.get("prompt"));assertEquals("22",shot.get("videoTaskId"));assertEquals("candidate:22",result.tasks().getFirst().get("resultUrl"));
        assertTrue(result.resources().stream().noneMatch(resource->resource.url().contains("evil.invalid")));verify(access).resolve(7,22);verify(projects).get(7,4);verifyNoMoreInteractions(projects);
    }
    @Test void workspaceOwnerAndRevisionMustMatchBeforeResolvingMedia(){
        when(projects.get(7,4)).thenReturn(project(7,"WORKBENCH"));assertThrows(BusinessException.class,()->service.prepare(7,4,null));
        when(projects.get(7,4)).thenReturn(project(8,"STUDIO"));assertThrows(BusinessException.class,()->service.prepare(7,4,null));
        when(projects.get(7,4)).thenReturn(project(7,"STUDIO"));assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.prepare(7,4,new Request(2L,List.of()))).code());verifyNoInteractions(assets,access);
    }
    @Test void selectedMediaMustBelongToExistingDocumentShotAndBeUnique(){
        document(List.of(),List.of(Map.of("id","s1")));assertThrows(BusinessException.class,()->service.prepare(7,4,new Request(3L,List.of(new Selection("outside",null,null)))));
        assertThrows(BusinessException.class,()->service.prepare(7,4,new Request(3L,List.of(new Selection("s1",null,null),new Selection("s1",null,null)))));
        verifyNoInteractions(access);
    }
    @Test void rejectsForeignExpiredDevelopmentOrWrongKindCandidatesWithoutResolvingFiles(){
        document(List.of(),List.of(Map.of("id","s1","videoCandidateId",22)));
        for(var state:List.of(new Object[]{8L,4L,"VIDEO","AVAILABLE",now.plusSeconds(60),false},new Object[]{7L,9L,"VIDEO","AVAILABLE",now.plusSeconds(60),false},new Object[]{7L,4L,"IMAGE","AVAILABLE",now.plusSeconds(60),false},new Object[]{7L,4L,"VIDEO","DISCARDED",now.plusSeconds(60),false},new Object[]{7L,4L,"VIDEO","AVAILABLE",now.minusSeconds(1),false},new Object[]{7L,4L,"VIDEO","AVAILABLE",now.plusSeconds(60),true})){
            candidate(22,(long)state[0],(long)state[1],(String)state[2],(String)state[3],(Instant)state[4],(boolean)state[5]);assertThrows(BusinessException.class,()->service.prepare(7,4,null));
        }verify(access,never()).resolve(anyLong(),anyLong());
    }
    @Test void savedCandidateUsesBusinessResolverAndMissingResourceBlocksCompletion(){
        document(List.of(),List.of(Map.of("id","s1","videoCandidateId",22)));candidate(22,7,4,"VIDEO","SAVED",now.minusSeconds(60),false);
        assertEquals(1,service.prepare(7,4,null).resources().size());when(access.resolve(7,22)).thenThrow(BusinessException.notFound());assertThrows(BusinessException.class,()->service.prepare(7,4,null));
    }
    @Test void assetScopePathOwnerSizeHashAndMediaTypeValidatedBeforeSigning(){
        document(List.of(Map.of("id","c1","kind","character","assetId",11)),List.of());asset(11,31);
        for(var object:List.of(object(31,8,"IMAGE"),new ObjectRow(31,7,"PERSISTENT","a".repeat(64),10,"image/png","persistent/7/../../outside",1,1,null,now),new ObjectRow(31,7,"PERSISTENT","a".repeat(64),256L*1024*1024+1,"image/png","persistent/7/a",1,1,null,now),new ObjectRow(31,7,"PERSISTENT","bad-sha",10,"image/png","persistent/7/a",1,1,null,now),object(31,7,"VIDEO"))){when(storage.object(31)).thenReturn(object);assertThrows(BusinessException.class,()->service.prepare(7,4,null));}
        verify(storage,never()).signedUrl(anyLong());
    }
    @Test void manifestControllerOnlyUsesAuthenticatedUserAndOwnedProject(){
        var controller=new com.vimix.workbench.controller.CreationStudioLocalSnapshotController(service);
        var result=controller.prepare(new com.vimix.common.auth.CurrentUser(7),4,new Request(3L,List.of()));assertEquals(4,result.data().projectId());
    }
    @Test void completeSnapshotSupportsAllThreeHundredOriginalClientShots(){
        var shots=java.util.stream.IntStream.rangeClosed(1,300).mapToObj(index->Map.of("id","shot-"+index)).toList();document(List.of(),shots);
        var selected=java.util.stream.IntStream.rangeClosed(1,300).mapToObj(index->new Selection("shot-"+index,null,null)).toList();
        assertEquals(300,((List<?>)service.prepare(7,4,new Request(3L,selected)).project().get("storyboards")).size());
        document(List.of(),java.util.stream.IntStream.rangeClosed(1,301).mapToObj(index->Map.of("id","shot-"+index)).toList());assertThrows(BusinessException.class,()->service.prepare(7,4,null));
    }
}
