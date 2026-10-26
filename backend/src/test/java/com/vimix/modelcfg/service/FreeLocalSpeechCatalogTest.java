package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class FreeLocalSpeechCatalogTest {
    private final ModelMapper mapper = mock(ModelMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC);
    private final ModelCatalogService catalog = new ModelCatalogService(mapper, mock(VimixProperties.class), clock);

    @Test void zeroPriceIsLimitedToRealLocalSpeechAndExactLoopbackHosts() {
        for (String url : List.of("http://localhost:18999/v1", "http://127.0.0.1/v1", "http://[::1]:18999/v1")) {
            assertTrue(ModelCatalogService.isFreeLocalSpeech(model("SPEECH", "openai-speech", url, false, null), 0L), url);
        }
        for (String url : List.of("https://localhost/v1", "https://remote.example/v1", "http://127.0.0.2/v1",
                "http://127.0.0.1.evil.test/v1", "http://user@127.0.0.1/v1", "http://localhost/v1?q=a",
                "http://localhost/v1#fragment", "http://localhost:0/v1", "http://localhost:65536/v1", "invalid")) {
            assertFalse(ModelCatalogService.isFreeLocalSpeech(model("SPEECH", "openai-speech", url, false, null), 0L), url);
        }
        assertFalse(ModelCatalogService.isFreeLocalSpeech(model("IMAGE", "openai-image", "http://127.0.0.1/v1", false, null), 0L));
        assertFalse(ModelCatalogService.isFreeLocalSpeech(model("TRANSCRIPTION", "openai-transcription", "http://127.0.0.1/v1", false, null), 0L));
        assertFalse(ModelCatalogService.isFreeLocalSpeech(model("SPEECH", "openai-speech", "http://127.0.0.1/v1", true, null), 0L));
        assertFalse(ModelCatalogService.isFreeLocalSpeech(model("SPEECH", "other", "http://127.0.0.1/v1", false, null), 0L));
    }

    @Test void optionsAndResolutionUseActualConnectionInsteadOfLocalLookingMirror() {
        var model = model("SPEECH", "openai-speech", "http://127.0.0.1/v1", false, 8L);
        when(mapper.find(7)).thenReturn(Optional.of(model));
        when(mapper.currentPrice(7, clock.instant())).thenReturn(Optional.of(price(9, 7, 0)));
        when(mapper.connectionBaseUrl(8)).thenReturn(Optional.of("https://paid.example/v1"));
        assertFalse(catalog.toOption(model).priceReady());
        assertThrows(BusinessException.class, () -> catalog.resolve(1, Kind.SPEECH, 7L));
        when(mapper.connectionBaseUrl(8)).thenReturn(Optional.of("http://127.0.0.1:18999/v1"));
        assertTrue(catalog.toOption(model).priceReady());
        assertEquals(0, catalog.resolve(1, Kind.SPEECH, 7L).price().unitPriceMicro());
        when(mapper.connectionBaseUrl(8)).thenReturn(Optional.empty());
        assertFalse(catalog.toOption(model).priceReady());
    }

    @Test void freeAuthorizationLocksActualConnectionBeforeModelAndRejectsStaleOrForeignPrice() {
        var model = model("SPEECH", "openai-speech", "https://stale.example/v1", false, 8L);
        var price = price(9, 7, 0);
        when(mapper.find(7)).thenReturn(Optional.of(model));
        when(mapper.lockConnectionBaseUrl(8)).thenReturn(Optional.of("http://localhost:18999/v1"));
        when(mapper.lock(7)).thenReturn(Optional.of(model));
        when(mapper.lockPrice(9)).thenReturn(Optional.of(price));
        when(mapper.currentPrice(7, clock.instant())).thenReturn(Optional.of(price));
        catalog.lockFreeLocalSpeechAuthorization(7, 9);
        var order = inOrder(mapper);
        order.verify(mapper).find(7); order.verify(mapper).lockConnectionBaseUrl(8);
        order.verify(mapper).lock(7); order.verify(mapper).lockPrice(9);
        when(mapper.currentPrice(7, clock.instant())).thenReturn(Optional.of(price(10, 7, 100)));
        assertThrows(BusinessException.class, () -> catalog.lockFreeLocalSpeechAuthorization(7, 9));
        when(mapper.lockPrice(9)).thenReturn(Optional.of(price(9, 99, 0)));
        assertThrows(BusinessException.class, () -> catalog.lockFreeLocalSpeechAuthorization(7, 9));
    }

    private ModelRow model(String kind, String protocol, String url, boolean dev, Long connection) {
        return new ModelRow(7, "local-speech", "本机配音", kind, protocol, "local", url, null, "local-tts",
                false, null, null, null, "text", null, false, null, true, false, dev, clock.instant(), connection);
    }
    private PriceRow price(long id, long modelId, long amount) {
        return new PriceRow(id, modelId, 1, null, null, null, null, amount, null, clock.instant(), true, clock.instant());
    }
}
