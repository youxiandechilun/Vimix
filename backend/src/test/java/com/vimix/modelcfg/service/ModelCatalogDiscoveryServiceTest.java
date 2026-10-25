package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.service.ModelCatalogDiscoveryService.DiscoverInput;
import java.util.Optional;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelCatalogDiscoveryServiceTest {
    @TempDir Path directory;
    private final ModelConnectionMapper mapper = mock(ModelConnectionMapper.class);
    private final ModelSecretVault vault = mock(ModelSecretVault.class);
    private final SecretResolver secrets = mock(SecretResolver.class);
    private final ModelCatalogHttpClient http = mock(ModelCatalogHttpClient.class);
    private final ModelCatalogDiscoveryService service = new ModelCatalogDiscoveryService(mapper, vault, secrets, http);
    private final AdminPrincipal admin = new AdminPrincipal(1, "管理员", Set.of("models"));

    @Test void permissionAndInputValidationHappenBeforeAnyNetworkOrDatabaseAccess() {
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException.class,
                () -> service.discover(new AdminPrincipal(2, "用户", Set.of()), new DiscoverInput("https://api.example/v1", "secret", null, "openai-responses"))).code());
        for (var input : new DiscoverInput[] { new DiscoverInput("https://api.example/v1", "secret", null, "unknown"),
                new DiscoverInput("https://api.example/v1?token=secret", "secret", null, "openai-responses"),
                new DiscoverInput("https://api.example/v1", "secret\r\nheader", null, "openai-responses") }) {
            assertThrows(BusinessException.class, () -> service.discover(admin, input));
        }
        verifyNoInteractions(mapper, vault, secrets, http);
    }

    @Test void storedCredentialCannotBeSentToDifferentUrlEvenWithSameConnectionId() {
        when(mapper.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "服务", "https://trusted.example/v1", null, "cipher", null)));
        assertThrows(BusinessException.class, () -> service.discover(admin,
                new DiscoverInput("https://other.example/v1", "", 7L, "openai-responses")));
        verifyNoInteractions(vault, secrets, http);
    }

    @Test void blankKeyDecryptsOnlyMatchingConnectionAndDiscoveryDoesNotWriteIt() {
        when(mapper.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "服务", "https://trusted.example/v1", null, "cipher", null)));
        when(vault.decrypt("7", "cipher")).thenReturn("stored-secret");
        service.discover(admin, new DiscoverInput("https://trusted.example/v1/", "", 7L, "openai-completions"));
        verify(http).discover("https://trusted.example/v1", "stored-secret", "openai-completions");
        verify(mapper).find(7); verifyNoMoreInteractions(mapper);
    }

    @Test void suppliedKeyIsEphemeralAndInputToStringIsRedacted() {
        DiscoverInput input = new DiscoverInput("https://trusted.example/v1", "new-secret", null, "openai-transcription");
        service.discover(admin, input);
        assertFalse(input.toString().contains("new-secret"));
        verify(http).discover("https://trusted.example/v1", "new-secret", "openai-transcription");
        verifyNoInteractions(mapper, vault, secrets);
    }

    @Test void independentDirectoryProtocolsAreAcceptedWithoutChangingModelConfiguration() {
        for (String protocol : new String[] { "openai-models", "anthropic-models" }) {
            service.discover(admin, new DiscoverInput("https://relay.example/v1", "fixture-key", null, protocol));
            verify(http).discover("https://relay.example/v1", "fixture-key", protocol);
        }
        verifyNoInteractions(mapper, vault, secrets);
    }

    @Test void explicitYuanAiProtocolUsesSuppliedCredentialWithoutInferringFromModelName() {
        service.discover(admin, new DiscoverInput("https://yuanai.example/v1/", "fixture-key", null, "yuanai-video"));
        verify(http).discover("https://yuanai.example/v1", "fixture-key", "yuanai-video");
        verifyNoInteractions(mapper, vault, secrets);
    }

    @Test void hostOnlyLegacyKeyCanDiscoverWhenConnectionReportsConfigured() throws Exception {
        Files.createDirectories(directory.resolve("secrets"));
        Files.writeString(directory.resolve("secrets/host.env"), "VIMIX_TEST_DISCOVERY_KEY=host-discovery-test-key\n");
        var properties = new VimixProperties("local", directory.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        var realSecrets = new SecretResolver(properties);
        when(mapper.find(7)).thenReturn(Optional.of(new ConnectionRow(7, "服务", "https://trusted.example/v1", "VIMIX_TEST_DISCOVERY_KEY", null, null)));
        assertTrue(realSecrets.isLegacyKeyConfigured("VIMIX_TEST_DISCOVERY_KEY"));
        new ModelCatalogDiscoveryService(mapper, vault, realSecrets, http).discover(admin,
                new DiscoverInput("https://trusted.example/v1", "", 7L, "openai-completions"));
        verify(http).discover("https://trusted.example/v1", "host-discovery-test-key", "openai-completions");
        verifyNoInteractions(vault);
    }
}
