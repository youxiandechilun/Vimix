package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.model.CreationStudioModels.MediaPlan;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Server-owned association between a delivered video and the authored Studio shot. */
@Service
public class StudioVideoBindingService {
    private final StudioCompositionMapper bindings;
    private final CreationStudioMapper documents;
    private final JsonMapper json;
    private final Clock clock;
    private static final TypeReference<Map<String,Object>> DOCUMENT = new TypeReference<>() { };
    private static final Set<String> GENERATED_SHOT_FIELDS=Set.of("title","imageUrl","videoUrl","imageAssetId","videoAssetId","imageCandidateId","videoCandidateId",
            "firstFrameUrl","firstFrameSignature","firstFrameSignatureVersion");
    private static final Set<String> ASSET_URLS=Set.of("imageUrl","mainReferenceImageUrl","referenceImages");
    public record Captured(String studioShotId,String fingerprint) { }
    public StudioVideoBindingService(StudioCompositionMapper bindings,CreationStudioMapper documents,JsonMapper json,Clock clock) {
        this.bindings=bindings;this.documents=documents;this.json=json;this.clock=clock;
    }
    public Captured capture(long projectId,Long expectedRevision,MediaPlan input) {
        if(input.studioShotId()==null)return null;
        if(!"VIDEO".equals(input.kind())||input.studioShotId().isBlank()||input.studioShotId().length()>100||expectedRevision==null||expectedRevision<1)
            throw bad("分镜视频缺少有效的镜头或草稿版本");
        var row=documents.lock(projectId).orElseThrow(()->bad("请先保存当前分镜"));
        if(row.revision()!=expectedRevision)throw conflict();
        var document=read(row.documentJson());var shot=shot(document,input.studioShotId());
        int seconds=input.durationSeconds()==null?5:input.durationSeconds();
        if(durationMs(shot)!=seconds*1000||!ratio(document).equals(input.aspectRatio()==null?"9:16":input.aspectRatio()))throw bad("生成时长或画幅与当前分镜不同，请同步分镜后重试");
        return new Captured(input.studioShotId(),fingerprint(document,input.studioShotId()));
    }
    public void bind(long projectId,long backendShotId,Captured captured) {
        if(captured!=null&&bindings.bind(new StudioCompositionMapper.VideoBinding(backendShotId,projectId,captured.studioShotId(),captured.fingerprint()),clock.instant())!=1)
            throw new IllegalStateException("分镜视频关联未保存");
    }
    public Map<String,Object> read(String value){return json.readValue(value,DOCUMENT);}
    public List<Map<String,Object>> shots(Map<String,Object> document) {
        if(!(document.get("shots") instanceof List<?> values)||values.isEmpty()||values.size()>300)throw bad("请先生成完整分镜");
        List<Map<String,Object>> result=new ArrayList<>();var ids=new java.util.HashSet<String>();
        for(var value:values){if(!(value instanceof Map<?,?> row)||!(row.get("id") instanceof String id)||id.isBlank()||id.length()>100||!ids.add(id))throw bad("分镜编号无效或重复");
            @SuppressWarnings("unchecked") var item=(Map<String,Object>)row;result.add(item);}
        return List.copyOf(result);
    }
    public Map<String,Object> shot(Map<String,Object> document,String id){return shots(document).stream().filter(s->id.equals(s.get("id"))).findFirst().orElseThrow(()->bad("当前分镜已移除"));}
    public int durationMs(Map<String,Object> shot){
        if(!(shot.get("durationSeconds") instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<=0||n.doubleValue()>30)throw bad("分镜时长无效");
        return (int)Math.round(n.doubleValue()*1000);
    }
    public String ratio(Map<String,Object> document){var settings=settings(document);var ratio=settings.get("aspectRatio");if(!(ratio instanceof String value)||!Set.of("9:16","16:9").contains(value))throw bad("分镜画幅无效");return value;}
    public String fingerprint(Map<String,Object> document,String id) {
        var rows=shots(document);int end=-1;for(int i=0;i<rows.size();i++)if(id.equals(rows.get(i).get("id")))end=i;
        if(end<0)throw bad("当前分镜已移除");int start=end;while(start>0&&"continue".equals(rows.get(start).get("transition")))start--;
        var chain=new ArrayList<Object>();for(int i=start;i<=end;i++){var clean=new LinkedHashMap<>(rows.get(i));GENERATED_SHOT_FIELDS.forEach(clean::remove);chain.add(clean);}
        var assets=new ArrayList<Object>();if(document.get("assets") instanceof List<?> values)for(var value:values)if(value instanceof Map<?,?> raw){var asset=new LinkedHashMap<>(raw);ASSET_URLS.forEach(asset::remove);assets.add(asset);}
        var settings=settings(document);var selected=new LinkedHashMap<String,Object>();for(var key:List.of("aspectRatio","visualStyle","video"))if(settings.containsKey(key))selected.put(key,settings.get(key));
        var source=new LinkedHashMap<String,Object>();source.put("script",document.get("script"));source.put("storyboardSourceScript",document.get("storyboardSourceScript"));source.put("settings",selected);source.put("chain",chain);source.put("assets",assets);
        return hash(source);
    }
    public String hash(Object value){try{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(canonical(value)).getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private Object canonical(Object value){if(value instanceof Map<?,?> map){var out=new TreeMap<String,Object>();map.forEach((key,item)->out.put(key.toString(),canonical(item)));return out;}if(value instanceof List<?> values)return values.stream().map(this::canonical).toList();return value;}
    @SuppressWarnings("unchecked") private Map<String,Object> settings(Map<String,Object> document){if(!(document.get("settings") instanceof Map<?,?> value))throw bad("分镜设置无效");return (Map<String,Object>)value;}
    private static BusinessException bad(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
    private static BusinessException conflict(){return new BusinessException(ErrorCode.VERSION_CONFLICT,"创作空间已更新，请同步当前分镜后重试");}
}
