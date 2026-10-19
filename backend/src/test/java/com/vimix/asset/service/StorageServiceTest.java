package com.vimix.asset.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.ProbeResult;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageServiceTest {
    @TempDir
    Path dir;

    private StorageService storage(StorageMapper mapper) {
        VimixProperties properties = mock(VimixProperties.class);
        when(properties.dataPath()).thenReturn(dir);
        return new StorageService(mapper, mock(MediaProbe.class), properties, Clock.systemUTC());
    }

    private StorageService.Staged staged() throws Exception {
        Path path = Files.write(dir.resolve("incoming.part"), new byte[] { 1 });
        return new StorageService.Staged(path, "a".repeat(64), 1,
                new ProbeResult("image/png", "png", MediaKind.IMAGE, 1, 1, null));
    }

    @Test
    void vanishedOwnerCannotCreateMetadataAndOnlyItsNewFileIsRemoved() throws Exception {
        StorageMapper mapper = mock(StorageMapper.class);
        StorageService storage = storage(mapper);
        var staged = staged();
        var error = assertThrows(BusinessException.class, () -> storage.commit(7, Scope.PERSISTENT, staged));
        assertEquals(ErrorCode.NOT_FOUND, error.code());
        assertFalse(Files.exists(staged.path()));
        assertFalse(Files.exists(dir.resolve("persistent/objects/7/aa/" + "a".repeat(64) + ".png")));
        verify(mapper, never()).delete(anyLong());
    }

    @Test
    void deduplicatedExistingObjectAndFileRemainUntouched() throws Exception {
        StorageMapper mapper = mock(StorageMapper.class);
        StorageService storage = storage(mapper);
        var existing = new ObjectRow(9, 7, "PERSISTENT", "a".repeat(64), 1, "image/png",
                "persistent/7/aa/existing.png", 1, 1, null, null);
        Path original = storage.path(existing);
        Files.createDirectories(original.getParent());
        Files.write(original, new byte[] { 2 });
        when(mapper.findByHash(7, "PERSISTENT", "a".repeat(64))).thenReturn(Optional.of(existing));
        assertEquals(existing, storage.commit(7, Scope.PERSISTENT, staged()));
        assertArrayEquals(new byte[] { 2 }, Files.readAllBytes(original));
        verify(mapper, never()).insert(any(), any(), any());
        verify(mapper, never()).delete(anyLong());
    }
}
