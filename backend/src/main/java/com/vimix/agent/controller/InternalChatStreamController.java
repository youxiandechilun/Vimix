package com.vimix.agent.controller;

import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.ChatStreamModels.UnitChatSnapshot;
import com.vimix.workbench.service.ChatStreamService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 内部宿主认证与单元认证同时通过后才接收临时预览，不记录或持久化正文。 */
@RestController
public class InternalChatStreamController {
    private final AgentUnitService units;
    private final ChatStreamService streams;

    public InternalChatStreamController(AgentUnitService units, ChatStreamService streams) {
        this.units = units; this.streams = streams;
    }

    @PostMapping("/internal/agent/units/{unitId}/chat-stream")
    public ApiResponse<Void> snapshot(@PathVariable String unitId, @RequestHeader("X-Unit-Token") String token,
            @RequestBody UnitChatSnapshot update) {
        streams.snapshot(units.authenticate(unitId, token), update);
        return ApiResponse.ok(null);
    }
}
