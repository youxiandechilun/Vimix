package com.vimix.workbench.service;

import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.CreationStudioModels.*;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.PlanService.PlanDraft;
import com.vimix.workbench.service.PlanService.ShotDraft;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 五模块共享编辑状态；收费、能力、供应商、未知结果恢复沿用既有生成服务。 */
@Service
public class CreationStudioService {
    private final CreationStudioMapper studio;
    private final ProjectMapper projects;
    private final ProjectService projectService;
    private final PlanService plans;
    private final AssetService assets;
    private final JsonMapper json;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private StudioVideoBindingService videoBindings;
    private static final TypeReference<Map<String,Object>> DOCUMENT_TYPE = new TypeReference<>() { };
    private static final Pattern UNNAMED_ASSET = Pattern.compile("^未命名(?:人物|角色|场景|道具|物品)(?:\\s*[-#]?\\s*\\d+|\\s*\\(\\d+\\))?$");

    public CreationStudioService(CreationStudioMapper studio, ProjectMapper projects, ProjectService projectService,
            PlanService plans, AssetService assets, JsonMapper json, Clock clock) {
        this.studio=studio; this.projects=projects; this.projectService=projectService; this.plans=plans;
        this.assets=assets; this.json=json; this.clock=clock;
    }

    public Document get(long userId, long projectId) {
        projectService.get(userId,projectId);
        return studio.find(projectId).map(this::view).orElseGet(() -> new Document(projectId,0,
                Map.of("schemaVersion",1,"script","","assets",List.of(),"shots",List.of(),"settings",Map.of()),null));
    }

    @Transactional
    public Document save(long userId, long projectId, SaveDocument request) {
        lockOwned(userId,projectId);
        if (request==null || request.expectedRevision()<0) throw bad("创作空间版本无效");
        String serialized=checkedDocument(request.document());
        Row previous=studio.lock(projectId).orElse(null);
        long revision=previous==null ? 0 : previous.revision();
        if (revision!=request.expectedRevision()) {
            // 丢失保存响应后重试同一文档可以安全返回；不同编辑仍须显式解决冲突。
            if (previous!=null && json.readTree(previous.documentJson()).equals(json.readTree(serialized))) return view(previous);
            throw conflict();
        }
        var now=clock.instant();
        if(previous==null) studio.insert(projectId,serialized,now);
        else if(studio.update(projectId,revision,serialized,now)!=1) throw conflict();
        projects.touch(projectId,now);
        return new Document(projectId,revision+1,json.readValue(serialized,DOCUMENT_TYPE),now);
    }

    @Transactional
    public PlanDetail publish(long userId, long projectId, PublishPlan request) {
        lockOwned(userId,projectId);
        if(request==null || request.expectedRevision()<0) throw bad("创作空间版本无效");
        long revision=studio.lock(projectId).map(Row::revision).orElse(0L);
        if(revision!=request.expectedRevision()) throw conflict();
        checkedPlan(request.draft());
        return plans.saveStudio(userId,projectId,request.draft(),"VIDEO");
    }

    @Transactional
    public PlanDetail mediaPlan(long userId, long projectId, MediaPlan request) {
        lockOwned(userId,projectId);
        var draft=mediaDraft(userId,request);
        var binding=captureVideo(userId,projectId,request.expectedRevision(),request,Set.of());
        var plan=plans.saveStudio(userId,projectId,new PlanDraft(draft.title(),null,draft.prompt(),null,null,null,null,draft.shots(),draft.ratio()),draft.kind());
        if(binding==null)studio.markMedia(plan.plan().id());
        else videoBindings.bind(projectId,plan.shots().getFirst().id(),binding);
        return plan;
    }

    @Transactional
    public PlanDetail mediaPlans(long userId,long projectId,MediaBatchPlan request) {
        lockOwned(userId,projectId);
        if(request==null || request.items()==null || request.items().isEmpty() || request.items().size()>300)
            throw bad("请选择1至300个分镜视频");
        String title=required(request.title(),100,"批量视频标题");
        List<ShotDraft> shots=new ArrayList<>();String ratio=null;
        var bindings=new ArrayList<StudioVideoBindingService.Captured>();
        var batchShotIds=request.items().stream().filter(item->item!=null&&item.studioShotId()!=null)
                .map(MediaPlan::studioShotId).collect(java.util.stream.Collectors.toUnmodifiableSet());
        boolean hasBindings=!batchShotIds.isEmpty();
        for(var item:request.items()) {
            var draft=mediaDraft(userId,item);
            if(hasBindings&&item.studioShotId()==null)throw bad("批量分镜视频缺少镜头关联");
            bindings.add(captureVideo(userId,projectId,request.expectedRevision(),item,batchShotIds));
            if(!"VIDEO".equals(draft.kind()) || draft.shots().size()!=1)throw bad("批量视频只能包含单镜视频输入");
            if(ratio!=null&&!ratio.equals(draft.ratio()))throw bad("同一批视频需使用相同画幅");
            ratio=draft.ratio();shots.addAll(draft.shots());
        }
        var plan=plans.saveStudio(userId,projectId,new PlanDraft(title,null,title,null,null,null,null,shots,ratio),"VIDEO");
        for(int i=0;i<bindings.size();i++)if(bindings.get(i)!=null)videoBindings.bind(projectId,plan.shots().get(i).id(),bindings.get(i));
        return plan;
    }
    private StudioVideoBindingService.Captured captureVideo(long userId,long projectId,Long expectedRevision,MediaPlan input,Set<String> batchShotIds){
        if(input.studioShotId()==null)return null;
        if(videoBindings==null)throw new IllegalStateException("分镜视频关联服务不可用");
        return videoBindings.capture(userId,projectId,expectedRevision,input,batchShotIds);
    }
    private record MediaDraft(String title,String prompt,String ratio,String kind,List<ShotDraft> shots) { }
    private MediaDraft mediaDraft(long userId,MediaPlan request) {
        if(request==null || !Set.of("IMAGE","VIDEO").contains(Objects.toString(request.kind(),""))) throw bad("请选择图片或视频创作");
        required(request.prompt(),20000,"创作描述");
        String prompt=request.prompt();
        String title=request.title()==null || request.title().isBlank() ? ("IMAGE".equals(request.kind()) ? "图片创作" : "视频创作")
                : required(request.title(),100,"作品标题");
        boolean image="IMAGE".equals(request.kind());
        String ratio=request.aspectRatio()==null ? image ? "1:1" : "9:16" : request.aspectRatio();
        if(!(image ? Set.of("1:1","9:16","16:9","2:1") : Set.of("9:16","16:9")).contains(ratio)) throw bad("当前生成链路不支持此画幅");
        int count=request.count()==null ? 1 : request.count();
        if(image ? !Set.of(1,2,4).contains(count) : count!=1) throw bad("图片数量请选择1、2、4，视频每次提交一个镜头");
        int seconds=request.durationSeconds()==null ? 5 : request.durationSeconds();
        if(!image && (seconds<1 || seconds>30)) throw bad("视频时长请选择1至30秒，模型能力会在报价时再次检查");
        List<Long> references=checkedImageReferences(userId,request.referenceAssetIds());
        Long firstFrame=request.firstFrameAssetId();
        if (image && firstFrame!=null) throw bad("首帧图仅用于视频创作");
        if (firstFrame!=null) {
            checkedImageReferences(userId,List.of(firstFrame));
            if (references.contains(firstFrame)) throw bad("首帧图已单独提交，无需重复加入参考图");
        }
        List<ShotDraft> shots=new ArrayList<>();
        for(int i=0;i<count;i++) shots.add(new ShotDraft(image ? 1000 : seconds*1000,
                prompt.length()>1000 ? prompt.substring(0,1000) : prompt,null,null,null,
                image ? references.isEmpty() ? "TEXT_TO_IMAGE" : "IMAGE_EDIT" : firstFrame!=null ? "IMAGE_TO_VIDEO"
                    : references.isEmpty() ? "TEXT_TO_VIDEO" : "REFERENCE_TO_VIDEO",prompt,null,references,null,firstFrame));
        return new MediaDraft(title,prompt,ratio,request.kind(),shots);
    }

    private void lockOwned(long userId,long projectId) {
        projects.lock(projectId).filter(p->p.userId()==userId).orElseThrow(BusinessException::notFound);
    }

    /** Batch preparation is free; the existing IMAGE quote and confirm workflow authorizes execution. */
    @Transactional(readOnly = true)
    public List<PlanDetail> assetPlanHistory(long userId,long projectId) {
        projectService.get(userId,projectId);
        return studio.assetPlanIds(projectId).stream().map(id->plans.detail(userId,id)).toList();
    }

    @Transactional
    public PlanDetail assetPlans(long userId, long projectId, AssetPlans request) {
        lockOwned(userId, projectId);
        if (request == null || request.expectedRevision() < 0) throw bad("创作空间版本无效");
        var savedDocument=studio.lock(projectId);
        long revision = savedDocument.map(Row::revision).orElse(0L);
        if (revision != request.expectedRevision()) throw conflict();
        var definitionsByKey=assetDefinitions(savedDocument.orElseThrow(()->bad("请先保存当前项目的设定")));
        if (!Set.of("1:1", "9:16", "16:9", "2:1", "3:4", "4:3").contains(Objects.toString(request.aspectRatio(), "")))
            throw bad("当前生成链路不支持此画幅");
        if (request.items() == null || request.items().isEmpty() || request.items().size() > 300)
            throw bad("每批需要1至300个设定");
        var keys = new java.util.HashSet<String>();
        var requested=new LinkedHashMap<String,AssetPlanItem>();
        List<ShotDraft> shots = new ArrayList<>();
        for (AssetPlanItem item : request.items()) {
            if (item == null) throw bad("设定内容无效");
            String key = required(item.assetKey(), 100, "设定编号");
            if(!key.equals(item.assetKey()))throw bad("设定编号须与当前已保存的设定一致");
            if (!keys.add(key)) throw bad("同一批设定编号不能重复");
            var definition=generatableAsset(definitionsByKey,key);
            String ratio=item.aspectRatio()==null ? request.aspectRatio() : item.aspectRatio();
            if (!Set.of("1:1","9:16","16:9","2:1","3:4","4:3").contains(ratio)) throw bad("当前生成链路不支持此画幅");
            if (item.identitySourceKey()!=null) {
                String source=required(item.identitySourceKey(),100,"主角色编号");
                var parent=requested.get(source);
                if (!source.equals(item.identitySourceKey()) || parent==null || parent.identitySourceKey()!=null
                        || !source.equals(definition.get("identityId")))
                    throw bad("主角色关联无效，请先保存正确的人物与造型关系");
            }
            requested.put(key,item);
            String prompt = required(item.prompt(), 4000, "设定提示词");
            List<Long> references = checkedImageReferences(userId, item.referenceAssetIds());
            String kind=switch(Objects.toString(definition.get("kind"),"")) {
                case "character" -> "角色"; case "scene" -> "场景"; case "prop" -> "物品"; default -> "设定";
            };
            String subject=kind + " · " + definition.get("name");
            shots.add(new ShotDraft(1000, prompt.length() > 1000 ? prompt.substring(0, 1000) : prompt,
                    null, subject, null, references.isEmpty() && item.identitySourceKey()==null ? "TEXT_TO_IMAGE" : "IMAGE_EDIT", prompt, null, references));
        }
        String title = request.title() == null || request.title().isBlank() ? "批量创作设定图"
                : required(request.title(), 100, "作品标题");
        var plan=plans.saveStudio(userId, projectId, new PlanDraft(title, null, null, null, null, null, null,
                shots, request.aspectRatio()), "IMAGE");
        var shotByKey=new LinkedHashMap<String,Long>();
        var frozen=new LinkedHashMap<Long,AssetPlanRow>();
        for (int index=0;index<request.items().size();index++) {
            var item=request.items().get(index); var shot=plan.shots().get(index);
            var row=new AssetPlanRow(shot.id(),item.assetKey(),item.identitySourceKey()==null ? null : shotByKey.get(item.identitySourceKey()),
                    item.aspectRatio()==null ? request.aspectRatio() : item.aspectRatio());
            studio.insertAssetPlan(row); frozen.put(shot.id(),row); shotByKey.put(item.assetKey(),shot.id());
        }
        return new PlanDetail(plan.plan(),plan.shots(),plan.shotAssets(),plan.firstFrameAssets(),frozen);
    }

    /** Only new confirmation of a setting-image unit needs a current, usable authoring binding. */
    void validateAssetPlanConfirmation(long projectId,long planId,List<GenerationPlanner.UnitPlan> units,boolean locked) {
        var imageShots=new java.util.HashSet<Long>();
        for(var unit:units)if("IMAGE".equals(unit.stepType()))imageShots.add(unit.shotId());
        if(imageShots.isEmpty())return;
        var bindings=studio.assetPlanItems(planId);
        var selected=bindings.stream().filter(binding->imageShots.contains(binding.shotId())).toList();
        if(selected.isEmpty())return;

        var saved=(locked?studio.lock(projectId):studio.find(projectId)).orElseThrow(()->bad("请先保存当前项目的设定"));
        var definitions=assetDefinitions(saved);
        var byShot=new LinkedHashMap<Long,AssetPlanRow>();
        for(var binding:bindings)byShot.put(binding.shotId(),binding);
        for(var binding:selected) {
            var current=generatableAsset(definitions,binding.assetKey());
            if(binding.identitySourceShotId()!=null) {
                var parent=byShot.get(binding.identitySourceShotId());
                if(parent==null||!parent.assetKey().equals(current.get("identityId")))
                    throw bad("待生成设定的主角色已变化，请按当前项目重新准备设定图");
            }
        }
    }

    private Map<String,Map<?,?>> assetDefinitions(Row saved) {
        var definitions=new LinkedHashMap<String,Map<?,?>>();
        Object value=json.readValue(saved.documentJson(),DOCUMENT_TYPE).get("assets");
        if(value instanceof List<?> items)for(Object item:items)if(item instanceof Map<?,?> definition&&definition.get("id") instanceof String key) {
            if(definitions.putIfAbsent(key,definition)!=null)throw bad("当前项目存在重复设定编号，请先修正设定");
        }
        return definitions;
    }

    private static Map<?,?> generatableAsset(Map<String,Map<?,?>> definitions,String key) {
        var asset=definitions.get(key);
        if(asset==null)throw bad("待生成设定不在当前项目中或已删除，请重新选择");
        if(Boolean.TRUE.equals(asset.get("identityLocked")))throw bad("该设定已固定，请先解锁再重新生成");
        if(!Set.of("character","scene","prop").contains(Objects.toString(asset.get("kind"),"")))throw bad("设定类型无效");
        if(!authoredName(asset.get("name")))throw bad("请先为待生成的设定填写名称");
        if(!authoredText(asset.get("description"),2000)&&!authoredText(asset.get("imagePrompt"),2000))
            throw bad("请先填写设定描述或自定义图片提示词，再生成设定图");
        if(asset.get("identityId")!=null) {
            var parent=asset.get("identityId") instanceof String id&&!id.equals(key)?definitions.get(id):null;
            if(parent==null||!"character".equals(asset.get("kind"))||!"character".equals(parent.get("kind"))
                    ||parent.get("identityId")!=null||!authoredName(parent.get("name")))
                throw bad("主角色已删除或关联无效，请先保存正确的人物与造型关系");
        }
        return asset;
    }

    private static boolean authoredName(Object value) {
        if(!authoredText(value,100))return false;
        String normalized=Normalizer.normalize((String)value,Normalizer.Form.NFKC).strip()
                .replaceAll("^[\\uFEFF\\s]+|[\\uFEFF\\s]+$", "");
        return !UNNAMED_ASSET.matcher(normalized).matches();
    }

    private static boolean authoredText(Object value,int max) {
        return value instanceof String text&&text.length()<=max&&text.codePoints().anyMatch(codePoint->
                !Character.isWhitespace(codePoint)&&!Character.isSpaceChar(codePoint)&&!Character.isISOControl(codePoint)
                        &&Character.getType(codePoint)!=Character.FORMAT);
    }

    private Document view(Row row) {
        return new Document(row.projectId(),row.revision(),json.readValue(row.documentJson(),DOCUMENT_TYPE),row.updatedAt());
    }

    private String checkedDocument(Map<String,Object> document) {
        if(document==null || !(document.get("schemaVersion") instanceof Number version) || version.doubleValue()!=1.0)
            throw bad("创作空间文档版本无效");
        if(document.get("script")!=null && (!(document.get("script") instanceof String value) || value.length()>50000))
            throw bad("剧本最多50000字");
        if(document.get("scriptBrief")!=null)CreationStudioScriptPolicy.brief(document.get("scriptBrief"),false);
        if(document.get("scriptDraft")!=null&&(!(document.get("scriptDraft") instanceof String draft)||draft.length()>50000))throw bad("剧本草稿最多50000字");
        if(document.get("scriptRecommendationIdea")!=null&&(!(document.get("scriptRecommendationIdea") instanceof String idea)||idea.length()>4000))throw bad("剧本推荐来源最多4000字");
        if(document.get("scriptBackup")!=null) {
            if(!(document.get("scriptBackup") instanceof Map<?,?> backup)||!(backup.get("script") instanceof String oldScript)||oldScript.length()>50000
                    ||!(backup.get("createdAt") instanceof String createdAt)||createdAt.length()>100)throw bad("剧本备份结构无效");
        }
        for(String key:List.of("assets","shots")) {
            Object value=document.get(key);
            if(value!=null && (!(value instanceof List<?> list) || list.size()>(300)))
                throw bad(key.equals("assets") ? "素材最多300项" : "分镜最多300项");
        }
        if(document.get("shots") instanceof List<?> shots)for(Object item:shots) {
            if(item instanceof Map<?,?> shot)StudioVideoPrompt.read(shot.get("videoPrompt"),false);
            if(item instanceof Map<?,?> shot && shot.get("firstFramePrompt")!=null
                    && (!(shot.get("firstFramePrompt") instanceof String firstFrame)||firstFrame.length()>2000))
                throw bad("静态首帧描述最多2000字");
        }
        Object value=document.get("assets");
        if(value instanceof List<?> list) {
            var counts=new LinkedHashMap<String,Integer>();
            for(Object item:list) {
                if(!(item instanceof Map<?,?> asset) || !Set.of("character","scene","prop").contains(Objects.toString(asset.get("kind"),"")))
                    throw bad("素材类型无效");
                counts.merge(asset.get("kind").toString(),1,Integer::sum);
            }
            if(counts.values().stream().anyMatch(count->count>100)) throw bad("人物、场景、道具每类最多100项");
        }
        String serialized=json.writeValueAsString(document);
        if(serialized.getBytes(StandardCharsets.UTF_8).length>2*1024*1024) throw bad("创作空间文档超过2MiB，请移除内嵌图片并使用素材链接");
        return serialized;
    }

    private List<Long> checkedImageReferences(long userId,List<Long> values) {
        List<Long> ids=values==null ? List.of() : values.stream().distinct().toList();
        if(ids.size()>7) throw bad("当前链路最多绑定7张参考素材，模型能力会在报价时再次检查");
        for(Long id:ids) if(id==null || id<=0 || !"IMAGE".equals(assets.get(userId,id).assetType())) throw bad("参考素材必须是本人可用图片");
        return ids;
    }

    private static void checkedPlan(PlanDraft draft) {
        if(draft==null) throw bad("请先生成或编辑分镜");
        required(draft.title(),100,"方案标题"); optional(draft.topic(),300,"主题"); optional(draft.scriptText(),50000,"原剧本");
        optional(draft.voicePlan(),1000,"声音安排"); optional(draft.subtitlePlan(),1000,"字幕安排");
        optional(draft.keepNotes(),1000,"保留说明"); optional(draft.changeNotes(),1000,"修改说明");
        if(draft.shots()==null || draft.shots().isEmpty() || draft.shots().size()>300) throw bad("方案需要1至300个镜头");
        for(ShotDraft shot:draft.shots()) {
            if(shot==null || shot.durationMs()<1000 || shot.durationMs()>60000) throw bad("每个镜头时长需为1至60秒");
            required(shot.visual(),1000,"镜头画面"); required(shot.prompt(),20000,"镜头提示词");
            optional(shot.copyText(),1000,"对白"); optional(shot.subtitle(),500,"字幕"); optional(shot.audioNote(),500,"声音说明");
            optional(shot.sourceRange(),40,"原文范围");
            if(shot.assetIds()!=null && (shot.assetIds().size()>7 || shot.assetIds().stream().anyMatch(id->id==null || id<=0))) throw bad("每镜最多绑定7个有效素材");
        }
    }

    private static String required(String value,int maximum,String name) {
        if(value==null || value.isBlank() || value.length()>maximum) throw bad(name+"不能为空且最多"+maximum+"字");
        return value.strip();
    }
    private static void optional(String value,int maximum,String name) {
        if(value!=null && value.length()>maximum) throw bad(name+"最多"+maximum+"字");
    }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
    private static BusinessException conflict() { return new BusinessException(ErrorCode.VERSION_CONFLICT,"创作空间已在另一处更新，请先加载服务器版本或保留当前副本"); }
}
