package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.service.StorageService;
import com.vimix.creator.service.SourceClient.SourceFailure;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class SourceMediaServiceTest {
    private final SourceClient client = mock(SourceClient.class);
    private final StorageService storage = mock(StorageService.class);
    private final SourceMediaService media = new SourceMediaService(client, storage);

    @Test void requiredMediaPreservesOriginalDownloadError() {
        var failure = new SourceFailure("MEDIA_UNAVAILABLE", "媒体下载失败（HTTP 403）", true);
        when(client.downloadUrls(List.of("https://v5.zjcdn.com/video"), null)).thenThrow(failure);
        var actual = assertThrows(SourceFailure.class,
                () -> media.fetchRequired(7, "https://v5.zjcdn.com/video", MediaKind.VIDEO, null));
        assertSame(failure, actual);
        verifyNoInteractions(storage);
    }

    @Test void optionalCoverFailureStillDoesNotBlockReferenceImport() {
        when(client.downloadUrls(List.of("https://image.example.test/cover"), null))
                .thenThrow(new SourceFailure("MEDIA_UNAVAILABLE", "封面暂不可用", true));
        assertTrue(media.fetch(7, "https://image.example.test/cover", MediaKind.IMAGE, null).isEmpty());
    }

    @Test void unreadableDownloadedFileIsARealFailureAndTemporaryPathIsReleased() {
        Path missing = Path.of("target", "missing-source-file-for-test.bin");
        when(client.downloadUrls(List.of("https://v5.zjcdn.com/video"), null)).thenReturn(missing);
        var error = assertThrows(SourceFailure.class,
                () -> media.fetchRequired(7, "https://v5.zjcdn.com/video", MediaKind.VIDEO, null));
        assertEquals("MEDIA_READ_FAILED", error.code());
        assertInstanceOf(java.io.IOException.class, error.getCause());
        verify(storage).discard(missing);
        verify(storage, never()).commit(anyLong(), any(), any());
    }

    @Test void missingVideoUrlFailsBeforeDownload() {
        var error = assertThrows(SourceFailure.class, () -> media.fetchRequired(7, null, MediaKind.VIDEO, null));
        assertEquals("MEDIA_UNAVAILABLE", error.code());
        verifyNoInteractions(client, storage);
    }
}
