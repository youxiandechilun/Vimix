package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.ElementCanvasService;
import com.vimix.workbench.service.ElementCanvasService.BindRequest;
import com.vimix.workbench.service.ElementCanvasService.CanvasView;
import com.vimix.workbench.service.ProjectCanvasElementService;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 元素画布：查看拆解元素、逐个设置替换。只保存选择，不调用模型、不扣积分。 */
@RestController
@RequestMapping("/api/v1")
public class ElementCanvasController {

    private final ElementCanvasService canvas;
    private final ProjectCanvasElementService elements;

    public ElementCanvasController(ElementCanvasService canvas,ProjectCanvasElementService elements) {
        this.canvas = canvas;
        this.elements=elements;
    }

    @PostMapping("/references/{id}/canvas")
    public ApiResponse<Map<String, Long>> open(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(Map.of("projectId", canvas.open(user.userId(), id)));
    }

    @GetMapping("/projects/{id}/canvas")
    public ApiResponse<CanvasView> view(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(canvas.view(user.userId(), id));
    }

    @PutMapping("/projects/{id}/canvas/elements/{elementId}")
    public ApiResponse<CanvasView> bind(CurrentUser user, @PathVariable long id, @PathVariable String elementId,
            @RequestBody BindRequest request) {
        return ApiResponse.ok(canvas.bind(user.userId(), id, elementId, request));
    }

    @PutMapping("/projects/{id}/canvas/elements")
    public ApiResponse<CanvasView> saveElements(CurrentUser user,@PathVariable long id,
            @RequestBody ProjectCanvasElementService.SaveRequest request) {
        return ApiResponse.ok(elements.save(user.userId(),id,request,"USER"));
    }

    @DeleteMapping("/projects/{id}/canvas/elements/{elementId}")
    public ApiResponse<CanvasView> reset(CurrentUser user, @PathVariable long id, @PathVariable String elementId) {
        return ApiResponse.ok(canvas.bind(user.userId(), id, elementId, new BindRequest("KEEP", null, null, null)));
    }
}
