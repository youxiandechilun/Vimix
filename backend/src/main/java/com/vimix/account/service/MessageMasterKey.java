package com.vimix.account.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** 消息通道专用文件主密钥；仅服务账号可读写，与数据库密文分开保存。 */
final class MessageMasterKey {

    private static final Object JVM_LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Path directory;
    private final Path file;

    MessageMasterKey(Path dataPath) {
        directory = dataPath.resolve("secrets");
        file = directory.resolve("message-master.key");
    }

    byte[] load(boolean allowCreate) {
        synchronized (JVM_LOCK) {
            try {
                if (!allowCreate && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    throw unavailable();
                }
                Files.createDirectories(directory);
                if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(file)) {
                    throw unavailable();
                }
                Path lockPath = directory.resolve("message-master.lock");
                createPrivateFile(lockPath);
                try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                        FileLock ignored = channel.lock()) {
                    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                        if (!allowCreate) throw unavailable();
                        createKey();
                    }
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw unavailable();
                    restrict(file);
                    try (FileChannel input = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                        if (input.size() != 32) throw unavailable();
                        ByteBuffer bytes = ByteBuffer.allocate(32);
                        while (bytes.hasRemaining() && input.read(bytes) >= 0) { }
                        if (bytes.hasRemaining()) throw unavailable();
                        return bytes.array();
                    }
                }
            } catch (IOException | UnsupportedOperationException | SecurityException ex) {
                throw unavailable();
            }
        }
    }

    private void createKey() throws IOException {
        byte[] key = new byte[32];
        RANDOM.nextBytes(key);
        try (FileChannel channel = FileChannel.open(file,
                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), privateAttribute())) {
            ByteBuffer bytes = ByteBuffer.wrap(key);
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        } finally {
            java.util.Arrays.fill(key, (byte) 0);
        }
    }

    private void createPrivateFile(Path path) throws IOException {
        try {
            Files.createFile(path, privateAttribute());
        } catch (FileAlreadyExistsException ex) {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw unavailable();
            restrict(path);
        }
    }

    private FileAttribute<?> privateAttribute() throws IOException {
        if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
            return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        }
        if (Files.getFileAttributeView(directory, AclFileAttributeView.class) != null) {
            var owner = directory.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(System.getProperty("user.name"));
            List<AclEntry> acl = List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build());
            return new FileAttribute<List<AclEntry>>() {
                public String name() { return "acl:acl"; }
                public List<AclEntry> value() { return acl; }
            };
        }
        throw unavailable();
    }

    private void restrict(Path path) throws IOException {
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl == null) throw unavailable();
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE,
                "消息通道主密钥缺失、损坏或无法安全读取，请恢复安全备份并检查服务账号权限");
    }
}
