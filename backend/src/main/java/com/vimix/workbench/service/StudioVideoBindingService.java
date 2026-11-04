package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.CreationStudioTailFrameMapper;
import com.vimix.workbench.model.CreationStudioModels.MediaPlan;
import com.vimix.workbench.service.media.VideoFramePreparation;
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
    private final CandidateMediaAccess media;
    private final CreationStudioTailFrameMapper tailFrames;
    private static final TypeReference<Map<String,Object>> DOCUMENT = new TypeReference<>() { };
    private static final Set<String> GENERATED_SHOT_FIELDS=Set.of("title","imageUrl","videoUrl","imageAssetId","videoAssetId","imageCandidateId","videoCandidateId",
            "firstFrameUrl","firstFrameSignature","firstFrameSignatureVersion");
    private static final Set<String> ASSET_URLS=Set.of("imageUrl","mainReferenceImageUrl","referenceImages");
    public record Captured(String studioShotId,String fingerprint) { }
    public StudioVideoBindingService(StudioCompositionMapper bindings,CreationStudioMapper documents,JsonMapper json,Clock clock) {
        this(bindings,documents,json,clock,null,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public StudioVideoBindingService(StudioCompositionMapper bindings,CreationStudioMapper documents,JsonMapper json,Clock clock,
            CandidateMediaAccess media,CreationStudioTailFrameMapper tailFrames) {
        this.bindings=bindings;this.documents=documents;this.json=json;this.clock=clock;
        this.media=media;this.tailFrames=tailFrames;
    }
    public Captured capture(long userId,long projectId,Long expectedRevision,MediaPlan input,Set<String> batchShotIds) {
        if(input.studioShotId()==null)return null;
        if(!"VIDEO".equals(input.kind())||input.studioShotId().isBlank()||input.studioShotId().length()>100||expectedRevision==null||expectedRevision<1)
            throw bad("分镜视频缺少有效的镜头或草稿版本");
        var row=documents.lock(projectId).orElseThrow(()->bad("请先保存当前分镜"));
        if(row.revision()!=expectedRevision)throw conflict();
        var document=read(row.documentJson());StudioTargetDuration.validateAuthored(document);var shot=shot(document,input.studioShotId());
        int seconds=input.durationSeconds()==null?5:input.durationSeconds();
        if(durationMs(shot)!=seconds*1000||!ratio(document).equals(input.aspectRatio()==null?"9:16":input.aspectRatio()))throw bad("生成时长或画幅与当前分镜不同，请同步分镜后重试");
        validateFirstFrame(userId,projectId,document,shot,input.firstFrameAssetId(),batchShotIds);
        return new Captured(input.studioShotId(),fingerprint(document,input.studioShotId()));
    }

    private void validateFirstFrame(long userId,long projectId,Map<String,Object> document,Map<String,Object> shot,
            Long requested,Set<String> batchShotIds) {
        Object source = shot.get("firstFrameSource");
        Long boundFrame = mediaId(shot.get("firstFrameAssetId"));
        if (requested == null || !requested.equals(boundFrame))
            throw bad("分镜视频必须提交本镜已绑定的实际首帧图，请先完成首帧准备");
        var previous=StudioFirstFrameDecision.predecessors(document).get(shot.get("id"));
        boolean requiresTail=StudioFirstFrameDecision.requiresPreviousTail(previous,shot);
        boolean boundTail="PREVIOUS_TAIL".equals(source);
        if (requiresTail && !boundTail)
            throw bad("本镜必须使用紧邻上一镜视频的实际尾帧，请等待前镜交付后提取");
        if (boundTail) {
            if (previous==null) throw bad("第1镜没有上一镜视频可用于尾帧续接");
            if (!requiresTail && !usesOriginalTail(document,shot,previous))
                throw bad("本镜是独立开场，请准备本镜首帧图");
            String previousId=(String)previous.get("id");
            if (batchShotIds.contains(previousId))
                throw bad("尾帧续接镜头不能与紧邻上一镜在同一批并行提交，请先完成前镜");
            if (!hasPreviousTail(userId,projectId,previousId,fingerprint(document,previousId),shot,requested,ratio(document)))
                throw bad("本镜首帧无法核实为紧邻上一镜视频的实际尾帧，请重新提取");
        } else if (source!=null && !"MANUAL".equals(source) && !"GENERATED".equals(source)) {
            throw bad("本镜首帧来源无效，请重新准备首帧");
        }
    }

    /** Recheck prepared plans at admission. Idempotent receipts are resolved by the caller first. */
    public void validateFirstFrameConfirmation(long userId,long projectId,long planId,
            List<GenerationPlanner.UnitPlan> units,boolean locked) {
        var videoShots=new java.util.HashSet<Long>();
        var firstFrameShots=new java.util.HashMap<Long,Long>();
        for(var unit:units)if("VIDEO".equals(unit.stepType())) {
            videoShots.add(unit.shotId());
            if("IMAGE_TO_VIDEO".equals(unit.method())&&unit.inputAssetId()!=null)firstFrameShots.put(unit.shotId(),unit.inputAssetId());
        }
        if(videoShots.isEmpty())return;
        var planBindings=bindings.planBindings(userId,projectId,planId);
        var boundVideos=planBindings.stream().filter(binding->videoShots.contains(binding.shotId())).toList();
        if(boundVideos.isEmpty())return;
        var batchShotIds=boundVideos.stream().map(StudioCompositionMapper.VideoBinding::studioShotId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        var row=(locked?documents.lock(projectId):documents.find(projectId)).orElseThrow(StudioVideoBindingService::conflict);
        var document=read(row.documentJson());
        for(var binding:boundVideos) {
            if(!binding.sourceFingerprint().equals(fingerprint(document,binding.studioShotId())))throw conflict();
            var current=shot(document,binding.studioShotId());
            validateFirstFrame(userId,projectId,document,current,firstFrameShots.get(binding.shotId()),batchShotIds);
        }
    }

    private boolean usesOriginalTail(Map<String,Object> document,Map<String,Object> shot,Map<?,?> previous) {
        // Original storyboard projections can carry their own continuity evidence.
        return !StudioFirstFrameDecision.assetOnlyVideo(previous) && shot.get("firstFrameDecision")==null
                && settings(document).get("video") instanceof Map<?,?> video && Boolean.TRUE.equals(video.get("carryTail"))
                && document.get("originalStoryboard") instanceof Map<?,?> original
                && !"VIMIX_COMPAT".equals(original.get("provenance"))
                && java.util.Objects.equals(document.get("script"),original.get("sourceScript"))
                && original.get("shotIds") instanceof List<?> ids
                && ids.indexOf(previous.get("id")) >= 0
                && ids.indexOf(shot.get("id")) == ids.indexOf(previous.get("id"))+1;
    }

    private boolean hasPreviousTail(long userId,long projectId,String previousId,String fingerprint,Map<String,Object> current,
            long frame,String aspectRatio) {
        Long candidateId=mediaId(current.get("firstFrameSourceCandidateId"));
        if(tailFrames==null||candidateId==null)return false;
        var deliveries=bindings.deliveredCandidates(userId,projectId,previousId,fingerprint,clock.instant());
        if(!deliveries.contains(candidateId))return false;
        ObjectRow video=null;
        for(long delivered:deliveries) {
            video=deliveredVideo(userId,delivered);
            if(video!=null) {
                if(delivered!=candidateId)return false;
                break;
            }
        }
        if(video==null)return false;
        int planned=tailFrames.visibleDuration(userId,projectId,candidateId).orElse(0);
        if(planned<=0)return false;
        long visibleEnd=VideoFramePreparation.visibleEnd(planned,video.durationMs());
        return tailFrames.findCachedAsset(userId,projectId,candidateId,aspectRatio,visibleEnd).filter(asset->asset==frame).isPresent();
    }

    private ObjectRow deliveredVideo(long userId,long candidateId) {
        if(media==null)return null;
        try {
            var object=media.resolve(userId,candidateId);
            return object!=null&&object.ownerUserId()==userId&&object.kind()==MediaKind.VIDEO?object:null;
        } catch(BusinessException unavailable) {
            if(!unavailableMedia(unavailable))throw unavailable;
            return null;
        }
    }

    private static Long mediaId(Object value) {
        return value instanceof Number number&&number.longValue()>0&&number.doubleValue()==number.longValue()?number.longValue():null;
    }

    private static boolean unavailableMedia(BusinessException failure) {
        return failure.code()==ErrorCode.NOT_FOUND||failure.code()==ErrorCode.CANDIDATE_EXPIRED;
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
