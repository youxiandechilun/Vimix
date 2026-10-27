package com.vimix.asset.service;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.model.AssetRows.AssetReference;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 永久素材：上传前预占数量与空间，服务端按文件头识别真实类型并校验时长；上传与移库不扣积分。
 * 素材永久不过期，会员到期或超容量只限制新增，不自动删除。
 */
@Service
public class AssetService {

    public record UploadSource(String fileName, long declaredBytes, InputStream stream) {
    }

    private final AssetMapper mapper;
    private final StorageService storage;
    private final CapacityService capacity;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public AssetService(AssetMapper mapper, StorageService storage, CapacityService capacity,
            TransactionTemplate transactions, Clock clock) {
        this.mapper = mapper;
        this.storage = storage;
        this.capacity = capacity;
        this.transactions = transactions;
        this.clock = clock;
    }

    public PageResult<AssetListRow> list(long userId, AssetType type, String keyword, int page, int pageSize) {
        int size = PageResult.clampSize(pageSize);
        String t = type == null ? null : type.name();
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        return new PageResult<>(mapper.list(userId, t, kw, size, PageResult.offset(page, size)),
                mapper.count(userId, t, kw), Math.max(page, 1), size);
    }

    public AssetRow get(long userId, long id) {
        return mapper.find(userId, id).orElseThrow(BusinessException::notFound);
    }

    public java.util.Optional<AssetRow> findFromWork(long userId, long workId) {
        return mapper.findFromWork(userId, workId);
    }

    public List<AssetListRow> byIds(long userId, List<Long> ids) {
        return ids.isEmpty() ? List.of() : mapper.listByIds(userId, ids);
    }

    public List<AssetReference> references(long userId, long id) {
        get(userId, id);
        return mapper.references(userId, id);
    }

    /** 上传媒体素材：type 为客户端预期类型，最终以文件头识别结果为准且必须一致。 */
    public AssetRow upload(long userId, AssetType expected, UploadSource source, String name) {
        if (expected == AssetType.TEXT) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文本素材请直接填写内容");
        }
        String fileName = source.fileName() == null ? "未命名" : source.fileName();
        long uploadId = transactions.execute(status -> {
            capacity.requireAssetSlot(userId, expected, source.declaredBytes(), null, true);
            GeneratedId key = new GeneratedId();
            if (mapper.insertUpload(key, userId, expected.name(), truncate(fileName, 200), source.declaredBytes(),
                    clock.instant()) != 1) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "用户已不存在，无法开始上传");
            }
            return key.value();
        });
        StorageService.Staged staged = null;
        try {
            staged = storage.stage(source.stream(), capacity.maxBytes(userId, expected));
            MediaKind kind = staged.probe().kind();
            if (kind.name().equals(expected.name()) == false) {
                throw new BusinessException(ErrorCode.FILE_REJECTED, "文件实际类型与所选类型不符或格式不受支持");
            }
            StorageService.Staged checked = staged;
            AssetRow created = transactions.execute(status -> {
                mapper.finishUpload(uploadId, "VERIFYING", null, null, clock.instant());
                capacity.requireAssetSlot(userId, expected, checked.sizeBytes(), checked.probe().durationMs(), true);
                ObjectRow object = storage.commit(userId, Scope.PERSISTENT, checked);
                GeneratedId key = new GeneratedId();
                Instant now = clock.instant();
                mapper.insert(key, new AssetRow(0, userId, expected.name(), displayName(name, fileName), null,
                        object.id(), null, "UPLOAD", null, now, now), now);
                return get(userId, key.value());
            });
            mapper.finishUpload(uploadId, "DONE", created.id(), null, clock.instant());
            return created;
        } catch (BusinessException ex) {
            if (staged != null) {
                storage.discard(staged.path());
            }
            mapper.finishUpload(uploadId, "FAILED", null, ex.code().name(), clock.instant());
            throw ex;
        } finally {
            try {
                source.stream().close();
            } catch (IOException ignored) {
                // 上传流由容器回收
            }
        }
    }

    public AssetRow createText(long userId, String name, String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文本内容不能为空");
        }
        if (content.length() > 200_000) {
            throw new BusinessException(ErrorCode.FILE_REJECTED, "文本过长");
        }
        return transactions.execute(status -> {
            capacity.requireAssetSlot(userId, AssetType.TEXT, content.length(), null, false);
            GeneratedId key = new GeneratedId();
            Instant now = clock.instant();
            mapper.insert(key, new AssetRow(0, userId, "TEXT", displayName(name, "文本素材"), null, null, content,
                    "UPLOAD", null, now, now), now);
            return get(userId, key.value());
        });
    }

    /** 由最终作品移入；容量（含移入）先核验，失败时由调用方保持作品原状态。必须在调用方事务内。 */
    public AssetRow createFromWork(long userId, AssetType type, String name, ObjectRow object, String text, long workId) {
        long size = object == null ? (text == null ? 0 : text.length()) : object.sizeBytes();
        // 作品文件已是本人永久对象并已计入空间：不重复计字节，但当前已超空间时同样限制移入
        capacity.requireAssetSlot(userId, type, size, object == null ? null : object.durationMs(), false);
        capacity.requireStorageWithinLimit(userId);
        GeneratedId key = new GeneratedId();
        Instant now = clock.instant();
        mapper.insert(key, new AssetRow(0, userId, type.name(), displayName(name, "作品"), "由作品库添加",
                object == null ? null : object.id(), text, "WORK_MOVE", workId, now, now), now);
        return get(userId, key.value());
    }

    public AssetRow update(long userId, long id, String name, String description, String text) {
        AssetRow asset = get(userId, id);
        if (text != null && !"TEXT".equals(asset.assetType())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "只有文本素材可修改内容");
        }
        mapper.update(userId, id, displayName(name, asset.name()), truncate(description, 500), text, clock.instant());
        return get(userId, id);
    }

    /** 主动删除：调用方已向用户展示 references 影响；物理文件仅在无其他有效引用时删除。 */
    public void delete(long userId, long id) {
        AssetRow asset = get(userId, id);
        transactions.executeWithoutResult(status -> mapper.delete(userId, id));
        if (asset.objectId() != null) {
            storage.deleteIfUnreferenced(asset.objectId());
        }
    }

    @Scheduled(fixedDelay = 600_000L, initialDelay = 120_000L)
    public void abandonStaleUploads() {
        Instant now = clock.instant();
        mapper.abandonStaleUploads(now.minus(Duration.ofHours(2)), now);
    }

    private static String displayName(String name, String fallback) {
        String value = name == null || name.isBlank() ? fallback : name.trim();
        return truncate(value, 120);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
