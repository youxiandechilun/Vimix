package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.ProbeResult;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Copies only verified local bytes; the import caller owns the transaction and business closure. */
@Component
public class ProjectImportMediaCopier {
    private final StorageService storage;
    private final VimixProperties properties;
    public ProjectImportMediaCopier(StorageService storage,VimixProperties properties) {
        this.storage=storage;this.properties=properties;
    }

    public ObjectRow copy(long sourceUserId,long targetUserId,long objectId,Scope targetScope) {
        if(!TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("项目媒体导入需要活动事务");
        if(sourceUserId<=0||targetUserId<=0||targetScope==null)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"项目媒体导入的账号或存储范围无效");
        var source=storage.object(objectId);
        if(source.ownerUserId()!=sourceUserId)throw BusinessException.notFound();
        if(!storage.exists(source))throw new BusinessException(ErrorCode.NOT_FOUND,"项目原媒体文件已不可用，未复制");
        if(source.sizeBytes()<=0||source.sha256()==null||!source.sha256().matches("[a-f0-9]{64}")
                ||source.kind()==com.vimix.asset.model.StorageRows.MediaKind.UNKNOWN)
            throw new BusinessException(ErrorCode.FILE_REJECTED,"项目原媒体元数据无效，未复制");
        Path incoming=properties.dataPath().resolve("temporary/incoming");Path staged=null;
        try {
            var path=storage.path(source);
            String name=path.getFileName().toString();int dot=name.lastIndexOf('.');
            String extension=dot<0?"":name.substring(dot+1).toLowerCase(Locale.ROOT);
            if(!extension.matches("[a-z0-9]{1,12}"))
                throw new BusinessException(ErrorCode.FILE_REJECTED,"项目原媒体扩展名无效，未复制");
            Files.createDirectories(incoming);
            staged=Files.createTempFile(incoming,"project-import-",".part");
            Files.copy(path,staged,StandardCopyOption.REPLACE_EXISTING);
            verify(staged,source);
            var probe=new ProbeResult(source.mimeType(),extension,source.kind(),source.width(),source.height(),source.durationMs());
            var copied=storage.commitTransactional(targetUserId,targetScope,
                    new StorageService.Staged(staged,source.sha256(),source.sizeBytes(),probe));
            if(copied.ownerUserId()!=targetUserId||!targetScope.name().equals(copied.scope())
                    ||!source.sha256().equals(copied.sha256())||source.sizeBytes()!=copied.sizeBytes()
                    ||!source.mimeType().equals(copied.mimeType())||!storage.exists(copied))
                throw new BusinessException(ErrorCode.FILE_REJECTED,"目标媒体副本不可用，导入已停止");
            // A deduplicated target must still have the promised bytes, not only matching database metadata.
            verify(storage.path(copied),source);
            return copied;
        } catch(IOException error) {
            throw new BusinessException(ErrorCode.FILE_REJECTED,"项目媒体复制失败，原文件保留");
        } finally {
            if(staged!=null)try{Files.deleteIfExists(staged);}catch(IOException ignored){ }
        }
    }

    private static void verify(Path path,ObjectRow source)throws IOException {
        if(Files.size(path)!=source.sizeBytes())throw invalid();
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            try(var input=new DigestInputStream(Files.newInputStream(path),digest)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
            }
            if(!source.sha256().equals(HexFormat.of().formatHex(digest.digest())))throw invalid();
        } catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static BusinessException invalid(){return new BusinessException(ErrorCode.FILE_REJECTED,"项目媒体内容与原始哈希或大小不符，导入已停止");}
}
