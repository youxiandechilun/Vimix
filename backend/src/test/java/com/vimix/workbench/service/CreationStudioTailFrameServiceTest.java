package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.AssetService.UploadSource;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioTailFrameMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.service.CreationStudioTailFrameService.Request;
import com.vimix.workbench.service.media.VideoFramePreparation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionStatus;

class CreationStudioTailFrameServiceTest {
    @TempDir Path directory;
    private final Instant now=Instant.parse("2026-10-27T12:00:00Z");
    private final Request portrait=new Request(21,"9:16");
    private final byte[] decodedFrame={ (byte)137,80,78,71,13,10,26,10,42 };
    private ProjectService projects;
    private CreationStudioTailFrameMapper mapper;
    private CandidateMediaAccess candidates;
    private StorageMapper objects;
    private StorageService storage;
    private VideoFramePreparation frames;
    private AssetService assets;
    private CreationStudioTailFrameService service;
    private Map<Long,ObjectRow> objectRows;
    private Map<Long,AssetRow> assetRows;
    private Map<String,Long> cache;
    private Map<String,Long> cacheWindows;
    private List<byte[]> uploaded;
    private ObjectRow video;

    @BeforeEach void setup() throws Exception {
        projects=mock(ProjectService.class);mapper=mock(CreationStudioTailFrameMapper.class);candidates=mock(CandidateMediaAccess.class);
        objects=mock(StorageMapper.class);frames=mock(VideoFramePreparation.class);assets=mock(AssetService.class);
        var properties=mock(VimixProperties.class);when(properties.dataPath()).thenReturn(directory);
        when(properties.publicBaseUrl()).thenReturn("http://127.0.0.1:18080");when(properties.credentialKey()).thenReturn("local-test-credential");
        storage=new StorageService(objects,mock(MediaProbe.class),properties,Clock.fixed(now,ZoneOffset.UTC));
        objectRows=new HashMap<>();assetRows=new HashMap<>();cache=new HashMap<>();cacheWindows=new HashMap<>();uploaded=new ArrayList<>();
        when(objects.find(anyLong())).thenAnswer(call->Optional.ofNullable(objectRows.get(call.getArgument(0))));
        when(projects.get(7,4)).thenReturn(new ProjectRow(4,7,null,"SAME_STYLE","NONE","项目","DRAFT",null,null,null,null,null,now,now,"STUDIO"));
        when(mapper.lockCandidate(7,4,21)).thenReturn(Optional.of(candidate(7,"VIDEO","AVAILABLE",false,now.plusSeconds(60))));
        when(mapper.visibleDuration(7,4,21)).thenReturn(Optional.of(1000));
        when(mapper.cachedAsset(eq(7L),eq(4L),eq(21L),anyString(),anyLong())).thenAnswer(call->java.util.Objects.equals(cacheWindows.get(call.getArgument(3)),call.getArgument(4))?Optional.ofNullable(cache.get(call.getArgument(3))):Optional.empty());
        when(mapper.cache(eq(7L),eq(4L),eq(21L),anyString(),anyLong(),anyLong(),any())).thenAnswer(call->{cache.put(call.getArgument(3),call.getArgument(5));cacheWindows.put(call.getArgument(3),call.getArgument(4));return 1;});
        when(assets.get(eq(7L),anyLong())).thenAnswer(call->{var row=assetRows.get(call.getArgument(1));if(row==null)throw BusinessException.notFound();return row;});
        video=file(31,"TEMPORARY","video/mp4",new byte[]{9,8,7,6});when(candidates.resolve(7,21)).thenReturn(video);
        when(frames.lastFrame(any(),any(),eq("last-frame"),anyString(),anyLong())).thenAnswer(call->{Path work=call.getArgument(1);return Files.write(work.resolve("last-frame.png"),decodedFrame);});
        var sequence=new AtomicLong(70);
        when(assets.upload(eq(7L),eq(AssetType.IMAGE),any(),anyString())).thenAnswer(call->{
            UploadSource source=call.getArgument(2);byte[] bytes=source.stream().readAllBytes();uploaded.add(bytes);
            assertEquals(decodedFrame.length,source.declaredBytes());assertEquals("tail-21.png",source.fileName());
            long id=sequence.incrementAndGet();ObjectRow object=file(1000+id,"PERSISTENT","image/png",bytes);
            var asset=new AssetRow(id,7,"IMAGE",call.getArgument(3),null,object.id(),null,"UPLOAD",null,now,now);assetRows.put(id,asset);return asset;
        });
        var transactions=mock(TransactionTemplate.class);Object lock=new Object();
        when(transactions.execute(any())).thenAnswer(call->{synchronized(lock){return ((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class));}});
        service=new CreationStudioTailFrameService(projects,mapper,candidates,storage,frames,assets,transactions,properties,Clock.fixed(now,ZoneOffset.UTC));
    }
    private ObjectRow file(long id,String scope,String mime,byte[] bytes) throws Exception {
        String prefix="TEMPORARY".equals(scope)?"temporary":"persistent";
        var row=new ObjectRow(id,7,scope,"a".repeat(64),bytes.length,mime,prefix+"/7/aa/file-"+id+".bin",100,200,1000L,now);
        Path path=storage.path(row);Files.createDirectories(path.getParent());Files.write(path,bytes);objectRows.put(id,row);return row;
    }
    private CandidateRow candidate(long owner,String kind,String status,boolean dev,Instant expiry) {
        return new CandidateRow(21,owner,4,41,51L,1,kind,"实际视频",31L,null,status,false,dev,now,expiry);
    }

    @Test void localDecodedFrameBecomesRealControlledImageAndSecondRequestUsesPersistentCache() throws Exception {
        var first=service.extract(7,4,portrait);
        assertFalse(first.cached());assertEquals(71,first.asset().id());assertEquals("IMAGE",first.asset().assetType());
        assertTrue(first.asset().url().startsWith("http://127.0.0.1:18080/api/v1/public/files/1071?"));
        assertArrayEquals(decodedFrame,uploaded.getFirst());assertEquals(71,cache.get("9:16"));
        verify(frames).lastFrame(eq(storage.path(video)),any(),eq("last-frame"),eq("9:16"),eq(1000L));
        var second=service.extract(7,4,portrait);assertTrue(second.cached());assertEquals(first.asset().id(),second.asset().id());
        verify(frames,times(1)).lastFrame(any(),any(),anyString(),anyString(),anyLong());verify(assets,times(1)).upload(anyLong(),any(),any(),anyString());
        verify(mapper,times(2)).lockCandidate(7,4,21);verify(candidates,times(2)).resolve(7,21);
        try(var children=Files.list(directory.resolve("temporary/studio-tail-frames"))){assertEquals(0,children.count());}
        assertTrue(Files.exists(storage.path(video)));
    }

    @Test void aspectRatiosCacheSeparatelyAndMissingCachedAssetIsReextracted() throws Exception {
        var first=service.extract(7,4,portrait);var landscape=service.extract(7,4,new Request(21,"16:9"));
        assertNotEquals(first.asset().id(),landscape.asset().id());assertFalse(landscape.cached());
        Files.delete(storage.path(objectRows.get(assetRows.get(first.asset().id()).objectId())));
        var repaired=service.extract(7,4,portrait);assertFalse(repaired.cached());assertNotEquals(first.asset().id(),repaired.asset().id());
        assertEquals(repaired.asset().id(),cache.get("9:16"));assertEquals(landscape.asset().id(),cache.get("16:9"));
    }

    @Test void oldEofCacheWithoutAVisibleWindowIsIgnoredAndMissingFrozenDurationFailsClosed() {
        var first=service.extract(7,4,portrait);cacheWindows.clear();
        var refreshed=service.extract(7,4,portrait);assertFalse(refreshed.cached());assertNotEquals(first.asset().id(),refreshed.asset().id());
        verify(frames,times(2)).lastFrame(any(),any(),anyString(),anyString(),eq(1000L));
        when(mapper.visibleDuration(7,4,21)).thenReturn(Optional.empty());
        assertThrows(BusinessException.class,()->service.extract(7,4,portrait));
        verify(frames,times(2)).lastFrame(any(),any(),anyString(),anyString(),anyLong());
    }

    @Test void crossAccountCandidateWrongKindDevelopmentAndExpiredAreRejectedBeforeExtractionOrUpload() {
        when(projects.get(8,4)).thenThrow(BusinessException.notFound());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.extract(8,4,portrait)).code());
        when(mapper.lockCandidate(7,4,21)).thenReturn(Optional.of(candidate(8,"VIDEO","AVAILABLE",false,now.plusSeconds(60))));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.extract(7,4,portrait)).code());
        for(var invalid:List.of(candidate(7,"IMAGE","AVAILABLE",false,now.plusSeconds(60)),candidate(7,"VIDEO","AVAILABLE",true,now.plusSeconds(60)),
                candidate(7,"VIDEO","AVAILABLE",false,now.minusSeconds(1)),candidate(7,"VIDEO","DISCARDED",false,now.plusSeconds(60)))) {
            when(mapper.lockCandidate(7,4,21)).thenReturn(Optional.of(invalid));
            assertEquals(ErrorCode.CANDIDATE_EXPIRED,assertThrows(BusinessException.class,()->service.extract(7,4,portrait)).code());
        }
        verifyNoInteractions(frames,assets,candidates);
    }

    @Test void savedCandidateUsesValidatedPersistentWorkAndCannotBypassExpiredWorkWithCachedTail() throws Exception {
        var saved=file(32,"PERSISTENT","video/mp4",new byte[]{5,4,3});
        when(mapper.lockCandidate(7,4,21)).thenReturn(Optional.of(candidate(7,"VIDEO","SAVED",false,now.minusSeconds(1))));
        when(candidates.resolve(7,21)).thenReturn(saved);assertNotNull(service.extract(7,4,portrait).asset());
        when(candidates.resolve(7,21)).thenThrow(new BusinessException(ErrorCode.CANDIDATE_EXPIRED,"已保存作品已过期"));
        assertThrows(BusinessException.class,()->service.extract(7,4,portrait));
        verify(frames,times(1)).lastFrame(any(),any(),anyString(),anyString(),anyLong());
    }

    @Test void unsafeOrMissingSourceAndInvalidFrameOutputNeverReachAssetUploadAndOnlyOwnWorkspaceIsRemoved() throws Exception {
        Files.delete(storage.path(video));assertThrows(BusinessException.class,()->service.extract(7,4,portrait));verifyNoInteractions(frames,assets);
        Files.write(storage.path(video),new byte[]{9,8,7,6});
        Path outside=Files.write(directory.resolve("outside.png"),decodedFrame);
        when(frames.lastFrame(any(),any(),anyString(),anyString(),anyLong())).thenReturn(outside);
        assertThrows(BusinessException.class,()->service.extract(7,4,portrait));assertTrue(Files.exists(outside));
        verify(assets,never()).upload(anyLong(),any(),any(),anyString());
        try(var children=Files.list(directory.resolve("temporary/studio-tail-frames"))){assertEquals(0,children.count());}
        when(frames.lastFrame(any(),any(),anyString(),anyString(),anyLong())).thenThrow(new IllegalStateException("ffmpeg failed"));
        assertThrows(BusinessException.class,()->service.extract(7,4,portrait));assertTrue(Files.exists(storage.path(video)));
    }

    @Test void concurrentSameCandidateSerializesWithCacheAndHasNoGenerationOrAuthorizationDependency() throws Exception {
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var first=executor.submit(()->service.extract(7,4,portrait));var second=executor.submit(()->service.extract(7,4,portrait));
            assertEquals(first.get().asset().id(),second.get().asset().id());
        }
        verify(frames,times(1)).lastFrame(any(),any(),anyString(),anyString(),anyLong());verify(assets,times(1)).upload(anyLong(),any(),any(),anyString());
        var annotation=CreationStudioTailFrameMapper.class.getMethod("lockCandidate",long.class,long.class,long.class).getAnnotation(Select.class);
        assertTrue(String.join(" ",annotation.value()).contains("FOR UPDATE"));
        for(var constructor:CreationStudioTailFrameService.class.getConstructors())for(Class<?> type:constructor.getParameterTypes())
            assertFalse(type.getName().contains("Billing")||type.getName().contains("Authorization")||type.getName().contains("GenerationService")||type.getName().contains("AgentUnit"));
    }
}
