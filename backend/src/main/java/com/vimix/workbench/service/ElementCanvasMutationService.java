package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.ProjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Agent 和客户端共享画布写入口；模型必须携带刚读取的版本。 */
@Service
public class ElementCanvasMutationService {
    public record Command(String expectedRevision, String elementId, String action, Long assetId, Long profileId, String text) {}
    private final ProjectMapper projects;
    private final ElementCanvasService canvas;

    public ElementCanvasMutationService(ProjectMapper projects, ElementCanvasService canvas) {
        this.projects = projects; this.canvas = canvas;
    }

    @Transactional
    public ElementCanvasService.CanvasView apply(long userId, long projectId, Command request) {
        projects.lock(projectId).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
        if (request.expectedRevision() == null || !request.expectedRevision().equals(canvas.revision(userId, projectId))) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "画布已更新，请重新读取当前画布后再修改");
        }
        if (request.elementId() == null || request.elementId().length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择明确的画布元素");
        }
        return canvas.bind(userId, projectId, request.elementId(),
                new ElementCanvasService.BindRequest(request.action(), request.assetId(), request.profileId(), request.text()));
    }
}
