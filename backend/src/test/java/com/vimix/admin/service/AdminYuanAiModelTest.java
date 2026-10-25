package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelConnectionService;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 管理端只登记已声明的中转协议能力，不根据 Grok 名称推断。 */
class AdminYuanAiModelTest {
    private final ModelMapper mapper = mock(ModelMapper.class);
    private final ModelConnectionService connections = mock(ModelConnectionService.class);
    private final AdminModelService service = new AdminModelService(mapper, mock(AdminAuthService.class), Clock.systemUTC(), connections);
    private final AdminPrincipal admin = new AdminPrincipal(1, "管理员", Set.of("models"));

    @Test void savesExplicitYuanAiModelAndKeepsSelectedAlias() {
        ModelRow model = model("yuanai-video", "VIDEO", "text,image", 6, false);
        when(connections.bind(model)).thenReturn(model);
        when(mapper.lockForUpdate(7)).thenReturn(Optional.of(model));
        when(mapper.find(7)).thenReturn(Optional.of(model));
        when(mapper.prices(7)).thenReturn(List.of());
        assertEquals("grok-imagine-video-1.5-6s", service.save(admin, model, "配置中转模型").model().modelId());
        verify(mapper).update(eq(model), any());
    }

    @Test void rejectsUnverifiedInputCancelAndDurationBeforeWritingModel() {
        for (ModelRow model : List.of(model("yuanai-video", "VIDEO", "video", 6, false),
                model("yuanai-video", "VIDEO", "text,audio", 6, false),
                model("yuanai-video", "VIDEO", "text,image", 15, false),
                model("yuanai-video", "VIDEO", "text,image", 6, true),
                model("yuanai-video", "VIDEO", "text,image", 0, false),
                model("yuanai-video", "VIDEO", "", 6, false))) {
            when(connections.bind(model)).thenReturn(model);
            assertThrows(BusinessException.class, () -> service.save(admin, model, "无效能力"));
        }
        verifyNoInteractions(mapper);
    }

    @Test void protocolIsRestrictedToVideoAndOtherProtocolsDoNotInheritItsLimit() {
        ModelRow invalid = model("yuanai-video", "IMAGE", "text,image", 6, false);
        when(connections.bind(invalid)).thenReturn(invalid);
        assertThrows(BusinessException.class, () -> service.save(admin, invalid, "类型错误"));
        ModelRow existing = model("openai-video", "VIDEO", "text,image", 15, false);
        when(connections.bind(existing)).thenReturn(existing);
        when(mapper.lockForUpdate(7)).thenReturn(Optional.of(existing));
        when(mapper.find(7)).thenReturn(Optional.of(existing));
        when(mapper.prices(7)).thenReturn(List.of());
        assertEquals("openai-video", service.save(admin, existing, "独立协议").model().protocol());
    }

    private static ModelRow model(String protocol, String kind, String inputs, Integer maxSeconds, boolean cancel) {
        return new ModelRow(7, "yuanai-example", "YuanAI 视频", kind, protocol, "YuanAI", "https://yuanai.example/v1",
                "TEST_KEY", "grok-imagine-video-1.5-6s", false, null, null, null, inputs, maxSeconds,
                cancel, null, false, false, false, null, null);
    }
}
