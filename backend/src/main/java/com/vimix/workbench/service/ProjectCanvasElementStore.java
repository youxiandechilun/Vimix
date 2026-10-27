package com.vimix.workbench.service;

import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper.ElementRow;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.service.ElementCanvasService.ElementAsset;
import com.vimix.workbench.service.ElementCanvasService.SelectedMaterial;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 从已保存识别结果读取元素；素材清单不按文件名推断人物、场景或人物数量。 */
@Service
public class ProjectCanvasElementStore {
    public record Entry(VideoElement element, List<ElementAsset> assets, String origin, Long planVersionId, List<Long> shotIds) { }
    private final ProjectCanvasElementMapper mapper;
    private final ProjectMapper projects;
    private final ElementBindingMapper bindings;
    private final AssetService assets;
    private final ProfileService profiles;
    private final StorageService storage;
    private final PlanService plans;
    private final JsonMapper json;

    public ProjectCanvasElementStore(ProjectCanvasElementMapper mapper, ProjectMapper projects, ElementBindingMapper bindings,
            AssetService assets, ProfileService profiles, StorageService storage, PlanService plans, JsonMapper json) {
        this.mapper=mapper; this.projects=projects; this.bindings=bindings; this.assets=assets; this.profiles=profiles;
        this.storage=storage; this.plans=plans; this.json=json;
    }

    public List<ElementRow> rows(long projectId) { return mapper.list(projectId); }

    public List<Entry> entries(long userId, long projectId, Long currentPlanId) {
        var shots = currentPlanId == null ? Map.<Integer,Long>of() : plans.detail(userId,currentPlanId).shots().stream()
                .collect(Collectors.toMap(s -> s.shotNo(), s -> s.id()));
        return rows(projectId).stream().map(row -> {
            List<Integer> nos = Objects.equals(currentPlanId,row.planVersionId()) ? integers(row.shotNosJson()) : List.of();
            nos = nos.stream().filter(shots::containsKey).toList();
            return new Entry(new VideoElement(row.elementId(),row.elementType(),row.name(),row.description(),nos,null,null,null),
                    ids(row.assetIdsJson()).stream().map(id -> asset(userId,id)).toList(),row.author(),row.planVersionId(),
                    nos.stream().map(shots::get).toList());
        }).toList();
    }

    public List<SelectedMaterial> materials(long userId,long projectId,Long planId,List<Entry> entries) {
        Set<Long> classified = entries.stream().flatMap(e -> e.assets().stream()).map(ElementAsset::id).collect(Collectors.toSet());
        for (var binding : bindings.list(projectId)) {
            if (binding.assetId()!=null) classified.add(binding.assetId());
            if (binding.profileId()!=null) classified.addAll(profileAssets(userId,binding.profileId()));
        }
        Map<String,SelectedMaterial> materials = new LinkedHashMap<>();
        for (var selected : projects.selections(projectId)) {
            if ("ASSET".equals(selected.itemType())) addAsset(materials,userId,selected.itemId(),classified);
            if ("PROFILE".equals(selected.itemType())) {
                try {
                    var profile=profiles.get(userId,selected.itemId());
                    var ids=profile.items().stream().map(item -> item.assetId()).toList();
                    String preview=ids.stream().map(id -> asset(userId,id).previewUrl()).filter(Objects::nonNull).findFirst().orElse(null);
                    materials.put("PROFILE:"+selected.itemId(),new SelectedMaterial("PROFILE",selected.itemId(),profile.profile().name(),
                            profile.profile().profileType(),preview,ids,!ids.isEmpty() && classified.containsAll(ids)));
                } catch (BusinessException ex) { if(ex.code()!=ErrorCode.NOT_FOUND) throw ex; }
            }
        }
        if(planId!=null) {
            var detail=plans.detail(userId,planId);
            detail.shots().stream().flatMap(shot -> java.util.stream.Stream.concat(
                    java.util.stream.Stream.ofNullable(detail.firstFrameAssets().get(shot.id())),
                    detail.shotAssets().getOrDefault(shot.id(),List.of()).stream())).distinct()
                    .forEach(id -> addAsset(materials,userId,id,classified));
        }
        return List.copyOf(materials.values());
    }

    public Set<Long> allowedAssets(long userId,long projectId) {
        Set<Long> allowed=new HashSet<>(mapper.referencedAssets(projectId));
        for(var selected:projects.selections(projectId)) {
            if("ASSET".equals(selected.itemType())) allowed.add(selected.itemId());
            if("PROFILE".equals(selected.itemType())) allowed.addAll(profileAssets(userId,selected.itemId()));
        }
        for(var row:rows(projectId)) allowed.addAll(ids(row.assetIdsJson()));
        for(var binding:bindings.list(projectId)) {
            if(binding.assetId()!=null) allowed.add(binding.assetId());
            if(binding.profileId()!=null) allowed.addAll(profileAssets(userId,binding.profileId()));
        }
        return allowed;
    }

    public Set<String> boundIds(long projectId) { return bindings.list(projectId).stream().map(b -> b.elementId()).collect(Collectors.toSet()); }
    public String revisionSeed(long projectId,List<SelectedMaterial> materials) {
        return rows(projectId).toString()+materials.stream().map(m -> m.kind()+":"+m.id()+":"+m.assetIds()).collect(Collectors.joining("|"));
    }
    public List<Long> ids(String value) { return Arrays.asList(json.readValue(value,Long[].class)); }
    public List<Integer> integers(String value) { return ids(value).stream().map(Long::intValue).toList(); }

    private void addAsset(Map<String,SelectedMaterial> values,long userId,long id,Set<Long> classified) {
        var asset=asset(userId,id);
        values.putIfAbsent("ASSET:"+id,new SelectedMaterial("ASSET",id,asset.name(),asset.assetType(),asset.previewUrl(),List.of(id),classified.contains(id)));
    }
    private ElementAsset asset(long userId,long id) {
        try {
            var asset=assets.get(userId,id);
            return new ElementAsset(id,asset.name(),asset.assetType(),asset.objectId()==null?null:storage.signedUrl(asset.objectId()));
        } catch(BusinessException ex) {
            if(ex.code()!=ErrorCode.NOT_FOUND) throw ex;
            return new ElementAsset(id,"（素材已删除）",null,null);
        }
    }
    private List<Long> profileAssets(long userId,long id) {
        try { return profiles.get(userId,id).items().stream().map(i -> i.assetId()).toList(); }
        catch(BusinessException ex) { if(ex.code()!=ErrorCode.NOT_FOUND) throw ex; return List.of(); }
    }
}
