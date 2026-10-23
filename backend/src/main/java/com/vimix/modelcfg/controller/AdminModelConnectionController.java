package com.vimix.modelcfg.controller;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import com.vimix.modelcfg.service.ModelConnectionService;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionView;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/model-connections")
public class AdminModelConnectionController {
    private final ModelConnectionService connections;
    public AdminModelConnectionController(ModelConnectionService connections) { this.connections = connections; }

    @GetMapping
    public ApiResponse<List<ConnectionView>> list(AdminPrincipal admin) { return ApiResponse.ok(connections.list(admin)); }

    @PostMapping
    public ApiResponse<ConnectionView> save(AdminPrincipal admin, @RequestBody ConnectionInput input) {
        return ApiResponse.ok(connections.save(admin, input));
    }

    public record DeleteRequest(String reason) { }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(AdminPrincipal admin, @PathVariable long id, @RequestBody DeleteRequest input) {
        connections.delete(admin, id, input.reason());
        return ApiResponse.ok(null);
    }
}
