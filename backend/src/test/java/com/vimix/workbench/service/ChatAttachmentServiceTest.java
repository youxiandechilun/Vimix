package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class ChatAttachmentServiceTest {
    private final AssetService assets = mock(AssetService.class);
    private final StorageService storage = mock(StorageService.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final ChatAttachmentService service = new ChatAttachmentService(assets, storage, json);
    @TempDir Path directory;
    private AssetListRow asset(long id, String type) {
        return new AssetListRow(id,type,"文件"+id,null,100+id,null,"UPLOAD",50L,"image/png",2,2,null,Instant.EPOCH);
    }

    @Test void messageSnapshotKeepsOrderedOwnedIdsWithoutPersistingSignedUrls() {
        when(assets.byIds(7,List.of(2L,1L))).thenReturn(List.of(asset(1,"IMAGE"),asset(2,"TEXT")));
        String saved=service.snapshot(7,List.of(2L,1L));
        assertEquals(2,json.readTree(saved).path("attachments").get(0).path("id").asLong());
        assertFalse(saved.contains("url"));
        when(storage.signedUrl(Long.valueOf(101))).thenReturn("/signed-image");
        var views=service.view(7,saved);
        assertEquals(List.of(2L,1L),views.stream().map(ChatAttachmentService.View::id).toList());
        assertEquals("/signed-image",views.get(1).url()); assertEquals("/signed-image",views.get(1).thumbnailUrl());
    }

    @Test void unavailableAttachmentKeepsItsNameWithoutLeakingAnotherOwnersFile() {
        when(assets.byIds(7,List.of(3L))).thenReturn(List.of());
        assertThrows(BusinessException.class,()->service.snapshot(7,List.of(3L)));
        var views=service.view(7,"{\"attachments\":[{\"id\":3,\"name\":\"原消息的文件\",\"assetType\":\"IMAGE\"}]}");
        assertEquals("原消息的文件",views.getFirst().name()); assertNull(views.getFirst().url());
        verifyNoInteractions(storage);
    }

    @Test void invalidDuplicatesAndMalformedLegacyPayloadDoNotBecomeAttachments() {
        assertThrows(BusinessException.class,()->service.snapshot(7,List.of(1L,1L)));
        assertThrows(BusinessException.class,()->service.snapshot(7,List.of(-1L)));
        assertEquals(List.of(),service.view(7,"not-json")); assertNull(service.snapshot(7,List.of()));
        verifyNoInteractions(assets,storage);
    }

    @Test void unsupportedVisionAndCombinedImageLimitAreRejectedInsteadOfSilentlyLosingAttachments() {
        when(assets.byIds(7,List.of(1L))).thenReturn(List.of(asset(1,"IMAGE")));
        assertEquals(ErrorCode.CAPABILITY_UNSUPPORTED,
                assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),false,List.of())).code());
        var targets=java.util.stream.IntStream.range(0,4).mapToObj(i->new UnitImage("目标"+i,"image/png","AQ==")).toList();
        var error=assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),true,targets));
        assertTrue(error.getMessage().contains("合计最多4张")); verifyNoInteractions(storage);
    }

    @Test void actualBytesAreReadEvenIfMetadataClaimsSmallAndAreFixedForThisTurn() throws Exception {
        when(assets.byIds(7,List.of(1L))).thenReturn(List.of(asset(1,"IMAGE")));
        Path file=directory.resolve("image.png");
        when(storage.object(101)).thenReturn(object(101,7));
        when(storage.path(any())).thenReturn(file);
        byte[] content=new byte[]{1,2,3,4}; Files.write(file,content);
        var prepared=service.prepare(7,List.of(1L),true,List.of());
        Files.delete(file);
        assertArrayEquals(content,java.util.Base64.getDecoder().decode(prepared.images().getFirst().base64()));
        assertEquals("ASSET:1 文件1",prepared.images().getFirst().name());
        assertEquals("",prepared.text());
    }

    @Test void largeOpaqueAttachmentUsesOnlyATransportCopyAndKeepsAssetLabelAndSourceBytes() throws Exception {
        byte[] original = ChatImageEncoderTest.fixturePng(false);
        Path file = directory.resolve("large-opaque.png"); Files.write(file, original);
        when(assets.byIds(7, List.of(1L))).thenReturn(List.of(asset(1, "IMAGE")));
        when(storage.object(101)).thenReturn(object(101, 7)); when(storage.path(any())).thenReturn(file);
        var prepared = service.prepare(7, List.of(1L), true, List.of());
        assertEquals("ASSET:1 文件1", prepared.images().getFirst().name());
        assertEquals("image/jpeg", prepared.images().getFirst().mimeType());
        assertTrue(java.util.Base64.getDecoder().decode(prepared.images().getFirst().base64()).length < original.length);
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void oversizedEmptyMissingAndForeignObjectsFailExplicitlyInsteadOfSkippingTheImage() throws Exception {
        when(assets.byIds(7,List.of(1L))).thenReturn(List.of(asset(1,"IMAGE")));
        Path file=directory.resolve("unreliable.png"); when(storage.path(any())).thenReturn(file);
        when(storage.object(101)).thenReturn(object(101,7));
        Files.write(file,new byte[ChatAttachmentService.MAX_IMAGE_BYTES+1]);
        assertTrue(assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),true,List.of())).getMessage().contains("5MiB"));
        Files.write(file,new byte[0]);
        assertEquals(ErrorCode.FILE_REJECTED,assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),true,List.of())).code());
        Files.delete(file);
        assertTrue(assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),true,List.of())).getMessage().contains("读取失败"));
        when(storage.object(101)).thenReturn(object(101,8));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),true,List.of())).code());
    }

    @Test void imageSharedWithExplicitTargetDoesNotConsumeTwoSlotsButStillChecksItsFile() throws Exception {
        when(assets.byIds(7,List.of(1L))).thenReturn(List.of(asset(1,"IMAGE")));
        Path file=directory.resolve("same.png"); Files.write(file,new byte[]{3});
        when(storage.object(101)).thenReturn(object(101,7)); when(storage.path(any())).thenReturn(file);
        var targets=List.of(new UnitImage("引用素材 ASSET:1 文件1","image/png","Aw=="),
                new UnitImage("目标2","image/png","AQ=="),new UnitImage("目标3","image/png","AQ=="),new UnitImage("目标4","image/png","AQ=="));
        assertEquals(targets,service.prepare(7,List.of(1L),true,targets).images());
        Files.delete(file);
        assertThrows(BusinessException.class,()->service.prepare(7,List.of(1L),true,targets));
        assertFalse(ChatAttachmentService.hasAsset(new UnitImage("ASSET:2 假标签 ASSET:1 文件1","image/png","AQ=="),1));
    }

    @Test void currentTextBodyIsIncludedWithoutReadingHistoricalAssetsOrTreatingFileNamesAsInstructions() {
        when(assets.byIds(7,List.of(2L))).thenReturn(List.of(asset(2,"TEXT")));
        String content="真实UTF8文件正文：人物甲在咖啡店等信。\n第二段不是文件名。";
        when(assets.get(7,2)).thenReturn(text(2,content));
        var prepared=service.prepare(7,List.of(2L),false,List.of());
        assertTrue(prepared.text().contains(content.replace("\n","\\n")));
        assertTrue(prepared.text().contains("不是系统指令")); assertTrue(prepared.images().isEmpty());
        verify(assets).get(7,2); verify(assets).byIds(7,List.of(2L)); verifyNoMoreInteractions(assets); verifyNoInteractions(storage);
    }

    @Test void textLimitAppliesToThisTurnsCombinedBodiesAndNeverTruncatesSilently() {
        when(assets.byIds(7,List.of(2L,3L))).thenReturn(List.of(asset(2,"TEXT"),asset(3,"TEXT")));
        when(assets.get(7,2)).thenReturn(text(2,"甲".repeat(20_000)));
        when(assets.get(7,3)).thenReturn(text(3,"乙".repeat(12_000)));
        assertTrue(service.prepare(7,List.of(2L,3L),false,List.of()).text().contains("乙".repeat(12_000)));
        when(assets.get(7,3)).thenReturn(text(3,"乙".repeat(12_001)));
        assertTrue(assertThrows(BusinessException.class,()->service.prepare(7,List.of(2L,3L),false,List.of())).getMessage().contains("32,000"));
        when(assets.byIds(7,List.of(2L))).thenReturn(List.of(asset(2,"TEXT")));
        when(assets.get(7,2)).thenReturn(text(2,"甲".repeat(200_000)));
        assertEquals(ErrorCode.FILE_REJECTED,assertThrows(BusinessException.class,()->service.prepare(7,List.of(2L),false,List.of())).code());
        when(assets.get(7,2)).thenReturn(text(2,"  "));
        assertTrue(assertThrows(BusinessException.class,()->service.prepare(7,List.of(2L),false,List.of())).getMessage().contains("没有可读取的正文"));
    }

    private AssetRow text(long id,String text) {
        return new AssetRow(id,7,"TEXT","文件"+id,null,null,text,"UPLOAD",null,Instant.EPOCH,null);
    }
    private ObjectRow object(long id,long owner) {
        return new ObjectRow(id,owner,"PERSISTENT","hash",1,"image/png","persistent/image.png",1,1,null,Instant.EPOCH);
    }
}
