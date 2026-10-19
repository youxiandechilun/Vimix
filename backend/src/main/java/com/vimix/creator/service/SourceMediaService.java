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
        Path downloaded = null;
        try {
            downloaded = client.download(url, session);
            StorageService.Staged staged;
            try (InputStream in = Files.newInputStream(downloaded)) {
                staged = storage.stage(in, MAX_REFERENCE_BYTES);
            }
            if (staged.probe().kind() != expected) {
                storage.discard(staged.path());
                return Optional.empty();
            }
            return Optional.of(storage.commit(userId, Scope.REFERENCE, staged));
        } catch (SourceFailure | IOException | BusinessException ex) {
            log.info("参考媒体获取失败：{}", ex.getMessage());
            return Optional.empty();
        } finally {
            if (downloaded != null) {
                storage.discard(downloaded);
            }
        }
    }
}
