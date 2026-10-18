package com.vimix.agent.controller;

import com.vimix.agent.model.AgentModels.ToolReply;
import com.vimix.agent.model.AgentModels.UnitEvent;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentToolService;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 仅供本机 agent-host 调用（内部令牌＋单元令牌）；不对客户端开放。 */
@RestController
@RequestMapping("/internal/agent/units/{unitId}")
public class InternalAgentController {

    private final AgentUnitService units;
    private final AgentToolService tools;

    public InternalAgentController(AgentUnitService units, AgentToolService tools) {
        this.units = units;
        this.tools = tools;
    }

    @PostMapping("/tools/{tool}")
    public ApiResponse<ToolReply> tool(@PathVariable String unitId, @PathVariable String tool,
            @RequestHeader("X-Unit-Token") String token, @RequestBody JsonNode args) {
        AgentUnitRow unit = units.authenticate(unitId, token);
        return ApiResponse.ok(tools.handle(unit, tool, args));
    }

    @PostMapping("/events")
    public ApiResponse<Void> event(@PathVariable String unitId, @RequestHeader("X-Unit-Token") String token,
            @RequestBody UnitEvent event) {
        units.progress(units.authenticate(unitId, token), event.text());
        return ApiResponse.ok(null);
    }

    @PostMapping("/result")
    public ApiResponse<Void> result(@PathVariable String unitId, @RequestHeader("X-Unit-Token") String token,
            @RequestBody UnitResult result) {
        units.complete(units.authenticate(unitId, token), result);
        return ApiResponse.ok(null);
    }
}
