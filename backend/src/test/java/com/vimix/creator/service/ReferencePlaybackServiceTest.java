package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.model.SourceDtos.VideoItem;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CopyOnWriteArrayList;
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
        when(item.playUrls()).thenReturn(List.of("https://v11-weba.douyinvod.com/video/test.mp4"));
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
        when(item.playUrls()).thenReturn(List.of(upstream));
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

    @Test void initialConnectionTimeoutUsesOnlyTheSameVideoBackupBeforeReturningTheStream() throws Exception {
        prepare();
        var urls=List.of("https://v3.douyinvod.com/original", "https://v5.zjcdn.com/original");
        when(item.playUrls()).thenReturn(urls);
        var preview=service.prepare(7,1,false);
        var video=response(206,Map.of("Content-Type",List.of("video/mp4")),new ByteArrayInputStream(new byte[10]));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenThrow(new HttpConnectTimeoutException("must-not-be-exposed-signed-url"))
                .thenReturn(video);
        try(var stream=service.open(token(preview),"bytes=10-19",false)) {
            assertEquals(206,stream.response().statusCode());
        }
        var requests=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(2)).send(requests.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals(urls,requests.getAllValues().stream().map(request -> request.uri().toString()).toList());
        assertTrue(requests.getAllValues().stream().allMatch(request ->
                request.timeout().orElseThrow().compareTo(Duration.ofSeconds(8))<=0));
    }

    @Test void rateLimitStopsWithoutTryingTheBackupAndClosesTheRejectedResponse() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://v3.douyinvod.com/original", "https://v5.zjcdn.com/original"));
        var preview=service.prepare(7,1,false);
        var body=mock(InputStream.class);
        var rejected=response(429,Map.of(),body);
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(rejected);
        var error=assertThrows(BusinessException.class,() -> service.open(token(preview),null,false));
        assertEquals("视频请求过于频繁，请稍后重试",error.getMessage());
        verify(http,times(1)).send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        verify(body).close();
    }

    @Test void headAndUnsatisfiableRangeAreForwardedWithoutTryingAnotherAddress() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://v3.douyinvod.com/original", "https://v5.zjcdn.com/original"));
        var preview=service.prepare(7,1,false);
        var unsatisfiable=response(416,Map.of("Content-Type",List.of("text/plain")),new ByteArrayInputStream(new byte[0]));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(unsatisfiable);
        try(var stream=service.open(token(preview),"bytes=999-",true)) {
            assertEquals(416,stream.response().statusCode());
        }
        var requests=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(1)).send(requests.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals("HEAD",requests.getValue().method());
        assertEquals("bytes=999-",requests.getValue().headers().firstValue("Range").orElseThrow());
    }

    @Test void candidateLimitBoundsFailuresAndNeverExposesTheUpstreamAddress() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://v1.douyinvod.com/a", "https://v2.douyinvod.com/a",
                "https://v3.douyinvod.com/a", "https://v4.douyinvod.com/a"));
        var preview=service.prepare(7,1,false);
        var body=mock(InputStream.class);
        var rejected=response(403,Map.of(),body);
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(rejected);
        var error=assertThrows(BusinessException.class,() -> service.open(token(preview),null,false));
        assertFalse(error.getMessage().contains("douyinvod"));
        verify(http,times(3)).send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        verify(body,times(3)).close();
    }

    @Test void allUnsafeAddressesAreRejectedBeforeAnyNetworkRequest() {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://douyinvod.com.evil.test/a", "http://v3.douyinvod.com/a"));
        assertThrows(BusinessException.class,() -> service.prepare(7,1,false));
        verifyNoInteractions(http);
    }

    @Test void invalidPrimaryIsSkippedAndOnlyTheControlledBackupIsRequested() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://douyinvod.com.evil.test/a", "https://v5.zjcdn.com/a"));
        var preview=service.prepare(7,1,false);
        var video=response(200,Map.of("Content-Type",List.of("video/mp4")),new ByteArrayInputStream(new byte[0]));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(video);
        try(var stream=service.open(token(preview),null,false)) { assertEquals(200,stream.response().statusCode()); }
        var requests=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(1)).send(requests.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals("v5.zjcdn.com",requests.getValue().uri().getHost());
    }

    @Test void oldSingleAddressSourceResponseIsNormalizedOnceForAllMediaConsumers() throws Exception {
        prepare();
        String upstream="https://v5.zjcdn.com/original";
        var oldResponse=new VideoItem("original",null,null,null,null,null,null,null,null,null,null,upstream,0,null);
        assertEquals(List.of(upstream),oldResponse.playUrls());
        when(source.video("source-video",null)).thenReturn(oldResponse);
        var preview=service.prepare(7,1,false);
        var video=response(200,Map.of("Content-Type",List.of("video/mp4")),new ByteArrayInputStream(new byte[0]));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(video);
        try(var stream=service.open(token(preview),null,false)) { assertEquals(200,stream.response().statusCode()); }
        var requests=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(1)).send(requests.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals(URI.create(upstream),requests.getValue().uri());
    }

    @Test void responseBodyReadFailureAfterHandoffDoesNotReplayTheRequest() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://v3.douyinvod.com/a", "https://v5.zjcdn.com/a"));
        var preview=service.prepare(7,1,false);
        var body=new InputStream() {
            @Override public int read() throws IOException { throw new IOException("disconnected-after-handoff"); }
        };
        var video=response(200,Map.of("Content-Type",List.of("video/mp4")),body);
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(video);
        try(var stream=service.open(token(preview),null,false)) {
            assertThrows(IOException.class,() -> stream.response().body().read());
        }
        verify(http,times(1)).send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
    }

    @Test void cancelledRequestDoesNotSwitchToAnotherAddress() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://v3.douyinvod.com/a", "https://v5.zjcdn.com/a"));
        var preview=service.prepare(7,1,false);
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenThrow(new InterruptedException("cancelled"));
        try {
            assertThrows(IOException.class,() -> service.open(token(preview),null,false));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
        verify(http,times(1)).send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
    }

    @Test void httpFailureSwitchesToBackupOverRealHttpAndPreservesByteRange() throws Exception {
        prepare();
        when(item.playUrls()).thenReturn(List.of("https://v3.douyinvod.com/primary", "https://v5.zjcdn.com/backup"));
        var requests=new CopyOnWriteArrayList<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/primary",exchange -> {
            requests.add(exchange.getRequestMethod()+" "+exchange.getRequestURI().getPath()+" "+exchange.getRequestHeaders().getFirst("Range"));
            exchange.sendResponseHeaders(503,-1); exchange.close();
        });
        server.createContext("/backup",exchange -> {
            requests.add(exchange.getRequestMethod()+" "+exchange.getRequestURI().getPath()+" "+exchange.getRequestHeaders().getFirst("Range"));
            assertNull(exchange.getRequestHeaders().getFirst("Cookie"));
            exchange.getResponseHeaders().set("Content-Type","video/mp4");
            exchange.getResponseHeaders().set("Content-Range","bytes 10-19/100");
            exchange.sendResponseHeaders(206,10); exchange.getResponseBody().write(new byte[10]); exchange.close();
        });
        server.start();
        var realHttp=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
        // 仅测试传输边界映射到本机，生产仍按真实 HTTPS 域名和白名单建立请求。
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenAnswer(call -> {
                    HttpRequest request=call.getArgument(0);
                    var local=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+request.uri().getRawPath()))
                            .timeout(request.timeout().orElseThrow()).method(request.method(),HttpRequest.BodyPublishers.noBody());
                    request.headers().map().forEach((name,values) -> values.forEach(value -> local.header(name,value)));
                    return realHttp.send(local.build(),HttpResponse.BodyHandlers.ofInputStream());
                });
        try {
            var preview=service.prepare(7,1,false);
            try(var stream=service.open(token(preview),"bytes=10-19",false)) {
                assertEquals(206,stream.response().statusCode());
                assertEquals("bytes 10-19/100",stream.response().headers().firstValue("Content-Range").orElseThrow());
                assertEquals(10,stream.response().body().readAllBytes().length);
            }
            assertEquals(List.of("GET /primary bytes=10-19","GET /backup bytes=10-19"),requests);
        } finally { server.stop(0); realHttp.close(); }
    }

    @Test void invalidRedirectSkipsOnlyThatCandidateWithoutRequestingTheUntrustedTarget() throws Exception {
        prepare();
        var urls=List.of("https://v3.douyinvod.com/original", "https://v5.zjcdn.com/original");
        when(item.playUrls()).thenReturn(urls);
        var preview=service.prepare(7,1,false);
        var rejectedBody=mock(InputStream.class);
        var rejected=response(302,Map.of("Location",List.of("https://evil.test/signed")),rejectedBody);
        var video=response(200,Map.of("Content-Type",List.of("video/mp4")),new ByteArrayInputStream(new byte[0]));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(rejected,video);
        try(var stream=service.open(token(preview),null,false)) { assertEquals(200,stream.response().statusCode()); }
        var requests=ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(2)).send(requests.capture(),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
        assertEquals(urls,requests.getAllValues().stream().map(request -> request.uri().toString()).toList());
        verify(rejectedBody).close();
    }

    private static String token(ReferencePlaybackService.Playback playback) {
        return playback.url().substring(playback.url().lastIndexOf('/')+1);
    }
    private HttpResponse<InputStream> response(int status,Map<String,List<String>> headers,InputStream body) {
        @SuppressWarnings("unchecked") HttpResponse<InputStream> response=mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.headers()).thenReturn(HttpHeaders.of(headers,(a,b) -> true));
        when(response.body()).thenReturn(body);
        return response;
    }
}
