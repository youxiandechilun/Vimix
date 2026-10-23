package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.controller.ModelController.PreferenceRequest;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ModelPreferenceServiceTest {
    private final ModelMapper mapper = mock(ModelMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-24T00:00:00Z"), ZoneOffset.UTC);
    private final ModelCatalogService catalog = new ModelCatalogService(mapper, mock(VimixProperties.class), clock);
    private final ModelPreferenceService service = new ModelPreferenceService(mapper, catalog, clock);

    @Test void noPreferenceDoesNotChooseOldAdminDefaultOrFirstEnabledModel() {
        when(mapper.list("TEXT", true)).thenReturn(List.of(model(7, "TEXT", true), model(8, "TEXT", true)));
        var result = service.preference(1, Kind.TEXT);
        assertEquals("UNSELECTED", result.status());
        assertNull(result.effective());
        assertNull(result.selectedModelId());
        assertEquals(2, result.options().size());
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.TEXT, null));
        verify(mapper, never()).find(anyLong());
    }

    @Test void unavailablePreferenceRetainsSelectionWithoutFallback() {
        when(mapper.preferences(1)).thenReturn(List.of(new PreferenceRow(1, "IMAGE", 99L, null)));
        when(mapper.list("IMAGE", true)).thenReturn(List.of(model(7, "IMAGE", true)));
        var result = service.preference(1, Kind.IMAGE);
        assertEquals("UNAVAILABLE", result.status());
        assertEquals(99L, result.selectedModelId());
        assertNull(result.effective());
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.IMAGE, null));
    }

    @Test void localWhisperRequiresAnExplicitPreferenceRow() {
        assertEquals("UNSELECTED", service.preference(1, Kind.TRANSCRIPTION).status());
        when(mapper.preferences(1)).thenReturn(List.of(new PreferenceRow(1, "TRANSCRIPTION", null, null)));
        var result = service.preference(1, Kind.TRANSCRIPTION);
        assertEquals("LOCAL", result.status());
        assertNull(result.effective());
    }

    @Test void missingSelectionIsNotInterpretedAsExplicitLocalChoice() {
        var json = JsonMapper.builder().build();
        assertThrows(RuntimeException.class, () -> json.readValue("{}", PreferenceRequest.class));
        assertNull(json.readValue("{\"modelId\":null}", PreferenceRequest.class).modelId());
    }

    @Test void localSelectionIsPersistedAndOtherClearedKindsDeletePreference() {
        service.update(1, Kind.TRANSCRIPTION, null, null);
        verify(mapper).upsertPreference(1, "TRANSCRIPTION", null, null, clock.instant());
        service.update(1, Kind.IMAGE, null, null);
        verify(mapper).deletePreference(1, "IMAGE");
    }

    @Test void selectionOnlyAppliesToItsUserAndKind() {
        when(mapper.preferences(1)).thenReturn(List.of(new PreferenceRow(1, "IMAGE", 7L, null)));
        when(mapper.find(7)).thenReturn(Optional.of(model(7, "TEXT", true)));
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.IMAGE, null));
        assertThrows(BusinessException.class, () -> catalog.resolve(2, Kind.TEXT, null));
        assertThrows(BusinessException.class, () -> service.update(1, Kind.IMAGE, 7L, null));
    }

    @Test void explicitAndRememberedSelectionsStillRequirePrice() {
        when(mapper.preferences(1)).thenReturn(List.of(new PreferenceRow(1, "TEXT", 7L, "high")));
        when(mapper.find(7)).thenReturn(Optional.of(model(7, "TEXT", true)));
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.TEXT, null));
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.TEXT, 7L));
        when(mapper.currentPrice(7, clock.instant())).thenReturn(Optional.of(price()));
        assertEquals("PREFERENCE", catalog.resolve(1, Kind.TEXT, null).source());
        assertEquals("EXPLICIT", catalog.resolve(1, Kind.TEXT, 7L).source());
        when(mapper.find(7)).thenReturn(Optional.of(model(7, "TEXT", false)));
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.TEXT, null));
    }

    @Test void adminDefaultIsAbsentFromJsonAndCannotBeReintroducedByInput() {
        var json = JsonMapper.builder().build();
        String serialized = json.writeValueAsString(model(7, "TEXT", true));
        assertFalse(serialized.contains("isDefault"));
        assertEquals(Boolean.FALSE, json.readValue(serialized, ModelRow.class).isDefault());
        ModelRow input = json.readValue(serialized.replace("{", "{\"isDefault\":true,"), ModelRow.class);
        assertEquals(Boolean.FALSE, input.isDefault());
        assertEquals(Boolean.FALSE, json.readValue(serialized.replace("{", "{\"isDefault\":null,"), ModelRow.class).isDefault());
        assertEquals(7, input.id());
        assertFalse(json.writeValueAsString(catalog.toOption(input)).contains("isDefault"));
    }

    private ModelRow model(long id, String kind, boolean enabled) {
        return new ModelRow(id, "model-" + id, "模型 " + id, kind, "openai-completions", "test", "https://example.invalid/v1",
                "KEY", "model", false, "high", 64000, 4096, "text", null, false, null, enabled, true, false, clock.instant(), null);
    }
    private PriceRow price() {
        return new PriceRow(9, 7, 1, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null,
                "test", clock.instant(), true, clock.instant());
    }
}
