package com.vimix.common.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelSecretVault;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretResolverTest {
    @TempDir Path directory;
    private SecretResolver resolver;
    private ModelConnectionMapper connections;
    private ModelSecretVault vault;
    private static final String TEST_ENV = "VIMIX_TEST_MODEL_LEGACY_SECRET";

    @BeforeEach void setup() throws Exception {
        Files.createDirectories(directory.resolve("secrets"));
        connections = mock(ModelConnectionMapper.class); vault = mock(ModelSecretVault.class);
        var props = new VimixProperties("local", directory.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        resolver = new SecretResolver(props, connections, vault);
    }

    @Test void hostOnlyKeyIsConfiguredAndAvailableForConnectionButTextRuntimeKeepsEnvironmentReference() throws Exception {
        Files.writeString(directory.resolve("secrets/host.env"), TEST_ENV + "='host-test-only-key'\n");
        when(connections.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "服务", "https://test.example/v1", TEST_ENV, null, null)));
        assertTrue(resolver.isLegacyKeyConfigured(TEST_ENV));
        assertEquals("host-test-only-key", resolver.resolveLegacyModelKey(TEST_ENV).orElseThrow());
        assertTrue(resolver.resolve(TEST_ENV).isEmpty());
        assertEquals("host-test-only-key", resolver.forModel(model()).apiKey());
        var text = resolver.forTextModel(model());
        assertEquals(TEST_ENV, text.apiKeyEnv()); assertNull(text.apiKey());
        verifyNoInteractions(vault);
    }

    @Test void backendFileWinsOverHostFileAndBlankBackendEntryAllowsHostKey() throws Exception {
        Files.writeString(directory.resolve("secrets/backend.env"), TEST_ENV + "=backend-test-only-key\n");
        Files.writeString(directory.resolve("secrets/host.env"), TEST_ENV + "=host-test-only-key\n");
        assertEquals("backend-test-only-key", resolver.resolveLegacyModelKey(TEST_ENV).orElseThrow());
        Files.writeString(directory.resolve("secrets/backend.env"), TEST_ENV + "=\n");
        assertEquals("host-test-only-key", resolver.resolveLegacyModelKey(TEST_ENV).orElseThrow());
    }

    @Test void processEnvironmentWinsOverBothFiles() throws Exception {
        String value = System.getenv("PATH");
        assertNotNull(value);
        Files.writeString(directory.resolve("secrets/backend.env"), "PATH=backend-test-value\n");
        Files.writeString(directory.resolve("secrets/host.env"), "PATH=host-test-value\n");
        assertEquals(value.strip(), resolver.resolveLegacyModelKey("PATH").orElseThrow());
    }

    @Test void absentNamesAndFilesNeverReportConfigured() {
        for (String name : new String[] { null, "", " ", TEST_ENV }) {
            assertFalse(resolver.isLegacyKeyConfigured(name));
            assertTrue(resolver.resolveLegacyModelKey(name).isEmpty());
        }
    }

    private static ModelRow model() {
        return new ModelRow(1, "test-model", "测试模型", "TEXT", "openai-completions", "服务", "https://test.example/v1", TEST_ENV,
                "model", false, null, 8000, 1000, "text", null, false, null, true, false, false, null, 7L);
    }
}
