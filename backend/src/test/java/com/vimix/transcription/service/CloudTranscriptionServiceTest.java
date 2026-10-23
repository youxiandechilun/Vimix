package com.vimix.transcription.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.transcription.mapper.TranscriptionMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CloudTranscriptionServiceTest {
    private final ModelCatalogService catalog = mock(ModelCatalogService.class);
    private final TranscriptionMapper mapper = mock(TranscriptionMapper.class);
    private final TranscriptionLedger ledger = mock(TranscriptionLedger.class);
    private final SecretResolver secrets = mock(SecretResolver.class);
    private final AudioPreparationService audio = mock(AudioPreparationService.class);
    private final OpenAiTranscriptionClient client = mock(OpenAiTranscriptionClient.class);
    private final CloudTranscriptionService cloud = new CloudTranscriptionService(catalog, mapper, ledger, secrets,
            audio, client, JsonMapper.builder().build());

    @Test void unselectedTranscriptionDoesNotChooseLocalOrSend() {
        when(catalog.preferences(1)).thenReturn(Map.of());
        assertThrows(BusinessException.class, () -> cloud.quote(1));
        verify(catalog, never()).resolve(anyLong(), any(), any());
        verifyNoInteractions(ledger, client, audio, secrets);
    }

    @Test void explicitlySelectedLocalDoesNotResolveCloudOrSend() {
        when(catalog.preferences(1)).thenReturn(Map.of("TRANSCRIPTION", new PreferenceRow(1, "TRANSCRIPTION", null, null)));
        assertNull(cloud.quote(1));
        verify(catalog, never()).resolve(anyLong(), any(), any());
        verifyNoInteractions(ledger, client, audio, secrets);
    }

    @Test void invalidExplicitPreferenceDoesNotSilentlyFallBackToLocal() {
        when(catalog.preferences(1)).thenReturn(Map.of("TRANSCRIPTION", new PreferenceRow(1, "TRANSCRIPTION", 99L, null)));
        when(catalog.resolve(1, Kind.TRANSCRIPTION, null)).thenThrow(BusinessException.notFound());
        assertThrows(BusinessException.class, () -> cloud.quote(1));
        verifyNoInteractions(ledger, client, audio, secrets);
    }

    @Test void changedPriceIsRejectedBeforeAudioOrAuthorization() {
        var first = resolved(99, Instant.parse("2026-10-24T00:00:00Z"));
        when(catalog.preferences(1)).thenReturn(Map.of("TRANSCRIPTION", new PreferenceRow(1, "TRANSCRIPTION", 99L, null)));
        when(catalog.resolve(1, Kind.TRANSCRIPTION, null)).thenReturn(first);
        var quote = cloud.quote(1);
        when(catalog.resolve(1, Kind.TRANSCRIPTION, 99L)).thenReturn(resolved(100, first.model().updatedAt()));
        assertThrows(BusinessException.class, () -> cloud.transcribe(1, 2, Path.of("unused"), 1000L, quote));
        verifyNoInteractions(ledger, client, audio, secrets);
    }

    @Test void changedModelConfigurationIsRejectedBeforeAudioOrAuthorization() {
        var first = resolved(99, Instant.parse("2026-10-24T00:00:00Z"));
        when(catalog.preferences(1)).thenReturn(Map.of("TRANSCRIPTION", new PreferenceRow(1, "TRANSCRIPTION", 99L, null)));
        when(catalog.resolve(1, Kind.TRANSCRIPTION, null)).thenReturn(first);
        var quote = cloud.quote(1);
        when(catalog.resolve(1, Kind.TRANSCRIPTION, 99L)).thenReturn(resolved(99, Instant.parse("2026-10-24T00:00:01Z")));
        assertThrows(BusinessException.class, () -> cloud.transcribe(1, 2, Path.of("unused"), 1000L, quote));
        verifyNoInteractions(ledger, client, audio, secrets);
    }

    @Test void unknownOrExcessiveDurationDoesNotAuthorizeOrSend() {
        var selected = resolved(99, Instant.parse("2026-10-24T00:00:00Z"));
        when(catalog.preferences(1)).thenReturn(Map.of("TRANSCRIPTION", new PreferenceRow(1, "TRANSCRIPTION", 99L, null)));
        when(catalog.resolve(1, Kind.TRANSCRIPTION, null)).thenReturn(selected);
        when(catalog.resolve(1, Kind.TRANSCRIPTION, 99L)).thenReturn(selected);
        var quote = cloud.quote(1);
        assertEquals(600, quote.maxDurationSeconds());
        assertFalse(cloud.transcribe(1, 2, Path.of("unused"), null, quote).available());
        assertFalse(cloud.transcribe(1, 2, Path.of("unused"), 600001L, quote).available());
        verifyNoInteractions(ledger, client, audio, secrets);
    }

    private static Resolved resolved(long priceId, Instant updatedAt) {
        var model = new ModelRow(99, "asr", "转写", "TRANSCRIPTION", "openai-transcription", "test",
                "https://example.invalid/v1", "ASR_TEST_KEY", "speech", false, null, null, null, "audio", null,
                false, null, true, true, false, updatedAt, null);
        var price = new PriceRow(priceId, 99, 1, null, null, null, null, 100L, "test", updatedAt, true, updatedAt);
        return new Resolved(model, price, "PREFERENCE");
    }
}
