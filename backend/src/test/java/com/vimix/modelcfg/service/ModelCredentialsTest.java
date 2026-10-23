package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelCredentialsTest {
    @TempDir Path directory;

    @Test
    void runtimeUsesTheLatestUrlAndKeyFromOneConnectionInsteadOfModelSnapshots() {
        var mapper = mock(ModelConnectionMapper.class);
        var vault = mock(ModelSecretVault.class);
        var props = new VimixProperties("local", directory.toString(), 24, 24, "internal", "download", "sandbox",
                "http://host", "http://source", "http://127.0.0.1:18080", null, 0);
        when(mapper.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "共享服务", "https://new.example/v1", null, "cipher", null)));
        when(vault.decrypt("7", "cipher")).thenReturn("new-key-value");
        var resolver = new SecretResolver(props, mapper, vault);
        var model = ModelConnectionServiceTest.model("vision-a", true, 64000);
        var credentials = resolver.forModel(model);
        assertEquals("https://new.example/v1", credentials.baseUrl());
        assertEquals("new-key-value", credentials.apiKey());
        assertFalse(credentials.toString().contains("new-key-value"));
        var text = resolver.forTextModel(model);
        assertEquals("https://new.example/v1", text.baseUrl());
        assertEquals("new-key-value", text.apiKey());
        assertNull(text.apiKeyEnv());
        assertFalse(text.toString().contains("new-key-value"));
    }

    @Test
    void migratedTextConnectionKeepsResolvingItsEnvironmentVariableOnTheHost() {
        var mapper = mock(ModelConnectionMapper.class);
        var vault = mock(ModelSecretVault.class);
        var props = new VimixProperties("local", directory.toString(), 24, 24, "internal", "download", "sandbox",
                "http://host", "http://source", "http://127.0.0.1:18080", null, 0);
        when(mapper.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "旧文字服务", "https://migrated.example/v1", "HOST_ONLY_KEY", null, null)));
        var credentials = new SecretResolver(props, mapper, vault).forTextModel(ModelConnectionServiceTest.model("text-a", false, 32000));
        assertEquals("https://migrated.example/v1", credentials.baseUrl());
        assertEquals("HOST_ONLY_KEY", credentials.apiKeyEnv());
        assertNull(credentials.apiKey());
        verifyNoInteractions(vault);
    }

    @Test
    void connectionStatusRecognizesHostOnlySecretsWithoutReturningThem() throws Exception {
        Files.createDirectories(directory.resolve("secrets"));
        Files.writeString(directory.resolve("secrets/host.env"), "HOST_ONLY_FIXTURE_KEY=private-host-fixture\n");
        var props = new VimixProperties("local", directory.toString(), 24, 24, "internal", "download", "sandbox",
                "http://host", "http://source", "http://127.0.0.1:18080", null, 0);
        var resolver = new SecretResolver(props);
        assertTrue(resolver.isLegacyKeyConfigured("HOST_ONLY_FIXTURE_KEY"));
        assertTrue(resolver.resolve("HOST_ONLY_FIXTURE_KEY").isEmpty());
        assertFalse(resolver.isLegacyKeyConfigured("UNCONFIGURED_FIXTURE_KEY"));
        assertFalse(resolver.isLegacyKeyConfigured(null));
    }
}
