package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.TaskMapper;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Only resolves owned resources for the desktop's directory snapshot. It never creates media or authorizes usage. */
@Service
public class CreationStudioLocalSnapshotService {
    public record Selection(String shotId,Long imageCandidateId,Long videoCandidateId) { }
    public record Request(Long expectedRevision,List<Selection> selectedMedia) { }
    public record Resource(String key,String url,String name,String mimeType,long size,String sha256) { }
    public record Snapshot(long userId,long projectId,long revision,Map<String,Object> project,List<Map<String,Object>> tasks,List<Resource> resources) { }
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    private final ProjectService projects;private final CreationStudioMapper documents;private final TaskMapper candidates;
    private final PlanMapper plans;private final CandidateMediaAccess access;private final AssetService assets;private final StorageService storage;private final JsonMapper json;private final Clock clock;
    public CreationStudioLocalSnapshotService(ProjectService projects,CreationStudioMapper documents,TaskMapper candidates,PlanMapper plans,
            CandidateMediaAccess access,AssetService assets,StorageService storage,JsonMapper json,Clock clock){
        this.projects=projects;this.documents=documents;this.candidates=candidates;this.plans=plans;this.access=access;this.assets=assets;this.storage=storage;this.json=json;this.clock=clock;
    }
    public Snapshot prepare(long userId,long projectId,Request request){
        var project=projects.get(userId,projectId);if(project.userId()!=userId||project.id()!=projectId||!"STUDIO".equals(project.workspace()))throw BusinessException.notFound();
        var saved=documents.find(projectId).orElseThrow(()->bad("请先保存当前创作项目"));
        if(saved.projectId()!=projectId)throw BusinessException.notFound();
        if(request!=null&&request.expectedRevision()!=null&&request.expectedRevision()!=saved.revision())throw new BusinessException(ErrorCode.VERSION_CONFLICT,"项目已变化，请保存后重新备份");
        Map<String,Object> document=json.readValue(saved.documentJson(),MAP);
        List<?> definitions=list(document.get("assets"),300),shots=list(document.get("shots"),300);
        var selections=new LinkedHashMap<String,Selection>();
        if(request!=null&&request.selectedMedia()!=null){if(request.selectedMedia().size()>300)throw bad("镜头媒体过多");for(var selection:request.selectedMedia()){
            if(selection==null||selection.shotId()==null||selection.shotId().isBlank()||selection.shotId().length()>100||selections.put(selection.shotId(),selection)!=null)throw bad("镜头媒体选择无效");
        }}
        var resources=new LinkedHashMap<String,Resource>();var characters=new ArrayList<Map<String,Object>>();var scenes=new ArrayList<Map<String,Object>>();var props=new ArrayList<Map<String,Object>>();
        for(Object value:definitions){var item=copy(value);String kind=String.valueOf(item.get("kind"));
            if(!Set.of("character","scene","prop").contains(kind))throw bad("设定类型无效");
            Long assetId=positive(item.get("assetId"));if(assetId!=null)item.put("imageUrl",asset(userId,assetId,resources));
            var references=new ArrayList<String>();for(Object id:list(item.get("referenceAssetIds"),5))references.add(asset(userId,requiredPositive(id),resources));
            item.put("referenceImages",references);switch(kind){case "character"->characters.add(item);case "scene"->scenes.add(item);default->props.add(item);}
        }
        var storyboards=new ArrayList<Map<String,Object>>();var tasks=new ArrayList<Map<String,Object>>();var seen=new java.util.HashSet<String>();
        for(Object value:shots){var shot=copy(value);String id=String.valueOf(shot.get("id"));seen.add(id);var selected=selections.get(id);
            Long image=selected!=null&&selected.imageCandidateId()!=null?selected.imageCandidateId():positive(shot.get("imageCandidateId"));
            Long video=selected!=null&&selected.videoCandidateId()!=null?selected.videoCandidateId():positive(shot.get("videoCandidateId"));
            Long frame=positive(shot.get("firstFrameAssetId"));if(frame!=null)shot.put("imageUrl",asset(userId,frame,resources));
            if(image!=null)shot.put("imageUrl",candidate(userId,projectId,image,"IMAGE",resources,shot));
            if(video!=null){String source=candidate(userId,projectId,video,"VIDEO",resources,shot);shot.put("videoTaskId",String.valueOf(video));
                tasks.add(Map.of("id",String.valueOf(video),"status","SUCCEEDED","resultUrl",source,"shotId",id));}
            storyboards.add(shot);
        }
        if(!seen.containsAll(selections.keySet()))throw bad("媒体选择包含不属于当前项目的镜头");
        var result=new LinkedHashMap<String,Object>();result.put("id",projectId);result.put("title",project.title());result.put("scriptText",document.getOrDefault("script",""));
        result.put("characters",characters);result.put("scenes",scenes);result.put("props",props);result.put("storyboards",storyboards);result.put("document",document);
        return new Snapshot(userId,projectId,saved.revision(),result,tasks,new ArrayList<>(resources.values()));
    }
    private String asset(long userId,long id,Map<String,Resource> resources){
        var asset=assets.get(userId,id);if(asset.userId()!=userId||!"IMAGE".equals(asset.assetType())||asset.objectId()==null)throw bad("关联图片素材已不可用");
        ObjectRow object=storage.object(asset.objectId());return resource(userId,"asset:"+id,"asset-"+id,object,"IMAGE",resources);
    }
    private String candidate(long userId,long projectId,long id,String kind,Map<String,Resource> resources,Map<String,Object> shot){
        var candidate=candidates.candidate(userId,id).orElseThrow(BusinessException::notFound);
        if(candidate.userId()!=userId||candidate.projectId()!=projectId||candidate.isDev()||!kind.equals(candidate.kind())||!Set.of("AVAILABLE","SAVED").contains(candidate.status()))throw bad("所选镜头媒体不属于当前项目或尚未完成");
        if("AVAILABLE".equals(candidate.status())&&(candidate.expiresAt()==null||!candidate.expiresAt().isAfter(clock.instant())))throw bad("所选镜头媒体已过期，请先保存作品");
        ObjectRow object=access.resolve(userId,id);var context=candidates.candidateContext(userId,id);
        if(context.isPresent()&&context.get().shotId()!=null)plans.shot(context.get().shotId()).ifPresent(frozen->{if(frozen.prompt()!=null)shot.put("prompt",frozen.prompt());});
        return resource(userId,"candidate:"+id,kind.equals("VIDEO")?"video-"+id:"image-"+id,object,kind,resources);
    }
    private String resource(long userId,String key,String name,ObjectRow object,String kind,Map<String,Resource> resources){
        String storageKey=object.storageKey(),scope=object.scope();
        if(object.ownerUserId()!=userId||!Set.of("PERSISTENT","TEMPORARY").contains(scope)||storageKey==null
                ||!storageKey.startsWith(scope.toLowerCase(java.util.Locale.ROOT)+"/"+userId+"/")||storageKey.indexOf('\\')>=0
                ||java.util.Arrays.stream(storageKey.split("/")).anyMatch(part->part.equals(".")||part.equals(".."))
                ||!kind.equals(object.kind().name())||!storage.exists(object)||object.sizeBytes()<=0||object.sizeBytes()>256L*1024*1024
                ||object.sha256()==null||!object.sha256().matches("[0-9a-f]{64}"))throw bad("本机媒体文件不可用");
        String mime=object.mimeType().split(";",2)[0].trim().toLowerCase(java.util.Locale.ROOT);
        String extension=switch(mime){case "image/png"->"png";case "image/jpeg"->"jpg";case "image/webp"->"webp";case "image/gif"->"gif";case "image/avif"->"avif";case "video/mp4"->"mp4";case "video/webm"->"webm";default->throw bad("本机备份不支持该媒体格式");};
        resources.putIfAbsent(key,new Resource(key,storage.signedUrl(object.id()),name+"."+extension,mime,object.sizeBytes(),object.sha256()));return key;
    }
    private static Long positive(Object value){if(value==null)return null;return requiredPositive(value);}
    private static long requiredPositive(Object value){if(!(value instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()!=n.longValue()||n.longValue()<1)throw bad("素材编号无效");return n.longValue();}
    private static List<?> list(Object value,int max){if(value==null)return List.of();if(!(value instanceof List<?> list)||list.size()>max)throw bad("项目结构无效");return list;}
    private static Map<String,Object> copy(Object value){if(!(value instanceof Map<?,?> map))throw bad("项目结构无效");var result=new LinkedHashMap<String,Object>();map.forEach((key,item)->result.put(String.valueOf(key),item));return result;}
    private static BusinessException bad(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
}
