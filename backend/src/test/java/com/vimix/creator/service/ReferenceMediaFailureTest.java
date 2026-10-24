package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.model.SourceDtos.VideoItem;
import com.vimix.creator.service.SourceClient.SourceFailure;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReferenceMediaFailureTest {
    private final ReferenceMapper mapper = mock(ReferenceMapper.class);
    private final SourceClient client = mock(SourceClient.class);
    private final SourceConnectionService connections = mock(SourceConnectionService.class);
    private final SourceMediaService media = mock(SourceMediaService.class);
    private final ReferenceService references = new ReferenceService(mapper, mock(CreatorMapper.class), client,
            connections, media, Clock.systemUTC());

    private void referenceWithoutMedia() {
        var row = mock(ReferenceRow.class);
        when(row.sourceVideoId()).thenReturn("source-video");
        when(row.coverObjectId()).thenReturn(55L);
        when(mapper.find(7, 8)).thenReturn(Optional.of(row));
        when(connections.session(7)).thenReturn(Optional.empty());
    }

    @Test void detailFailureReportsNetworkReasonWithoutTryingDownload() {
        referenceWithoutMedia();
        when(client.video("source-video", null)).thenThrow(new SourceFailure("UPSTREAM_CONNECTION_FAILED",
                "连接抖音数据源失败，请检查网络或代理后重试", true));
        var error = assertThrows(BusinessException.class, () -> references.fetchMedia(7, 8));
        assertEquals("作品媒体获取失败：连接抖音数据源失败，请检查网络或代理后重试", error.getMessage());
        verify(mapper).updateMedia(8, null, "FAILED", null);
        verifyNoInteractions(media);
    }

    @Test void downloadFailurePreservesTheSpecificReasonInsteadOfCallingItMissingVideo() {
        referenceWithoutMedia();
        var item = mock(VideoItem.class);
        when(item.playUrl()).thenReturn("https://v5.zjcdn.com/video");
        when(client.video("source-video", null)).thenReturn(item);
        when(media.fetchRequired(7, item.playUrl(), MediaKind.VIDEO, null))
                .thenThrow(new SourceFailure("MEDIA_UNAVAILABLE", "媒体下载失败（HTTP 403）", true));
        var error = assertThrows(BusinessException.class, () -> references.fetchMedia(7, 8));
        assertEquals("作品媒体获取失败：媒体下载失败（HTTP 403）", error.getMessage());
        verify(mapper).updateMedia(8, null, "FAILED", null);
    }

    @Test void invalidDownloadedMediaAlsoRecordsTheFailedMediaState() {
        referenceWithoutMedia();
        var item = mock(VideoItem.class);
        when(item.playUrl()).thenReturn("https://v5.zjcdn.com/video");
        when(client.video("source-video", null)).thenReturn(item);
        when(media.fetchRequired(7, item.playUrl(), MediaKind.VIDEO, null))
                .thenThrow(new BusinessException(ErrorCode.FILE_REJECTED, "无法识别下载的视频文件"));
        var error = assertThrows(BusinessException.class, () -> references.fetchMedia(7, 8));
        assertTrue(error.getMessage().contains("无法识别下载的视频文件"));
        verify(mapper).updateMedia(8, null, "FAILED", null);
    }
}
