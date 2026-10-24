package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.model.SourceDtos.VideoItem;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReferencePlaybackServiceTest {
    private final ReferenceService references=mock(ReferenceService.class);
    private final SourceClient source=mock(SourceClient.class);
    private final SourceConnectionService connections=mock(SourceConnectionService.class);
    private final StorageService storage=mock(StorageService.class);
    private final VimixProperties properties=mock(VimixProperties.class);
    private final Clock clock=mock(Clock.class);
    private final HttpClient http=mock(HttpClient.class);
    private final ReferenceRow row=mock(ReferenceRow.class);
    private final VideoItem item=mock(VideoItem.class);
    private final ReferencePlaybackService service=new ReferencePlaybackService(references,source,connections,storage,properties,clock,http);

    private void prepare() {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T00:00:00Z"));
        when(references.get(7,1)).thenReturn(row);
        when(row.mediaStatus()).thenReturn("NOT_FETCHED");
        when(row.sourceVideoId()).thenReturn("source-video");
        when(connections.session(7)).thenReturn(Optional.empty());
        when(source.video("source-video",null)).thenReturn(item);
        when(item.playUrl()).thenReturn("https://v11-weba.douyinvod.com/video/test.mp4");
        when(properties.publicBaseUrl()).thenReturn("http://127.0.0.1:18080");
    }
    @Test void previewDoesNotDownloadTheFileAndReusesTheResolvedAddress() {
        prepare();
        var first=service.prepare(7,1,false);
        assertEquals(first.url(),service.prepare(7,1,false).url());
        assertFalse(first.local());
        assertFalse(first.url().contains("douyinvod"));
        verify(source,times(1)).video("source-video",null);
        verify(source,never()).download(anyString(),nullable(SourceClient.SourceSession.class));
        verifyNoInteractions(storage,http);
    }
    @Test void alreadyDownloadedFilesAreAvailableWithoutCallingTheSource() {
        prepare();
        when(row.mediaObjectId()).thenReturn(42L); when(row.mediaStatus()).thenReturn("FETCHED");
        when(storage.signedUrl(42L)).thenReturn("http://127.0.0.1:18080/cached-file");
        assertTrue(service.prepare(7,1,false).local());
        verifyNoInteractions(source,connections,http);
    }
    @Test void sourceVideoOnZjcdnCanBePreparedWithoutChangingItsSignedQuery() {
        prepare();
        String upstream="https://v3-dy-o.zjcdn.com/video/test.mp4?expire=123&signature=a%2Fb%2Bc";
        when(item.playUrl()).thenReturn(upstream);
        assertNotNull(service.prepare(7,1,false).url());
        assertEquals(URI.create(upstream),ReferencePlaybackService.mediaUri(upstream));
        assertEquals("v5-dy-ov-experiment.zjcdn.com",ReferencePlaybackService
                .mediaUri("https://v5-dy-ov-experiment.zjcdn.com/video/test.mp4").getHost());
        verifyNoInteractions(http);
    }
    @Test void rangeIsForwardedAndTheBodyIsNotReadBeforeStreamingStarts() throws Exception {
        prepare();
        var preview=service.prepare(7,1,false);
        var reads=new AtomicInteger();
        InputStream body=new ByteArrayInputStream(new byte[10]) {
            @Override public synchronized int read(byte[] target,int offset,int length) { reads.incrementAndGet(); return super.read(target,offset,length); }
        };
        @SuppressWarnings("unchecked") HttpResponse<InputStream> response=mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(206);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("video/mp4"),"Content-Range",List.of("bytes 10-19/100")),(a,b) -> true));
        when(response.body()).thenReturn(body);
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any())).thenReturn(response);
        String token=preview.url().substring(preview.url().lastIndexOf('/')+1);
        try(var stream=service.open(token,"bytes=10-19",false)) {
            assertEquals(0,reads.get());
            assertEquals(206,stream.response().statusCode());
            assertEquals(10,stream.response().body().readNBytes(10).length);
        }
        var request=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals("bytes=10-19",request.getValue().headers().firstValue("Range").orElseThrow());
        assertTrue(request.getValue().headers().firstValue("Cookie").isEmpty());
        assertTrue(request.getValue().headers().firstValue("Authorization").isEmpty());
    }
    @Test void trustedCdnRedirectPreservesRangeAndDoesNotForwardCredentials() throws Exception {
        prepare();
        var preview=service.prepare(7,1,false);
        String target="https://v5-dy-ov-experiment.zjcdn.com/video/test.mp4?signature=a%2Fb";
        HttpResponse<InputStream> redirect=response(302,Map.of("Location",List.of(target)),new ByteArrayInputStream(new byte[0]));
        HttpResponse<InputStream> video=response(206,Map.of("Content-Type",List.of("video/mp4")),new ByteArrayInputStream(new byte[10]));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(redirect,video);
        String token=preview.url().substring(preview.url().lastIndexOf('/')+1);
        try(var stream=service.open(token,"bytes=10-19",false)) {
            assertEquals(206,stream.response().statusCode());
        }
        var requests=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(2)).send(requests.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals(URI.create(target),requests.getAllValues().get(1).uri());
        for(var request:requests.getAllValues()) {
            assertEquals("bytes=10-19",request.headers().firstValue("Range").orElseThrow());
            assertTrue(request.headers().firstValue("Cookie").isEmpty());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
        }
    }
    @Test void redirectOutsideTheCdnAllowlistIsRejectedBeforeRequestingIt() throws Exception {
        prepare();
        var preview=service.prepare(7,1,false);
        InputStream redirectBody=mock(InputStream.class);
        HttpResponse<InputStream> redirect=response(302,
                Map.of("Location",List.of("https://zjcdn.com.evil.test/video.mp4")),redirectBody);
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(redirect);
        String token=preview.url().substring(preview.url().lastIndexOf('/')+1);
        assertThrows(BusinessException.class,() -> service.open(token,"bytes=0-10",false));
        verify(http,times(1)).send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        verify(redirectBody).close();
    }
    @Test void expiredTicketsAndUnsafeAddressesCannotBeUsed() throws Exception {
        prepare();
        var preview=service.prepare(7,1,false);
        String token=preview.url().substring(preview.url().lastIndexOf('/')+1);
        assertThrows(BusinessException.class,() -> service.open(token,"bytes=0-10,20-30",false));
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T03:00:00Z"));
        assertThrows(BusinessException.class,() -> service.open(token,"bytes=0-10",false));
        for(String url:List.of("http://v11-weba.douyinvod.com/video","https://douyinvod.com.evil.test/video","https://127.0.0.1/video","https://secret@v11-weba.douyinvod.com/video",
                "http://v3-dy-o.zjcdn.com/video","https://zjcdn.com.evil.test/video","https://evilzjcdn.com/video",
                "https://secret@v3-dy-o.zjcdn.com/video","https://v3-dy-o.zjcdn.com:8443/video"))
            assertThrows(BusinessException.class,() -> ReferencePlaybackService.mediaUri(url));
        verifyNoInteractions(http);
    }
    private HttpResponse<InputStream> response(int status,Map<String,List<String>> headers,InputStream body) {
        @SuppressWarnings("unchecked") HttpResponse<InputStream> response=mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.headers()).thenReturn(HttpHeaders.of(headers,(a,b) -> true));
        when(response.body()).thenReturn(body);
        return response;
    }
}
