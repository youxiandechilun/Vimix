package com.vimix.agent.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ImageDesignMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.service.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AgentCanvasToolTest {
    private final ProjectCanvasElementService elements = mock(ProjectCanvasElementService.class);
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentCreativeToolService tools = new AgentCreativeToolService(mock(CreativeReferenceService.class),
            mock(ElementCanvasMutationService.class), mock(ImageDesignService.class), mock(ImageDesignMapper.class),
            tasks, mock(ModelCatalogService.class), json, elements);

    @Test
    void organizesExistingPlanWithoutCreatingTaskOrClaimingGeneration() {
        var view = mock(ElementCanvasService.CanvasView.class);
        when(view.revision()).thenReturn("b".repeat(64));
        when(elements.save(eq(7L), eq(3L), any(), eq("AGENT"))).thenReturn(view);
        var reply = tools.handle(unit("CHAT"), "vimix_canvas_save", json.readTree("""
                {"expectedRevision":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","elements":[
                  {"type":"CHARACTER","name":"甲","description":"用户提供的人物","assetIds":[1,2],"shotNos":[1]},
                  {"type":"SCENE","name":"侧廊","description":"尚无参考图","assetIds":[],"shotNos":[2]}]}
                """));
        assertFalse(reply.isError());
        assertTrue(reply.content().getFirst().text().contains("尚未生成媒体"));
        var request = org.mockito.ArgumentCaptor.forClass(ProjectCanvasElementService.SaveRequest.class);
        verify(elements).save(eq(7L), eq(3L), request.capture(), eq("AGENT"));
        assertEquals(2, request.getValue().elements().size());
        assertTrue(request.getValue().elements().get(1).assetIds().isEmpty());
        verifyNoInteractions(tasks);
    }

    @Test
    void analysisUnitCannotWriteProjectEntities() {
        assertThrows(com.vimix.common.web.BusinessException.class,
                () -> tools.handle(unit("ANALYSIS"), "vimix_canvas_save", json.createObjectNode()));
        verifyNoInteractions(elements);
    }

    private AgentUnitRow unit(String purpose) {
        return new AgentUnitRow("u", 7, 300, 3L, purpose, "hash", "RUNNING", null, null, null, null, null,
                102L, "run", false, null, Instant.EPOCH, null);
    }
}
