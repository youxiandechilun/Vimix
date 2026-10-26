package com.vimix.workbench.service;

import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper.ElementRow;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.service.PlanService.PlanDraft;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 画布实体的唯一写入口；模型整理只更新明确提交的实体，不清空用户遗漏的实体或替换设置。 */
@Service
public class ProjectCanvasElementService {
    public record ElementDraft(String id,String type,String name,String description,List<Long> assetIds,List<Integer> shotNos) { }
    public record SaveRequest(String expectedRevision,List<ElementDraft> elements) { }
    private final ProjectMapper projects;
    private final ProjectCanvasElementMapper mapper;
    private final ProjectCanvasElementStore store;
    private final ElementBindingMapper bindings;
    private final ElementCanvasService canvas;
    private final PlanService plans;
    private final AssetService assets;
    private final JsonMapper json;
    private final Clock clock;
    public ProjectCanvasElementService(ProjectMapper projects,ProjectCanvasElementMapper mapper,ProjectCanvasElementStore store,
            ElementBindingMapper bindings,ElementCanvasService canvas,PlanService plans,AssetService assets,JsonMapper json,Clock clock) {
        this.projects=projects;this.mapper=mapper;this.store=store;this.bindings=bindings;this.canvas=canvas;
        this.plans=plans;this.assets=assets;this.json=json;this.clock=clock;
    }

    @Transactional
    public ElementCanvasService.CanvasView save(long userId,long projectId,SaveRequest request,String author) {
        requireCurrent(userId,projectId,request);
        var latest=plans.latest(projectId);
        write(userId,projectId,request.elements(),latest==null?null:plans.detail(userId,latest.id()),author);
        return canvas.view(userId,projectId);
    }

    @Transactional
    public PlanDetail savePlanAndElements(long userId,long projectId,PlanDraft draft,String author,Long basedOnPlanId,
            boolean isDev,Long expectedLatestPlanId,SaveRequest request) {
        if(request==null) return plans.save(userId,projectId,draft,author,basedOnPlanId,isDev,expectedLatestPlanId);
        requireCurrent(userId,projectId,request);
        // 在计划写入前冻结允许引用的资料，不能借本次新计划把猜测的库内ID变成允许资料。
        Set<Long> allowed="USER".equals(author)?null:store.allowedAssets(userId,projectId);
        for(var element:request.elements()) validateAssets(userId,element,allowed);
        PlanDetail saved=plans.save(userId,projectId,draft,author,basedOnPlanId,isDev,expectedLatestPlanId);
        write(userId,projectId,request.elements(),saved,author);
        return saved;
    }

    private void requireCurrent(long userId,long projectId,SaveRequest request) {
        var project=projects.lock(projectId).filter(p -> p.userId()==userId).orElseThrow(BusinessException::notFound);
        if("REFERENCE".equals(project.mode())) throw bad("参考视频的元素来自分析报告，请使用元素替换操作");
        if(request==null || request.expectedRevision()==null || !request.expectedRevision().equals(canvas.revision(userId,projectId)))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"画布或已选素材已更新，请重新读取后再保存");
        if(request.elements()==null || request.elements().size()>100) throw bad("每次最多保存100个元素");
    }

    private void write(long userId,long projectId,List<ElementDraft> drafts,PlanDetail plan,String author) {
        if(!Set.of("USER","AGENT","MODEL").contains(author)) throw bad("元素来源无效");
        var existing=store.rows(projectId).stream().collect(Collectors.toMap(ElementRow::elementId,r -> r));
        Set<Long> allowed="USER".equals(author)?null:store.allowedAssets(userId,projectId);
        Set<Integer> shots=plan==null?Set.of():plan.shots().stream().map(s -> s.shotNo()).collect(Collectors.toSet());
        Set<String> seen=new HashSet<>(), seenNames=new HashSet<>();
        for(var draft:drafts) {
            if(draft==null || draft.type()==null || !ElementCanvasService.TYPES.contains(draft.type())) throw bad("请选择有效的元素类型");
            if(draft.name()==null || draft.name().isBlank() || draft.name().length()>100) throw bad("元素名称需填写1—100字");
            if(draft.description()!=null && draft.description().length()>2000) throw bad("元素描述最多2000字");
            validateAssets(userId,draft,allowed);
            if(draft.shotNos()==null || draft.shotNos().size()>120 || draft.shotNos().stream().anyMatch(n -> n==null || !shots.contains(n)))
                throw bad("镜头关联必须来自当前方案版本；没有方案时请留空");
            String id=draft.id()==null || draft.id().isBlank()?"CE"+UUID.randomUUID().toString().replace("-",""):draft.id();
            if(id.length()>64 || !id.matches("[A-Za-z0-9_-]+") || !seen.add(id)) throw bad("元素ID无效或重复");
            var old=existing.get(id); var legacy=ElementCanvasSourceService.legacyElement(id);
            String normalizedName=java.text.Normalizer.normalize(draft.name().strip(),java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            if(!seenNames.add(draft.type()+":"+normalizedName) || existing.values().stream().anyMatch(row -> !row.elementId().equals(id)
                    && row.elementType().equals(draft.type()) && java.text.Normalizer.normalize(row.name().strip(),java.text.Normalizer.Form.NFKC)
                    .toLowerCase(Locale.ROOT).equals(normalizedName))) throw bad("同类元素名称已存在，请更新已有稳定ID，不要重复新建");
            if(draft.id()!=null && !draft.id().isBlank() && old==null && legacy==null) throw bad("新元素请不填写ID；已有元素请使用画布返回的ID");
            String expectedType=old!=null?old.elementType():legacy!=null?legacy.type():null;
            if(expectedType!=null && !expectedType.equals(draft.type())) throw bad("已有元素的类型不能改变，请新建对应类型的元素");
            if(old==null && existing.size()+seen.stream().filter(key -> !existing.containsKey(key)).count()>100) throw bad("画布最多保存100个元素");
            mapper.upsert(new ElementRow(projectId,id,draft.type(),draft.name().strip(),draft.description()==null?"":draft.description().strip(),
                    json.writeValueAsString(draft.assetIds().stream().distinct().toList()),plan==null?null:plan.plan().id(),
                    json.writeValueAsString(draft.shotNos().stream().distinct().sorted().toList()),"USER".equals(author)?"USER":"MODEL",null,null),clock.instant());
            if("USER".equals(author)) bindings.delete(projectId,id);
        }
        projects.touch(projectId,clock.instant());
    }

    private void validateAssets(long userId,ElementDraft draft,Set<Long> allowed) {
        if(draft==null || draft.assetIds()==null || draft.assetIds().size()>20 || draft.assetIds().stream().anyMatch(id -> id==null || id<=0))
            throw bad("每个元素最多关联20份有效素材");
        if(draft.type()!=null && Set.of("VOICE","MUSIC","SFX").contains(draft.type()) && draft.assetIds().stream().distinct().count()>1)
            throw bad("每个声音元素请选择一份素材，多段声音请在声音编排中安排");
        for(Long id:draft.assetIds().stream().distinct().toList()) {
            if(allowed!=null && !allowed.contains(id)) throw bad("元素只能关联本项目已提供或方案已引用的素材");
            var asset=assets.get(userId,id);
            Set<String> types=switch(draft.type()==null?"":draft.type()) {
                case "CHARACTER","PRODUCT","SCENE" -> Set.of("IMAGE");
                case "VOICE" -> Set.of("AUDIO","TEXT");
                case "MUSIC","SFX" -> Set.of("AUDIO");
                case "PLOT" -> Set.of("TEXT");
                default -> Set.of();
            };
            if(!types.contains(asset.assetType())) throw bad("素材类型与当前元素不匹配");
        }
    }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
