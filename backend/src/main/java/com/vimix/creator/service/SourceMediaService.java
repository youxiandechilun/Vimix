package com.vimix.creator.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.service.SourceClient.SourceFailure;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 参考媒体（封面、头像、视频）经 sidecar 下载后存为 REFERENCE 技术缓存，不计入用户素材空间。 */
@Service
public class SourceMediaService {

    private static final Logger log = LoggerFactory.getLogger(SourceMediaService.class);
    private static final long MAX_REFERENCE_BYTES = 512L * 1024 * 1024;

    private final SourceClient client;
    private final StorageService storage;

    public SourceMediaService(SourceClient client, StorageService storage) {
        this.client = client;
        this.storage = storage;
    }

    /** 下载并校验实际文件类型；失败返回空，由调用方记录“不可用”而不伪装可播放。 */
    public Optional<ObjectRow> fetch(long userId, String url, MediaKind expected, SourceSession session) {
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(fetchRequired(userId, url, expected, session));
        } catch (SourceFailure | BusinessException ex) {
            log.info("参考媒体获取失败：{}", ex.getMessage());
            return Optional.empty();
        }
    }

    /** 分析必须取得真实媒体；保留数据源的连接、认证和下载失败原因供任务展示。 */
    public ObjectRow fetchRequired(long userId, String url, MediaKind expected, SourceSession session) {
        return fetchRequiredUrls(userId, url == null || url.isBlank() ? List.of() : List.of(url), expected, session);
    }

    /** 同一源媒体的备用地址作为一个下载请求，取得真实完整文件后才入库。 */
    public ObjectRow fetchRequiredUrls(long userId, List<String> urls, MediaKind expected, SourceSession session) {
        if (urls == null || urls.isEmpty()) {
            throw new SourceFailure("MEDIA_UNAVAILABLE", "作品未提供视频文件，可能为图集或当前不可见", false);
        }
        Path downloaded = null;
        try {
            downloaded = client.downloadUrls(urls, session);
            StorageService.Staged staged;
            try (InputStream in = Files.newInputStream(downloaded)) {
                staged = storage.stage(in, MAX_REFERENCE_BYTES);
            }
            if (staged.probe().kind() != expected) {
                storage.discard(staged.path());
                throw new SourceFailure("MEDIA_TYPE_INVALID", "数据源未返回所需的媒体文件，请重新获取后重试", false);
            }
            return storage.commit(userId, Scope.REFERENCE, staged);
        } catch (IOException ex) {
            throw new SourceFailure("MEDIA_READ_FAILED", "下载的视频文件无法读取，请重新获取后重试", true, ex);
        } finally {
            if (downloaded != null) {
                storage.discard(downloaded);
            }
        }
    }
}
