package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.workbench.service.CreationStudioExportService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects/{id}/studio/export")
public class CreationStudioExportController {
    private final CreationStudioExportService exports;
    public CreationStudioExportController(CreationStudioExportService exports){this.exports=exports;}
    @GetMapping
    public void download(CurrentUser user,@PathVariable long id,HttpServletResponse response) throws IOException {
        try(var archive=exports.prepare(user.userId(),id)) {
            response.setContentType("application/zip");response.setHeader("Cache-Control","no-store");
            response.setHeader("Content-Disposition","attachment; filename=\""+archive.filename()+"\"");
            response.setContentLengthLong(archive.sizeBytes());archive.writeTo(response.getOutputStream());
        }
    }
}
