package com.vimix.creator.service;

import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 预览按需转发字节范围，不等待完整下载；分析仍使用已校验的本地媒体文件。 */
@Service
public class ReferencePlaybackService {
    public record Playback(String url, boolean local, Instant expiresAt) {}
    record Key(long userId, long videoId) {}
    record Ticket(String token, Key key, URI upstream, Instant createdAt, Instant expiresAt) {}
    public record Stream(HttpResponse<InputStream> response) implements AutoCloseable {
        @Override public void close() throws IOException { response.body().close(); }
    }

    private static final Duration RESOLVE_TTL = Duration.ofMinutes(10);
    private static final Duration TICKET_TTL = Duration.ofHours(2);
    private static final int MAX_TICKETS = 256;
    private final Map<Key, Ticket> resolved = new ConcurrentHashMap<>();
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final ReferenceService references;
    private final SourceClient source;
    private final SourceConnectionService connections;
    private final StorageService storage;
    private final VimixProperties properties;
    private final Clock clock;
    private final HttpClient http;

    @Autowired
    public ReferencePlaybackService(ReferenceService references, SourceClient source, SourceConnectionService connections,
            StorageService storage, VimixProperties properties, Clock clock) {
        this(references, source, connections, storage, properties, clock,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).proxy(HttpClient.Builder.NO_PROXY).build());
    }
    ReferencePlaybackService(ReferenceService references, SourceClient source, SourceConnectionService connections,
            StorageService storage, VimixProperties properties, Clock clock, HttpClient http) {
        this.references=references; this.source=source; this.connections=connections; this.storage=storage;
        this.properties=properties; this.clock=clock; this.http=http;
    }

    public Playback prepare(long userId, long videoId, boolean refresh) {
        var row=references.get(userId, videoId);
        if (row.mediaObjectId()!=null && "FETCHED".equals(row.mediaStatus()))
            return new Playback(storage.signedUrl(row.mediaObjectId()), true, null);
        clean();
        Key key=new Key(userId,videoId);
        Ticket ticket=resolved.compute(key,(k,existing) -> {
            Instant now=clock.instant();
            if (!refresh && existing!=null && existing.createdAt().plus(RESOLVE_TTL).isAfter(now)
                    && existing.expiresAt().isAfter(now.plusSeconds(30)) && tickets.containsKey(existing.token())) return existing;
            var session=connections.session(userId).orElse(null);
            com.vimix.creator.model.SourceDtos.VideoItem item;
            try { item=source.video(row.sourceVideoId(),session); }
            catch (SourceClient.SourceFailure ex) { throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,ex.getMessage()); }
            if (item.playUrl()==null) throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"这条作品暂未提供可播放的视频，可打开原视频查看");
            URI uri=mediaUri(item.playUrl());
            Ticket created=new Ticket(UUID.randomUUID().toString().replace("-",""),k,uri,now,now.plus(TICKET_TTL));
            tickets.put(created.token(),created);
            return created;
        });
        return new Playback(properties.publicBaseUrl()+"/api/v1/public/reference-playback/"+ticket.token(),false,ticket.expiresAt());
    }

    public Stream open(String token,String range,boolean head) throws IOException {
        Ticket ticket=tickets.get(token);
        if (ticket==null || !ticket.expiresAt().isAfter(clock.instant())) throw BusinessException.notFound();
        if (range!=null && !range.matches("bytes=(?:[0-9]+-[0-9]*|-[0-9]+)"))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"视频字节范围无效");
        URI uri=ticket.upstream();
        for(int redirect=0;redirect<5;redirect++) {
            HttpRequest.Builder request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("Referer","https://www.douyin.com/").header("Accept-Encoding","identity");
            if(range!=null) request.header("Range",range);
            if(head) request.method("HEAD",HttpRequest.BodyPublishers.noBody()); else request.GET();
            HttpResponse<InputStream> response;
            try { response=http.send(request.build(),HttpResponse.BodyHandlers.ofInputStream()); }
            catch(InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException("预览请求已取消"); }
            if(java.util.Set.of(301,302,303,307,308).contains(response.statusCode())) {
                try(var body=response.body()) {
                    String location=response.headers().firstValue("Location").orElseThrow(() -> new IOException("预览地址暂不可用"));
                    uri=mediaUri(uri.resolve(location).toString());
                }
                continue;
            }
            if(response.statusCode()!=200 && response.statusCode()!=206 && response.statusCode()!=416) {
                response.body().close();
                throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"视频预览地址暂不可用，请重试");
            }
            String mime=response.headers().firstValue("Content-Type").orElse("video/mp4").toLowerCase(java.util.Locale.ROOT);
            if(response.statusCode()!=416 && !mime.startsWith("video/") && !mime.startsWith("application/octet-stream")) {
                response.body().close();
                throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"上游暂未返回视频内容，请重试");
            }
            return new Stream(response);
        }
        throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"视频预览地址重定向过多，请重试");
    }

    static URI mediaUri(String value) {
        try {
            URI uri=URI.create(value); String host=uri.getHost();
            if(!"https".equalsIgnoreCase(uri.getScheme()) || host==null || uri.getUserInfo()!=null || (uri.getPort()!=-1 && uri.getPort()!=443))
                throw new IllegalArgumentException();
            host=host.toLowerCase(java.util.Locale.ROOT);
            // 抖音数据源也会返回 zjcdn.com 视频分发地址；初始地址和每次重定向均使用同一白名单。
            for(String domain:java.util.List.of("douyinvod.com","douyin.com","snssdk.com","amemv.com","ixigua.com","bytecdn.cn","bytecdn.com","zjcdn.com"))
                if(host.equals(domain) || host.endsWith("."+domain)) return uri;
        } catch(IllegalArgumentException ignored) {}
        throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"视频预览地址无效");
    }
    private void clean() {
        Instant now=clock.instant();
        tickets.values().removeIf(t -> !t.expiresAt().isAfter(now));
        if(tickets.size()>=MAX_TICKETS) tickets.values().stream().sorted(Comparator.comparing(Ticket::createdAt))
                .limit(tickets.size()-MAX_TICKETS+1L).forEach(t -> tickets.remove(t.token(),t));
        resolved.values().removeIf(t -> !tickets.containsKey(t.token()));
    }
}
