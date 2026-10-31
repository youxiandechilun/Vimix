package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.*;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import com.vimix.workbench.service.media.VideoFramePreparation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class GenerationDependencyInputTest {
    @TempDir Path dir;

    @ParameterizedTest
    @ValueSource(strings={"9:16","16:9"})
    void previousVideoUsesExactSourceStepAndReusesPersistedPngForRecovery(String aspectRatio) throws Exception {
        var mapper=mock(GenerationInputMapper.class); var assets=mock(AssetService.class);
        var storage=mock(StorageService.class); var media=mock(CandidateMediaAccess.class);
        var frames=mock(VideoFramePreparation.class); var model=mock(ModelRow.class);
        var service=new GenerationInputService(mapper,assets,storage,media,JsonMapper.builder().build(),Clock.systemUTC(),frames);
        var frozen=new InputRow(22,"VIDEOS",99,"第二镜",6000,2,null,null,null,"[]",Instant.now(),21L,"PREVIOUS_VIDEO_LAST_FRAME",aspectRatio);
        var current=new AtomicReference<>(frozen);
        var source=new DependencyRow(21,"SUCCEEDED",310L,410L,"VIDEO");
        Path sourcePath=Files.write(dir.resolve("previous.mp4"),new byte[]{1});
        Path preparedPath=Files.write(dir.resolve("frame.png"),new byte[]{2});
        var sourceObject=object(410,"video/mp4"); var preparedObject=object(420,"image/png");
        when(mapper.dependency(7,22)).thenReturn(Optional.of(source));
        when(mapper.find(21)).thenReturn(Optional.of(new InputRow(21,"VIDEOS",99,"前镜原冻结输入",2000,1,null,null,null,"[]",Instant.now())));
        when(mapper.find(22)).thenAnswer(call -> Optional.of(current.get()));
        when(mapper.bindDependency(22,21,310,420)).thenAnswer(call -> {
            current.set(new InputRow(22,"VIDEOS",99,"第二镜",6000,2,420L,"IMAGE",310L,"[]",frozen.createdAt(),21L,"PREVIOUS_VIDEO_LAST_FRAME",aspectRatio));
            return 1;
        });
        when(storage.object(410)).thenReturn(sourceObject); when(storage.object(420)).thenReturn(preparedObject);
        when(storage.exists(any())).thenReturn(true); when(storage.path(sourceObject)).thenReturn(sourcePath);
        when(storage.path(preparedObject)).thenReturn(preparedPath);
        when(frames.lastFrame(sourcePath,dir,"last-frame-22",aspectRatio,2000L)).thenReturn(preparedPath);
        when(storage.stage(any(),anyLong())).thenReturn(new StorageService.Staged(preparedPath,"png",1,
                new ProbeResult("image/png","png",MediaKind.IMAGE,720,1280,null)));
        when(storage.commit(eq(7L),eq(Scope.TEMPORARY),any())).thenReturn(preparedObject);
        when(model.id()).thenReturn(99L);

        var input=service.input(7,frozen,model,Kind.VIDEO,dir);
        assertEquals(preparedPath,input.inputImage()); assertNull(input.inputVideo());
        assertEquals(aspectRatio,input.aspectRatio());
        assertEquals(310L,current.get().sourceCandidateId()); assertEquals(21L,current.get().sourceStepId());
        var recovery=service.input(7,current.get(),model,Kind.VIDEO,dir);
        assertEquals(preparedPath,recovery.inputImage());
        assertEquals(aspectRatio,recovery.aspectRatio());
        verify(frames,times(1)).lastFrame(sourcePath,dir,"last-frame-22",aspectRatio,2000L);
        verify(mapper,times(1)).bindDependency(22,21,310,420);
        verifyNoInteractions(media,assets);
    }

    @Test void unknownDependencyWaitsAndMissingOrWrongMediaDependencyFailsClosed() {
        var mapper=mock(GenerationInputMapper.class);
        var service=new GenerationInputService(mapper,mock(AssetService.class),mock(StorageService.class),
                mock(CandidateMediaAccess.class),JsonMapper.builder().build(),Clock.systemUTC());
        var row=new InputRow(22,"VIDEOS",99,"第二镜",6000,2,null,null,null,"[]",Instant.now(),21L,"PREVIOUS_VIDEO_LAST_FRAME");
        when(mapper.dependency(7,22)).thenReturn(Optional.of(new DependencyRow(21,"UNKNOWN",null,null,"VIDEO")));
        assertEquals(GenerationInputService.DependencyState.WAITING,service.dependencyState(7,row));
        when(mapper.dependency(7,22)).thenReturn(Optional.of(new DependencyRow(21,"SUCCEEDED",310L,410L,"IMAGE")));
        assertEquals(GenerationInputService.DependencyState.FAILED,service.dependencyState(7,row));
        assertEquals(GenerationInputService.DependencyState.FAILED,service.dependencyState(8,row));
    }

    @Test void identityImageUsesOnlyItsParentStepOriginalImageWithoutVideoCropOrHistoricalCandidateLookup() throws Exception {
        var mapper=mock(GenerationInputMapper.class);var assets=mock(AssetService.class);var storage=mock(StorageService.class);
        var media=mock(CandidateMediaAccess.class);var frames=mock(VideoFramePreparation.class);var model=mock(ModelRow.class);
        var service=new GenerationInputService(mapper,assets,storage,media,JsonMapper.builder().build(),Clock.systemUTC(),frames);
        var original=new InputRow(22,"IMAGES",99,"雨衣造型",1000,2,null,null,null,"[420]",Instant.now(),21L,"IDENTITY_IMAGE","2:1");
        var frozen=new InputRow(22,"IMAGES",99,"雨衣造型",1000,2,410L,"IMAGE",310L,"[420]",original.createdAt(),21L,"IDENTITY_IMAGE","2:1");
        var parent=object(410,"image/png");var auxiliary=object(420,"image/png");
        Path parentPath=Files.write(dir.resolve("parent.png"),new byte[]{1}),auxPath=Files.write(dir.resolve("auxiliary.png"),new byte[]{2});
        when(mapper.dependency(7,22)).thenReturn(Optional.of(new DependencyRow(21,"SUCCEEDED",310L,410L,"IMAGE")));
        when(mapper.find(22)).thenReturn(Optional.of(frozen));when(storage.object(410)).thenReturn(parent);when(storage.object(420)).thenReturn(auxiliary);
        when(storage.exists(any())).thenReturn(true);when(storage.path(parent)).thenReturn(parentPath);when(storage.path(auxiliary)).thenReturn(auxPath);when(model.id()).thenReturn(99L);
        var input=service.input(7,original,model,Kind.IMAGE,dir);
        assertEquals(parentPath,input.inputImage());assertEquals(java.util.List.of(auxPath),input.referenceImages());assertEquals("2:1",input.aspectRatio());
        verify(mapper).bindDependency(22,21,310,410);verifyNoInteractions(frames,assets,media);verify(storage,never()).stage(any(),anyLong());
    }

    private static ObjectRow object(long id,String mime) {
        return new ObjectRow(id,7,"TEMPORARY","hash",1,mime,"temporary/"+id,720,1280,6000L,Instant.now());
    }
}
