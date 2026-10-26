package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.mapper.*;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AdminFreeLocalSpeechTest {
    private final ModelMapper mapper = mock(ModelMapper.class);
    private final ModelConnectionMapper connectionMapper = mock(ModelConnectionMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC);
    private final AdminAuthService audit = mock(AdminAuthService.class);
    private final ModelConnectionService connections = new ModelConnectionService(connectionMapper, mock(ModelSecretVault.class),
            mock(SecretResolver.class), audit, clock, mock(AdminCatalogDeletionMapper.class));
    private final AdminModelService service = new AdminModelService(mapper, audit, clock, connections);
    private final AdminPrincipal admin = new AdminPrincipal(1, "管理员", Set.of("models"));

    @Test void localSpeechMaySaveZeroWhileRemoteAndOtherKindsCannot() {
        prepare("SPEECH", "openai-speech", "http://127.0.0.1:18999/v1");
        service.addPrice(admin, 7, free());
        verify(mapper).insertPrice(argThat(price -> price.modelConfigId() == 7 && price.unitPriceMicro() == 0), eq(1L), eq(clock.instant()));
        for (String kind : List.of("SPEECH", "IMAGE", "VIDEO", "TRANSCRIPTION")) {
            prepare(kind, kind.equals("SPEECH") ? "openai-speech" : "openai-image",
                    kind.equals("SPEECH") ? "https://paid.example/v1" : "http://127.0.0.1/v1");
            assertThrows(BusinessException.class, () -> service.addPrice(admin, 7, free()), kind);
        }
    }

    @Test void enableAndSaveCannotUseSpoofedMirrorToMakeRemoteZeroPriceReady() {
        var model = prepare("SPEECH", "openai-speech", "https://paid.example/v1");
        when(mapper.currentPrice(7, clock.instant())).thenReturn(Optional.of(new PriceRow(9, 7, 1, null, null, null, null,
                0L, null, clock.instant(), true, clock.instant())));
        assertThrows(BusinessException.class, () -> service.setEnabled(admin, 7, true, "启用"));
        assertThrows(BusinessException.class, () -> service.save(admin, model, "保存"));
        verify(mapper, never()).setEnabled(anyLong(), eq(true), any());
        verify(mapper, never()).update(any(), any());
    }

    private ModelRow prepare(String kind, String protocol, String actualUrl) {
        var model = new ModelRow(7, "local-speech", "本机配音", kind, protocol, "local", "http://127.0.0.1/v1", null,
                "local-tts", false, null, null, null, "text", null, false, null, false, false, false, clock.instant(), 8L);
        when(mapper.find(7)).thenReturn(Optional.of(model));
        when(mapper.lockForUpdate(7)).thenReturn(Optional.of(model));
        when(connectionMapper.share(8)).thenReturn(Optional.of(new ModelConnectionMapper.ConnectionRow(8, "实际服务", actualUrl,
                null, "fixture-cipher", clock.instant())));
        return model;
    }
    private AdminModelService.PriceInput free() {
        return new AdminModelService.PriceInput(null, null, null, null, null, BigDecimal.ZERO, "本机免费配音");
    }
}
