package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.*;
import com.vimix.credit.mapper.*;
import com.vimix.credit.model.CreditModels.*;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class FreeLocalSpeechBillingTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC);
    private final ModelMapper models = mock(ModelMapper.class);
    private final CreditMapper credits = mock(CreditMapper.class);
    private final BillingMapper rows = mock(BillingMapper.class);
    private final ModelCatalogService catalog = new ModelCatalogService(models, mock(VimixProperties.class), clock);
    private final BillingService billing = new BillingService(credits, rows, catalog, mock(SdkBillingMapper.class), clock);

    @Test void zeroAuthorizationRequiresSpeechShapeAndActualLocalModel() {
        for (var request : List.of(request("IMAGE", 1, 0), request("TRANSCRIPTION", 1, 0),
                request("SPEECH", 2, 0), request("SPEECH", 1, 1))) {
            assertThrows(BusinessException.class, () -> billing.authorize(request));
        }
        prepare("SPEECH", "https://paid.example/v1");
        assertThrows(BusinessException.class, () -> billing.authorize(request("SPEECH", 1, 0)));
        prepare("IMAGE", "http://127.0.0.1/v1");
        assertThrows(BusinessException.class, () -> billing.authorize(request("SPEECH", 1, 0)));
        verifyNoInteractions(credits);
        verify(rows, never()).insert(any(), any(), any());
    }

    @Test void zeroBalanceCanAuthorizeLocalSpeechWithoutAnyCreditMutationOrBatchRead() {
        prepare("SPEECH", "http://127.0.0.1:18999/v1");
        when(credits.lockAccount(1)).thenReturn(Optional.of(new AccountRow(1, 0, 0, 0, 0)));
        var stored = new AuthorizationRow(11, 1, "free-speech", "SPEECH", null, null, null, 7, 9, 0, 1, 0,
                "RESERVED", 0, 0, BigDecimal.ZERO, false, clock.instant());
        when(rows.insert(any(), any(), any())).thenAnswer(inv -> { ((GeneratedId)inv.getArgument(0)).setId(11L); return 1; });
        when(rows.find(11)).thenReturn(Optional.of(stored));
        assertEquals(stored, billing.authorize(request("SPEECH", 1, 0)));
        verify(credits).lockAccount(1); verifyNoMoreInteractions(credits);
        verify(rows, never()).insertAllocation(anyLong(), anyLong(), anyLong());
    }

    private void prepare(String kind, String actualUrl) {
        var model = new ModelRow(7, "local-tts", "配音", kind, "openai-speech", "local", "http://127.0.0.1/v1", null,
                "tts", false, null, null, null, "text", null, false, null, true, false, false, clock.instant(), 8L);
        var price = new PriceRow(9, 7, 1, null, null, null, null, 0L, null, clock.instant(), true, clock.instant());
        when(models.find(7)).thenReturn(Optional.of(model)); when(models.lock(7)).thenReturn(Optional.of(model));
        when(models.lockConnectionBaseUrl(8)).thenReturn(Optional.of(actualUrl));
        when(models.lockPrice(9)).thenReturn(Optional.of(price));
        when(models.currentPrice(7, clock.instant())).thenReturn(Optional.of(price));
    }
    private BillingService.AuthorizationRequest request(String purpose, int units, long unitPrice) {
        return new BillingService.AuthorizationRequest(1, "free-speech", purpose, null, null, null, 7, 9, 0, units, unitPrice, false);
    }
}
