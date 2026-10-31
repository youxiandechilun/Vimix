package com.vimix.asset.service;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.ProbeResult;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 本机文件存储：按“所有者＋范围＋SHA256”去重，受控存储键，不接受用户路径。
 * 访问一律经业务授权后签发短期签名地址，地址不作为长期业务值。
 */
@Service
public class StorageService {

    private static final Logger log = LoggerFactory.getLogger(StorageService.class);

    /** 暂存的上传文件，尚未成为受控对象。 */
    public record Staged(Path path, String sha256, long sizeBytes, ProbeResult probe) {
    }

    private final StorageMapper mapper;
    private final MediaProbe probe;
    private final VimixProperties properties;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.SpeechTimingAdaptationMapper speechAdaptations;

    public StorageService(StorageMapper mapper, MediaProbe probe, VimixProperties properties, Clock clock) {
        this.mapper = mapper;
        this.probe = probe;
        this.properties = properties;
        this.clock = clock;
    }

    /** 将上传流写入暂存区，同时计算摘要与大小；超过 maxBytes 立即中止。 */
    public Staged stage(InputStream input, long maxBytes) {
        Path dir = properties.dataPath().resolve("temporary").resolve("incoming");
        Path target = dir.resolve(UUID.randomUUID() + ".part");
        try {
            Files.createDirectories(dir);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(target), digest)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = input.read(buffer)) > 0) {
                    size += n;
                    if (size > maxBytes) {
                        throw new BusinessException(ErrorCode.FILE_REJECTED, "文件超过当前允许的大小");
                    }
                    out.write(buffer, 0, n);
                }
            }
            return new Staged(target, HexFormat.of().formatHex(digest.digest()), size, probe.probe(target));
        } catch (BusinessException ex) {
            discard(target);
            throw ex;
        } catch (IOException | GeneralSecurityException ex) {
            discard(target);
            throw new BusinessException(ErrorCode.FILE_REJECTED, "文件读取失败，请重试");
        }
    }

    /** 由暂存文件建立受控对象；同一所有者同一内容复用已有对象。 */
    public ObjectRow commit(long ownerUserId, Scope scope, Staged staged) {
        return commit(ownerUserId,scope,staged,false);
    }

    /**
     * 与业务记录同事务提交。新文件使用独占路径，事务回滚只清本次文件；
     * 相同内容的既有对象仍复用，回滚不会删除别的任务正在使用的文件。
     */
    public ObjectRow commitTransactional(long ownerUserId,Scope scope,Staged staged) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("事务文件提交需要活动事务");
        return commit(ownerUserId,scope,staged,true);
    }

    private ObjectRow commit(long ownerUserId,Scope scope,Staged staged,boolean transactional) {
        Optional<ObjectRow> existing = mapper.findByHash(ownerUserId, scope.name(), staged.sha256());
        if (existing.isPresent()) {
            discard(staged.path());
            return existing.get();
        }
        String key = scope.name().toLowerCase() + "/" + ownerUserId + "/" + staged.sha256().substring(0, 2) + "/"
                + staged.sha256() + (transactional ? "-"+UUID.randomUUID() : "") + "." + staged.probe().extension();
        Path target = resolveKey(key);
        try {
            Files.createDirectories(target.getParent());
            Files.move(staged.path(), target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            discard(staged.path());
            throw new UncheckedIOException("文件持久化失败", ex);
        }
        ProbeResult p = staged.probe();
        ObjectRow row = new ObjectRow(0, ownerUserId, scope.name(), staged.sha256(), staged.sizeBytes(), p.mimeType(),
                key, p.width(), p.height(), p.durationMs(), null);
        try {
            GeneratedId id = new GeneratedId();
            if (mapper.insert(id, row, clock.instant()) != 1) {
                // 没有建立元数据且所有者已删除；此次移动的文件没有可复用的既有对象。
                discard(target);
                throw new BusinessException(ErrorCode.NOT_FOUND, "用户已不存在，文件未保存");
            }
            if (transactional) org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCompletion(int status) {
                            if (status==STATUS_ROLLED_BACK) discard(target);
                        }
                    });
            return mapper.find(id.value()).orElseThrow();
        } catch (DuplicateKeyException ex) {
            if (transactional) discard(target);
            return mapper.findByHash(ownerUserId, scope.name(), staged.sha256()).orElseThrow();
        } catch (RuntimeException ex) {
            if (transactional) discard(target);
            throw ex;
        }
    }

    /** 已有对象复制到另一范围（例如候选保存为最终作品），复制完成才返回。 */
    public ObjectRow copyTo(ObjectRow source, Scope scope) {
        Path dir = properties.dataPath().resolve("temporary").resolve("incoming");
        try {
            Files.createDirectories(dir);
            Path temp = dir.resolve(UUID.randomUUID() + ".part");
            Files.copy(path(source), temp, StandardCopyOption.REPLACE_EXISTING);
            ProbeResult p = new ProbeResult(source.mimeType(), extension(source), source.kind(), source.width(),
                    source.height(), source.durationMs());
            return commit(source.ownerUserId(), scope, new Staged(temp, source.sha256(), source.sizeBytes(), p));
        } catch (IOException ex) {
            throw new UncheckedIOException("文件复制失败", ex);
        }
    }

    public ObjectRow object(long id) {
        return mapper.find(id).orElseThrow(BusinessException::notFound);
    }

    public Path path(ObjectRow row) {
        return resolveKey(row.storageKey());
    }

    public boolean exists(ObjectRow row) {
        return Files.isRegularFile(path(row));
    }

    public long persistentBytes(long userId) {
        return mapper.persistentBytes(userId);
    }

    /** 无有效业务引用时才物理删除；删除失败保留元数据以便重试。 */
    public boolean deleteIfUnreferenced(long objectId) {
        // Reap at most 32 expired terminal associations for this object; active and saved speech stays pinned.
        var orphans=new java.util.HashSet<Long>();
        if(speechAdaptations!=null) for(var expired:speechAdaptations.expiredForObject(objectId,clock.instant()))
            if(speechAdaptations.deleteExpired(expired.stepId(),clock.instant())==1) {
                orphans.add(expired.sourceObjectId()); orphans.add(expired.derivedObjectId());
            }
        boolean removed=deleteUnreferencedObject(objectId);
        for(long orphan:orphans) if(orphan!=objectId) deleteUnreferencedObject(orphan);
        return removed;
    }

    private boolean deleteUnreferencedObject(long objectId) {
        Optional<ObjectRow> row = mapper.find(objectId);
        if (row.isEmpty() || mapper.referenceCount(objectId) > 0
                || speechAdaptations!=null && speechAdaptations.referenceCount(objectId)>0) {
            return false;
        }
        try {
            Files.deleteIfExists(path(row.get()));
        } catch (IOException ex) {
            log.warn("对象文件删除失败，稍后重试 object={}", objectId);
            return false;
        }
        mapper.delete(objectId);
        return true;
    }

    /** 签发短期访问地址；调用前必须已完成业务授权。 */
    /**
     * 过期时间向上取整到 30 分钟边界：同一窗口内多次签发得到相同地址，
     * 客户端轮询刷新列表时图片／视频不会因地址变化而重新加载、闪烁。
     */
    private long stableExpiry(Duration ttl) {
        long raw = clock.instant().plus(ttl).getEpochSecond();
        return (raw / SIGN_BUCKET_SECONDS + 1) * SIGN_BUCKET_SECONDS;
    }

    private static final long SIGN_BUCKET_SECONDS = 1800;

    public String signedUrl(long objectId, Duration ttl) {
        long exp = stableExpiry(ttl);
        return properties.publicBaseUrl() + "/api/v1/public/files/" + objectId + "?exp=" + exp + "&sig="
                + sign(objectId + ":" + exp);
    }

    public String signedUrl(Long objectId) {
        return objectId == null ? null : signedUrl(objectId, Duration.ofHours(2));
    }

    /** 视频某一时刻的预览帧地址（帧在首次访问时抽取并缓存，见 FrameService）。 */
    public String signedFrameUrl(long objectId, long atMs) {
        long exp = stableExpiry(Duration.ofHours(2));
        return properties.publicBaseUrl() + "/api/v1/public/frames/" + objectId + "/" + atMs + "?exp=" + exp + "&sig="
                + sign("frame:" + objectId + ":" + atMs + ":" + exp);
    }

    public boolean verifyFrame(long objectId, long atMs, long exp, String sig) {
        return exp > Instant.now(clock).getEpochSecond() && sig != null
                && MessageDigest.isEqual(sign("frame:" + objectId + ":" + atMs + ":" + exp).getBytes(StandardCharsets.UTF_8),
                        sig.getBytes(StandardCharsets.UTF_8));
    }

    public boolean verify(long objectId, long exp, String sig) {
        return exp > Instant.now(clock).getEpochSecond() && sig != null
                && MessageDigest.isEqual(sign(objectId + ":" + exp).getBytes(StandardCharsets.UTF_8),
                        sig.getBytes(StandardCharsets.UTF_8));
    }

    public void discard(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("暂存文件清理失败 {}", path.getFileName());
        }
    }

    /** persistent/ → data\persistent\objects；temporary/ → data\temporary\candidates；reference/ → data\temporary\reference。 */
    private Path resolveKey(String key) {
        int slash = key.indexOf('/');
        String scope = slash < 0 ? "" : key.substring(0, slash);
        Path data = properties.dataPath();
        Path root = switch (scope) {
            case "persistent" -> data.resolve("persistent").resolve("objects");
            case "temporary" -> data.resolve("temporary").resolve("candidates");
            case "reference" -> data.resolve("temporary").resolve("reference");
            default -> throw new IllegalStateException("非法存储键");
        };
        root = root.normalize();
        Path resolved = root.resolve(key.substring(slash + 1)).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalStateException("非法存储键");
        }
        return resolved;
    }

    private static String extension(ObjectRow row) {
        int dot = row.storageKey().lastIndexOf('.');
        return dot < 0 ? "bin" : row.storageKey().substring(dot + 1);
    }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.credentialKey().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
