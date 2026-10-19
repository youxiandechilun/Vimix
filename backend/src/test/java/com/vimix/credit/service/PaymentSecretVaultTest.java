package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaymentSecretVaultTest {
    @TempDir Path directory;

    @Test
    void encryptsWithRandomIvAndRestrictsMasterKeyToOwner() throws Exception {
        PaymentSecretVault vault = vault();
        String first = vault.encrypt("ONLINE", "merchant-test-key", false);
        String second = vault.encrypt("ONLINE", "merchant-test-key", true);
        assertNotEquals(first, second);
        assertFalse(first.contains("merchant-test-key"));
        assertEquals("merchant-test-key", vault.decrypt("ONLINE", first));
        assertEquals("merchant-test-key", vault().decrypt("ONLINE", second), "重启后仍使用文件主密钥");
        Path key = keyFile();
        assertEquals(32, Files.size(key));
        var posix = Files.getFileAttributeView(key, PosixFileAttributeView.class);
        if (posix != null) assertEquals(PosixFilePermissions.fromString("rw-------"), posix.readAttributes().permissions());
        else {
            var acl = Files.getFileAttributeView(key, AclFileAttributeView.class);
            assertNotNull(acl);
            assertEquals(1, acl.getAcl().size());
            assertEquals(AclEntryType.ALLOW, acl.getAcl().getFirst().type());
            assertEquals(acl.getOwner(), acl.getAcl().getFirst().principal());
        }
    }

    @Test
    void rejectsTamperingAndAnotherChannelsCiphertext() {
        PaymentSecretVault vault = vault();
        String encoded = vault.encrypt("ONLINE", "merchant-test-key", false);
        assertThrows(BusinessException.class, () -> vault.decrypt("OTHER", encoded));
        assertThrows(BusinessException.class, () -> vault.decrypt("ONLINE", encoded.substring(0, encoded.length() - 4) + "AAAA"));
        assertThrows(BusinessException.class, () -> vault.decrypt("ONLINE", "p1:bad"));
    }

    @Test
    void lostMasterKeyIsNeverRegeneratedWhenSecretsAlreadyExist() throws Exception {
        PaymentSecretVault vault = vault();
        String encrypted = vault.encrypt("ONLINE", "merchant-test-key", false);
        Files.delete(keyFile());
        assertThrows(BusinessException.class, () -> vault.decrypt("ONLINE", encrypted));
        assertThrows(BusinessException.class, () -> vault.encrypt("ONLINE", "new-test-key", true));
        assertFalse(Files.exists(keyFile()));
    }

    @Test
    void malformedMasterKeyIsNotReplaced() throws Exception {
        PaymentSecretVault vault = vault();
        vault.encrypt("ONLINE", "merchant-test-key", false);
        Files.writeString(keyFile(), "damaged");
        assertThrows(BusinessException.class, () -> vault.encrypt("ONLINE", "new-test-key", false));
        assertEquals("damaged", Files.readString(keyFile()));
    }

    @Test
    void concurrentFirstWritesShareOneCompleteMasterKey() throws Exception {
        try (var executor = Executors.newFixedThreadPool(6)) {
            var writes = new ArrayList<Callable<String>>();
            for (int i = 0; i < 12; i++) writes.add(() -> vault().encrypt("ONLINE", "merchant-test-key", false));
            for (var result : executor.invokeAll(writes)) {
                assertEquals("merchant-test-key", vault().decrypt("ONLINE", result.get()));
            }
        }
    }

    private Path keyFile() { return directory.resolve("secrets/payment-master.key"); }

    private PaymentSecretVault vault() {
        return new PaymentSecretVault(new VimixProperties("local", directory.toString(), 24, 24, "internal", "unrelated",
                "sandbox", "http://h", "http://s", "http://127.0.0.1:18080", null, 0));
    }
}
