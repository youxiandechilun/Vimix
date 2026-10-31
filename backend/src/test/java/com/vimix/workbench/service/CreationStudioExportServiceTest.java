package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.controller.CreationStudioExportController;
import com.vimix.workbench.mapper.CreationStudioExportMapper;
import com.vimix.workbench.mapper.CreationStudioExportMapper.MediaRow;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.model.CreationStudioModels.Row;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipInputStream;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioExportServiceTest {
    @TempDir Path directory;
    private final Instant now=Instant.parse("2026-10-27T12:00:00Z");
    private final JsonMapper json=JsonMapper.builder().build();
    private ProjectService projects;
    private CreationStudioMapper documents;
    private CreationStudioExportMapper sources;
    private AssetMapper assets;
    private StorageMapper objects;
    private StorageService storage;
    private VimixProperties properties;
    private CreationStudioExportService service;

    @BeforeEach void setup() {
        projects=mock(ProjectService.class);documents=mock(CreationStudioMapper.class);sources=mock(CreationStudioExportMapper.class);
        assets=mock(AssetMapper.class);objects=mock(StorageMapper.class);properties=mock(VimixProperties.class);
        when(properties.dataPath()).thenReturn(directory);
        storage=new StorageService(objects,mock(MediaProbe.class),properties,Clock.fixed(now,ZoneOffset.UTC));
        service=new CreationStudioExportService(projects,documents,sources,assets,storage,properties,json,Clock.fixed(now,ZoneOffset.UTC));
        when(projects.get(7,4)).thenReturn(project(7,"STUDIO","DRAFT"));
        when(sources.candidates(anyLong(),anyLong(),anyLong(),anyInt())).thenReturn(List.of());
        when(sources.works(anyLong(),anyLong(),anyLong(),anyInt())).thenReturn(List.of());
        document(Map.of("schemaVersion",1,"script","原始剧本","assets",List.of(),"shots",List.of(),"settings",Map.of()));
    }
    private ProjectRow project(long owner,String workspace,String status){return new ProjectRow(4,owner,null,"SAME_STYLE","NONE","项目../../危险名\r\nX",status,null,null,null,null,null,now,now,workspace);}
    private void document(Map<String,Object> value){when(documents.find(4)).thenReturn(Optional.of(new Row(4,3,json.writeValueAsString(value),now)));}
    private ObjectRow file(long id,long owner,String scope,String mime,byte[] bytes) throws IOException {
        String prefix="PERSISTENT".equals(scope)?"persistent":"temporary";
        var row=new ObjectRow(id,owner,scope,"a".repeat(64),bytes.length,mime,prefix+"/"+owner+"/aa/file-"+id+".bin",1,1,1000L,now);
        Path path=storage.path(row);Files.createDirectories(path.getParent());Files.write(path,bytes);
        when(objects.find(id)).thenReturn(Optional.of(row));return row;
    }
    private AssetRow asset(long id,long owner,String kind,Long objectId){return new AssetRow(id,owner,kind,"用户素材",null,objectId,null,"UPLOAD",null,now,now);}
    private MediaRow media(long id,String kind,Long objectId,String status,Instant expires,boolean dev){return new MediaRow(id,7,4,kind,"真实结果",objectId,status,dev,expires,false,null);}
    private Map<String,byte[]> zip(Path path) throws IOException {
        Map<String,byte[]> entries=new LinkedHashMap<>();
        try(ZipInputStream input=new ZipInputStream(Files.newInputStream(path),StandardCharsets.UTF_8)){
            java.util.zip.ZipEntry entry;while((entry=input.getNextEntry())!=null)entries.put(entry.getName(),input.readAllBytes());
        }return entries;
    }

    @Test void archiveContainsEditableDocumentAndActualLocalMediaWithSafeNamesAndDeduplicatedObjects() throws Exception {
        byte[] image={1,2,3,4},video={9,8,7,6,5};file(31,7,"PERSISTENT","image/png",image);file(32,7,"TEMPORARY","video/mp4",video);
        when(assets.find(7,11)).thenReturn(Optional.of(asset(11,7,"IMAGE",31L)));
        document(Map.of("schemaVersion",1,"script","剧本原句","assets",List.of(Map.of("id","../角色","assetId",11,"imageUrl","https://remote.invalid/no-download.png")),
                "shots",List.of(Map.of("firstFrameAssetId",11)),"settings",Map.of()));
        when(sources.candidates(7,4,0,100)).thenReturn(List.of(media(21,"VIDEO",32L,"AVAILABLE",now.plusSeconds(60),false)));
        when(sources.works(7,4,0,100)).thenReturn(List.of(media(22,"IMAGE",31L,"PERMANENT",null,false)));
        Path temp;
        try(var archive=service.prepare(7,4)){
            temp=archive.path();assertEquals("vimix-project-4.zip",archive.filename());Map<String,byte[]> contents=zip(temp);
            assertArrayEquals(image,contents.get("media/object-31.png"));assertArrayEquals(video,contents.get("media/object-32.mp4"));
            assertEquals(4,contents.size());assertTrue(new String(contents.get("project.json"),StandardCharsets.UTF_8).contains("剧本原句"));
            assertTrue(contents.keySet().stream().noneMatch(name->name.contains("..")||name.contains("\\")));
            var manifest=json.readTree(contents.get("manifest.json"));assertEquals(3,manifest.path("documentRevision").asInt());
            assertFalse(manifest.path("remoteUrlsDownloaded").asBoolean());assertEquals(3,manifest.path("entries").size());
            for(var entry:manifest.path("entries"))assertEquals("INCLUDED",entry.path("outcome").asText());
        }
        assertFalse(Files.exists(temp));verify(assets,times(1)).find(7,11);verify(objects,never()).insert(any(),any(),any());verify(objects,never()).delete(anyLong());
    }

    @Test void otherOwnerOrWorkbenchProjectIsRejectedBeforeReadingAnyDocumentsOrMedia() {
        when(projects.get(8,4)).thenThrow(BusinessException.notFound());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.prepare(8,4)).code());
        when(projects.get(7,4)).thenReturn(project(7,"WORKBENCH","DRAFT"));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.prepare(7,4)).code());
        verifyNoInteractions(sources,assets,objects);verify(documents,never()).find(anyLong());
    }

    @Test void unavailableAndForeignDocumentReferencesAreReportedWithoutReadingTheirObjects() throws Exception {
        document(Map.of("assets",List.of(Map.of("assetId",12),Map.of("referenceAssetIds",List.of(13))),"shots",List.of(Map.of("firstFrameAssetId",14))));
        when(assets.find(7,12)).thenReturn(Optional.empty());when(assets.find(7,13)).thenReturn(Optional.of(asset(13,8,"IMAGE",33L)));
        when(assets.find(7,14)).thenReturn(Optional.of(asset(14,7,"IMAGE",34L)));
        when(objects.find(34)).thenReturn(Optional.of(new ObjectRow(34,8,"PERSISTENT","a",1,"image/png","persistent/8/private.png",1,1,null,now)));
        try(var archive=service.prepare(7,4)){
            var contents=zip(archive.path());assertEquals(2,contents.size());String manifest=new String(contents.get("manifest.json"),StandardCharsets.UTF_8);
            assertTrue(manifest.contains("ASSET_UNAVAILABLE"));assertTrue(manifest.contains("OBJECT_NOT_OWNED"));assertFalse(manifest.contains("private.png"));
        }
        verify(objects,never()).find(33);
    }

    @Test void missingExpiredDiscardedArchivedAndDevelopmentItemsAreExcludedAndManifestExplainsEach() throws Exception {
        when(objects.find(40)).thenReturn(Optional.of(new ObjectRow(40,7,"TEMPORARY","a",10,"image/png","temporary/7/aa/missing.png",1,1,null,now)));
        when(sources.candidates(7,4,0,100)).thenReturn(List.of(media(1,"IMAGE",40L,"AVAILABLE",now.plusSeconds(60),false),
                media(2,"VIDEO",41L,"AVAILABLE",now.minusSeconds(1),false),media(3,"IMAGE",42L,"DISCARDED",now.plusSeconds(60),false),
                media(4,"IMAGE",43L,"AVAILABLE",now.plusSeconds(60),true)));
        when(sources.works(7,4,0,100)).thenReturn(List.of(media(5,"VIDEO",44L,"ARCHIVED",now.plusSeconds(60),false),
                media(6,"IMAGE",45L,"RECOVERABLE",now.minusSeconds(1),false)));
        try(var archive=service.prepare(7,4)){
            var contents=zip(archive.path());assertEquals(2,contents.size());String manifest=new String(contents.get("manifest.json"),StandardCharsets.UTF_8);
            for(String reason:List.of("LOCAL_FILE_MISSING","EXPIRED","RESULT_NOT_AVAILABLE","DEVELOPMENT_RESULT","ARCHIVED","EXPIRED_OR_REMOVED"))assertTrue(manifest.contains(reason),reason);
        }
        verify(objects,never()).find(41);verify(objects,never()).find(42);verify(objects,never()).find(43);verify(objects,never()).find(44);verify(objects,never()).find(45);
    }

    @Test void malformedStorageKeysAndResolvedPathsOutsideTrustedScopeAreNotExported() throws Exception {
        when(objects.find(50)).thenReturn(Optional.of(new ObjectRow(50,7,"PERSISTENT","a",3,"image/png","persistent/../../outside.png",1,1,null,now)));
        when(sources.candidates(7,4,0,100)).thenReturn(List.of(media(1,"IMAGE",50L,"AVAILABLE",now.plusSeconds(60),false)));
        try(var archive=service.prepare(7,4)){assertTrue(new String(zip(archive.path()).get("manifest.json"),StandardCharsets.UTF_8).contains("UNSAFE_STORAGE_PATH"));}
        var outside=Files.write(directory.resolve("outside-secret.png"),new byte[]{1,2,3});
        StorageService untrustedResolver=mock(StorageService.class);var row=new ObjectRow(51,7,"PERSISTENT","a",3,"image/png","persistent/7/file.png",1,1,null,now);
        when(untrustedResolver.object(51)).thenReturn(row);when(untrustedResolver.path(row)).thenReturn(outside);
        when(sources.candidates(7,4,0,100)).thenReturn(List.of(media(2,"IMAGE",51L,"AVAILABLE",now.plusSeconds(60),false)));
        var defended=new CreationStudioExportService(projects,documents,sources,assets,untrustedResolver,properties,json,Clock.fixed(now,ZoneOffset.UTC));
        try(var archive=defended.prepare(7,4)){assertEquals(2,zip(archive.path()).size());assertTrue(new String(zip(archive.path()).get("manifest.json"),StandardCharsets.UTF_8).contains("UNSAFE_STORAGE_PATH"));}
    }

    @Test void keysetPagesAreBoundedAndSavedWorkTextIsIncludedWithoutAnyGenerationDependency() throws Exception {
        List<MediaRow> first=new ArrayList<>();for(long id=1;id<=100;id++)first.add(media(id,"IMAGE",null,"DISCARDED",now,false));
        when(sources.candidates(7,4,0,100)).thenReturn(first);when(sources.candidates(7,4,100,100)).thenReturn(List.of(media(101,"TEXT",null,"AVAILABLE",now.plusSeconds(60),false)));
        when(sources.candidateText(7,4,101)).thenReturn(Optional.of("候选剧本原文"));
        when(sources.works(7,4,0,100)).thenReturn(List.of(media(201,"TEXT",null,"PERMANENT",null,false)));
        when(sources.workText(7,4,201)).thenReturn(Optional.of("保存后的剧本"));
        try(var archive=service.prepare(7,4)){
            var contents=zip(archive.path());assertEquals("候选剧本原文",new String(contents.get("texts/candidate-101.txt"),StandardCharsets.UTF_8));
            assertEquals("保存后的剧本",new String(contents.get("texts/work-201.txt"),StandardCharsets.UTF_8));
        }
        verify(sources).candidates(7,4,100,100);verifyNoInteractions(objects);
        for(var method:CreationStudioExportMapper.class.getDeclaredMethods())assertTrue(method.isAnnotationPresent(Select.class));
        for(var constructor:CreationStudioExportService.class.getConstructors())for(Class<?> type:constructor.getParameterTypes())
            assertFalse(type.getName().contains("Billing")||type.getName().contains("Authorization")||type.getName().contains("GenerationService")||type.getName().contains("AgentUnit"));
    }

    @Test void controllerUsesZipAttachmentAndCleansTemporaryArchiveAfterSuccessOrClientDisconnect() throws Exception {
        var controller=new CreationStudioExportController(service);var response=new MockHttpServletResponse();
        controller.download(new CurrentUser(7),4,response);
        assertEquals("application/zip",response.getContentType());assertEquals("attachment; filename=\"vimix-project-4.zip\"",response.getHeader("Content-Disposition"));
        assertTrue(response.getContentAsByteArray().length>0);try(var files=Files.list(directory.resolve("temporary/exports"))){assertEquals(0,files.count());}
        var disconnected=mock(HttpServletResponse.class);
        when(disconnected.getOutputStream()).thenReturn(new ServletOutputStream(){@Override public boolean isReady(){return true;}@Override public void setWriteListener(WriteListener listener){}@Override public void write(int value)throws IOException{throw new IOException("client disconnected");}});
        assertThrows(IOException.class,()->controller.download(new CurrentUser(7),4,disconnected));
        try(var files=Files.list(directory.resolve("temporary/exports"))){assertEquals(0,files.count());}
    }

    @Test void mainReferenceIsIncludedInTheProjectArchiveWithoutReplacingFinishedCover() throws Exception {
        byte[] reference={5,6,7};file(31,7,"PERSISTENT","image/png",reference);
        when(assets.find(7,11)).thenReturn(Optional.of(asset(11,7,"IMAGE",31L)));
        document(Map.of("schemaVersion",1,"script","原文","assets",List.of(Map.of("id","lin","mainReferenceAssetId",11,"mainReferenceImageUrl","/reference.png")),"shots",List.of(),"settings",Map.of()));
        try(var archive=service.prepare(7,4)){
            var files=zip(archive.path());
            assertArrayEquals(reference,files.get("media/object-31.png"));
            assertTrue(new String(files.get("project.json"),StandardCharsets.UTF_8).contains("mainReferenceAssetId"));
        }
    }
}
