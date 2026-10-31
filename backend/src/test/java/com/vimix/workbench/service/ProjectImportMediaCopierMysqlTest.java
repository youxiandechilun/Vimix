package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** Real owner/hash storage rows and Spring rollback, restricted to an isolated database and local fixture bytes. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectImportMediaCopierMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir Path directory;
    StorageService storage;
    ProjectImportMediaCopier copier;
    @BeforeEach void localStorage() {
        var properties=mock(VimixProperties.class);when(properties.dataPath()).thenReturn(directory);
        storage=new StorageService(mapper(StorageMapper.class),mock(MediaProbe.class),properties,clock);
        copier=new ProjectImportMediaCopier(storage,properties);
    }
    ObjectRow source(long owner)throws Exception {
        Path file=Files.createTempFile(directory,"source-",".png");
        var image=new BufferedImage(2,3,BufferedImage.TYPE_INT_RGB);image.setRGB(0,0,0x4b9acd);
        ImageIO.write(image,"png",file.toFile());
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        return storage.commit(owner,Scope.PERSISTENT,new StorageService.Staged(file,sha,Files.size(file),
                new ProbeResult("image/png","png",MediaKind.IMAGE,2,3,null)));
    }
    long count(long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM storage_object WHERE owner_user_id=?",Long.class,owner);}
    void noTemporaryCopy()throws Exception {
        Path dir=directory.resolve("temporary/incoming");if(!Files.exists(dir))return;
        try(var files=Files.list(dir)){assertEquals(0,files.filter(p->p.getFileName().toString().startsWith("project-import-")).count());}
    }
    @Test void exactBytesBecomeAnIndependentOwnedPersistentObjectAndRepeatUsesNativeHashDedup()throws Exception {
        long originalOwner=user(),target=user();var source=source(originalOwner);byte[] bytes=Files.readAllBytes(storage.path(source));
        var first=transaction().execute(status->copier.copy(originalOwner,target,source.id(),Scope.PERSISTENT));
        var repeat=transaction().execute(status->copier.copy(originalOwner,target,source.id(),Scope.PERSISTENT));
        assertNotEquals(source.id(),first.id());assertEquals(first.id(),repeat.id());assertEquals(target,first.ownerUserId());
        assertEquals("PERSISTENT",first.scope());assertEquals(source.sha256(),first.sha256());assertEquals(source.sizeBytes(),first.sizeBytes());
        assertEquals(source.mimeType(),first.mimeType());assertEquals(source.width(),first.width());assertEquals(source.height(),first.height());assertEquals(source.durationMs(),first.durationMs());
        assertNotEquals(storage.path(source),storage.path(first));assertArrayEquals(bytes,Files.readAllBytes(storage.path(first)));
        assertArrayEquals(bytes,Files.readAllBytes(storage.path(source)));assertEquals(1,count(target));assertEquals(originalOwner,storage.object(source.id()).ownerUserId());noTemporaryCopy();
    }
    @Test void referenceScopeIsKeptSeparateFromPersistentDedupForOriginalSoundtrackUse()throws Exception {
        long owner=user(),target=user();var source=source(owner);
        var asset=transaction().execute(status->copier.copy(owner,target,source.id(),Scope.PERSISTENT));
        var reference=transaction().execute(status->copier.copy(owner,target,source.id(),Scope.REFERENCE));
        assertNotEquals(asset.id(),reference.id());assertEquals("REFERENCE",reference.scope());assertEquals(target,reference.ownerUserId());
        assertEquals(source.sha256(),reference.sha256());assertArrayEquals(Files.readAllBytes(storage.path(source)),Files.readAllBytes(storage.path(reference)));assertEquals(2,count(target));noTemporaryCopy();
    }
    @Test void rollbackRemovesOnlyTheNewTargetFileAndMetadataAndKeepsOriginalBytes()throws Exception {
        long owner=user(),target=user();var source=source(owner);byte[] bytes=Files.readAllBytes(storage.path(source));
        var copied=new AtomicReference<ObjectRow>();
        transaction().executeWithoutResult(status->{copied.set(copier.copy(owner,target,source.id(),Scope.PERSISTENT));assertTrue(storage.exists(copied.get()));status.setRollbackOnly();});
        assertNotNull(copied.get());assertFalse(Files.exists(storage.path(copied.get())));assertEquals(0,count(target));
        assertArrayEquals(bytes,Files.readAllBytes(storage.path(source)));assertEquals(1,count(owner));noTemporaryCopy();
    }
    @Test void rollbackOfDeduplicatedImportCannotDeletePreviouslyCommittedTarget()throws Exception {
        long owner=user(),target=user();var source=source(owner);var existing=transaction().execute(s->copier.copy(owner,target,source.id(),Scope.PERSISTENT));
        byte[] bytes=Files.readAllBytes(storage.path(existing));
        transaction().executeWithoutResult(s->{assertEquals(existing.id(),copier.copy(owner,target,source.id(),Scope.PERSISTENT).id());s.setRollbackOnly();});
        assertEquals(1,count(target));assertArrayEquals(bytes,Files.readAllBytes(storage.path(existing)));assertTrue(storage.exists(source));noTemporaryCopy();
    }
    @Test void wrongSourceOwnerAndMissingSourceRejectBeforeCreatingTarget()throws Exception {
        long owner=user(),target=user();var source=source(owner);
        var error=assertThrows(BusinessException.class,()->transaction().execute(s->copier.copy(target,target,source.id(),Scope.PERSISTENT)));
        assertEquals(ErrorCode.NOT_FOUND,error.code());assertEquals(0,count(target));assertTrue(storage.exists(source));
        Files.delete(storage.path(source));assertThrows(BusinessException.class,()->transaction().execute(s->copier.copy(owner,target,source.id(),Scope.PERSISTENT)));
        assertEquals(0,count(target));noTemporaryCopy();
    }
    @Test void changedSourceLengthOrSameLengthHashCannotBeImportedOrSilentlyRepaired()throws Exception {
        long owner=user(),target=user();var source=source(owner);byte[] original=Files.readAllBytes(storage.path(source));
        Files.write(storage.path(source),new byte[]{1});assertThrows(BusinessException.class,()->transaction().execute(s->copier.copy(owner,target,source.id(),Scope.PERSISTENT)));
        byte[] corrupt=original.clone();corrupt[corrupt.length-1]^=1;Files.write(storage.path(source),corrupt);
        assertThrows(BusinessException.class,()->transaction().execute(s->copier.copy(owner,target,source.id(),Scope.PERSISTENT)));
        assertEquals(0,count(target));assertArrayEquals(corrupt,Files.readAllBytes(storage.path(source)));noTemporaryCopy();
    }
    @Test void vanishedTargetOwnerRollsBackItsCopyWithoutChangingSource()throws Exception {
        long owner=user();var source=source(owner);byte[] bytes=Files.readAllBytes(storage.path(source));long absent=Long.MAX_VALUE-1;
        assertThrows(BusinessException.class,()->transaction().execute(s->copier.copy(owner,absent,source.id(),Scope.PERSISTENT)));
        assertEquals(0,count(absent));assertArrayEquals(bytes,Files.readAllBytes(storage.path(source)));noTemporaryCopy();
    }
    @Test void aCorruptExistingTargetCannotBeAcceptedThroughHashMetadataDedup()throws Exception {
        long owner=user(),target=user();var source=source(owner);var first=transaction().execute(s->copier.copy(owner,target,source.id(),Scope.PERSISTENT));
        byte[] original=Files.readAllBytes(storage.path(source)),corrupt=original.clone();corrupt[0]^=1;Files.write(storage.path(first),corrupt);
        assertThrows(BusinessException.class,()->transaction().execute(s->copier.copy(owner,target,source.id(),Scope.PERSISTENT)));
        assertEquals(1,count(target));assertArrayEquals(corrupt,Files.readAllBytes(storage.path(first)));assertArrayEquals(original,Files.readAllBytes(storage.path(source)));noTemporaryCopy();
    }
    @Test void callerMustHaveActiveTransaction()throws Exception {
        long owner=user(),target=user();var source=source(owner);
        assertThrows(IllegalStateException.class,()->copier.copy(owner,target,source.id(),Scope.PERSISTENT));
        assertEquals(0,count(target));assertTrue(storage.exists(source));noTemporaryCopy();
    }
}
