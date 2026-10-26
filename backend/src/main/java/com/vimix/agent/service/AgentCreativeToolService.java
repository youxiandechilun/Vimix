package com.vimix.agent.service;

import com.vimix.agent.model.AgentModels.ToolPart;
import com.vimix.agent.model.AgentModels.ToolReply;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ImageDesignMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.ImageDesignModels.Draft;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.service.CreativeReferenceService;
import com.vimix.workbench.service.ElementCanvasMutationService;
import com.vimix.workbench.service.ImageDesignService;
import com.vimix.workbench.service.ProjectCanvasElementService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 看图、设计和画布修改均绑定当前工作单元的项目，不能传入其他项目ID。 */
@Service
public class AgentCreativeToolService {
    public record InspectRequest(List<Long> assetIds) {}
    private final CreativeReferenceService references;
    private final ElementCanvasMutationService canvas;
    private final ImageDesignService designs;
    private final ImageDesignMapper inspections;
    private final TaskMapper tasks;
    private final ModelCatalogService catalog;
    private final JsonMapper json;
    private final ProjectCanvasElementService elements;

    public AgentCreativeToolService(CreativeReferenceService references, ElementCanvasMutationService canvas,
            ImageDesignService designs, ImageDesignMapper inspections, TaskMapper tasks, ModelCatalogService catalog, JsonMapper json,
            ProjectCanvasElementService elements) {
        this.references = references; this.canvas = canvas; this.designs = designs; this.inspections = inspections;
        this.tasks = tasks; this.catalog = catalog; this.json = json;
        this.elements = elements;
    }

    public ToolReply handle(AgentUnitRow unit, String tool, JsonNode args) {
        if (!"CHAT".equals(unit.purpose())) throw new BusinessException(ErrorCode.BAD_REQUEST, "创作工具只能用于当前项目聊天");
        if (unit.projectId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "当前单元没有关联创作项目");
        return switch (tool) {
            case "vimix_asset_inspect" -> inspect(unit, json.treeToValue(args, InspectRequest.class));
            case "vimix_canvas_bind" -> {
                var view = canvas.apply(unit.userId(), unit.projectId(), json.treeToValue(args, ElementCanvasMutationService.Command.class));
                yield ToolReply.ok("画布设置已保存，当前 revision=" + view.revision() + "。关联方案如需变化，请继续保存方案新版本；尚未生成媒体。");
            }
            case "vimix_canvas_save" -> {
                var view = elements.save(unit.userId(), unit.projectId(),
                        json.treeToValue(args, ProjectCanvasElementService.SaveRequest.class), "AGENT");
                yield ToolReply.ok("人物、场景与素材已保存到画布，当前 revision=" + view.revision()
                        + "。已有方案与生成任务保持原版本，尚未生成媒体。请重新读取项目以获取各元素稳定ID。");
            }
            case "vimix_image_design_save" -> {
                var task = tasks.find(unit.taskId()).orElseThrow(BusinessException::notFound);
                var saved = designs.saveFromAgent(unit.userId(), unit.projectId(), unit.unitId(), json.treeToValue(args, Draft.class),
                        task.isDev(), task.planVersionId());
                tasks.unitSaved(unit.unitId(), saved.planVersionId(), null, null);
                yield ToolReply.ok("已保存独立图片设计，designId=" + saved.id() + "，planVersionId=" + saved.planVersionId()
                        + "。等待用户检查设计并确认图片报价，尚未开始生成图片或视频。");
            }
            default -> ToolReply.error("未注册的创作工具");
        };
    }

    private ToolReply inspect(AgentUnitRow unit, InspectRequest request) {
        if (request.assetIds() == null || request.assetIds().isEmpty() || request.assetIds().size() > 6
                || request.assetIds().stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择 1—6 张当前项目参考图");
        }
        var task = tasks.find(unit.taskId()).orElseThrow(BusinessException::notFound);
        boolean vision = task.modelConfigId() != null && catalog.model(task.modelConfigId()).acceptsImages();
        List<ToolPart> parts = new ArrayList<>();
        for (long assetId : request.assetIds().stream().distinct().toList()) {
            var asset = references.selectedAsset(unit.userId(), unit.projectId(), assetId);
            var image = references.image(unit.userId(), asset.objectId(), "ASSET:" + assetId + " " + asset.name(), vision);
            parts.add(ToolPart.text(image.name()));
            parts.add(ToolPart.image(image.mimeType(), image.base64()));
        }
        request.assetIds().stream().distinct().forEach(assetId -> inspections.inspected(unit.unitId(), assetId));
        parts.add(ToolPart.text("仅报告图片中可见的主体、形状、材质外观、颜色、构图和可辨识文字；模糊文字列入uncertainties。"
                + "不能从图片推断成分、功效、认证、价格或销量。用户需要海报/宣传图时，用vimix_image_design_save保存可编辑设计，等待费用确认。"));
        return new ToolReply(parts, false);
    }
}
