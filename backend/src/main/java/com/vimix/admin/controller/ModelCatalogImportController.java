package com.vimix.admin.controller;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import com.vimix.modelcfg.service.ModelCatalogDiscoveryService;
import com.vimix.modelcfg.service.ModelCatalogDiscoveryService.DiscoverInput;
import com.vimix.modelcfg.service.ModelCatalogHttpClient.DiscoveryResult;
import com.vimix.modelcfg.service.ModelCatalogImportService;
import com.vimix.modelcfg.service.ModelCatalogImportService.ImportInput;
import com.vimix.modelcfg.service.ModelCatalogImportService.ImportResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/models")
public class ModelCatalogImportController {
    private final ModelCatalogDiscoveryService discovery;
    private final ModelCatalogImportService imports;

    public ModelCatalogImportController(ModelCatalogDiscoveryService discovery, ModelCatalogImportService imports) {
        this.discovery = discovery; this.imports = imports;
    }

    @PostMapping("/discover")
    public ApiResponse<DiscoveryResult> discover(AdminPrincipal admin, @RequestBody DiscoverInput input) {
        return ApiResponse.ok(discovery.discover(admin, input));
    }

    @PostMapping("/import")
    public ApiResponse<ImportResult> importModels(AdminPrincipal admin, @RequestBody ImportInput input) {
        return ApiResponse.ok(imports.importModels(admin, input));
    }
}
