package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Explicit Vimix compatibility rules, not an assertion that the original private service was recovered. */
final class CompatibleStoryboardPolicy {
    private CompatibleStoryboardPolicy() { }
    static final double SPEECH_CHARACTERS_PER_SECOND=4.2;
    static final double SPEECH_PAUSE_SECONDS=0.3;
    private static final String CONTEXT="compatibleStoryboardContext";
    private static final String DIAGNOSTIC_ORIGIN="VIMIX_SERVER_VALIDATOR";
    private static final String CONTINUOUS_OPENINGS="continuousOpeningsVersion";
    private static final Pattern AUTHORED_CUT=Pattern.compile("切至|切到|切换机位|正反打|反打镜头|跳切|转场|黑场|闪回|切回|次日|翌日|第二天|多年后|数小时后");
    private static final JsonMapper DIAGNOSTIC_JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final TypeReference<Map<String,Object>> RESULT_MAP=new TypeReference<>() { };
    private static final String JS_WHITESPACE="\t\n\013\f\r \u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF";
    private static final Set<String> AUTHOR_FIELDS=Set.of("title","scene","visual","firstFramePrompt","shotSize","camera","cameraPosition","characters","characterLooks","startState","endState");
    private static final Pattern SCENE=expression("^(?:【\\s*场景\\s*[：:]?\\s*(.+?)\\s*】|\\[\\s*场景\\s*[：:]?\\s*(.+?)\\s*\\]|场景(?:[一二三四五六七八九十\\d]+)?\\s*[：:]\\s*(.+)|(?:INT\\.|EXT\\.|内景|外景)\\s*[-—·：:]?\\s*(.+))$",Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
    private static final Pattern DIALOGUE=expression("^([^：:\\n]{1,24})\\s*[：:]\\s*(.*)$",0);
    private static final Pattern RESERVED=Pattern.compile("^(?:动作|画面|旁注|镜头|时间|地点|道具|人物|角色|字幕|备注|转场|音效|音乐|场景\\d*|第.+集)$");
    private static final Pattern ACTION=expression("^(?:动作|画面|旁注|镜头)\\s*[：:]\\s*(.+)$",0);
    private static final Pattern TIMECODE=expression("(?:[0-9０-９零〇一二三四五六七八九十百]+(?:[.点．][0-9０-９零〇一二三四五六七八九]+)?\\s*(?:毫秒|秒|分钟|m?s\\b)|[0-9０-９]+[:：][0-9０-９]{2})",Pattern.CASE_INSENSITIVE);
    private static final Pattern STATIC_ZERO_TIMECODE=expression("[0０零〇]+(?:[.点．][0０零〇]+)?\\s*(?:秒|s)",Pattern.CASE_INSENSITIVE);
    private static final Pattern GENERATED_BODY_KEY=Pattern.compile("svps1:[0-9a-z]{1,11}");
    private static final Pattern CLOCK_LABEL=Pattern.compile("^[\\s#【\\[（(]*(?:场景|镜头|分镜|时间轴|时码|第[0-9０-９零〇一二三四五六七八九十百]+[场镜]|[0-9０-９]+(?:\\.[0-9０-９]+)?\\s*[-–—~～至到])");
    private static final Pattern ACTION_CLAUSE=Pattern.compile("[，。！？；、,.!?;]+");
    private static final BigDecimal MIN_ACTION=BigDecimal.ONE;
    private static final BigDecimal ACTION_FRACTION=new BigDecimal("0.30");
    private static final BigDecimal CLAUSE_SECONDS=new BigDecimal("0.35");
    private static final String EXTENSION_CUE="（动作与对白完成后，最后1秒保持既定镜尾状态）";
    private static final Pattern EMPTY_HEADING=expression("^#{1,6}\\s*$",0),HEADING_PREFIX=expression("^#{1,6}\\s*",0),DEFINITIONS=expression("^(人物|角色|道具)\\s*[：:]\\s*(.+)$",0);
    private static Pattern expression(String value,int flags){return Pattern.compile(value.replace("\\s","["+JS_WHITESPACE+"]"),flags);}

    static Map<String,Object> freeze(String operation,Map<String,Object> source,Integer actualVideoLimit) {
        validateSource(source);
        var settings=map(source.getOrDefault("settings",Map.of()));var inference=settings.get("inference") instanceof Map<?,?> value?value:Map.of();
        int planning=15;
        if("FIXED_30".equals(settings.get("storyboardTemplate")))planning=30;
        else if("FIXED_15".equals(settings.get("storyboardTemplate")))planning=15;
        else if(inference.get("preferredDuration") instanceof Number n&&List.of(15,30).contains(n.intValue())&&n.doubleValue()==n.intValue())planning=n.intValue();
        else if(settings.get("durationSeconds") instanceof Number n&&List.of(15,30).contains(n.intValue())&&n.doubleValue()==n.intValue())planning=n.intValue();
        var context=new LinkedHashMap<String,Object>();context.put("version",1);context.put("origin","VIMIX_COMPAT");context.put("operation",operation);
        context.put("stage",switch(operation){case "STORYBOARD_SPLIT"->"PLAN";case "STORYBOARD_DETAIL"->"DETAIL";case "STORYBOARD_REFINE"->"REFINE";case "STORYBOARD_REGENERATE"->"REGENERATE";case "VIDEO_PROMPT"->"VIDEO_PROMPT";default->"DIRECT";});
        context.put("planningDurationSeconds",planning);context.put("maxShotDurationSeconds",actualVideoLimit==null?30:Math.min(30,actualVideoLimit));
        context.put("videoCapabilityKnown",actualVideoLimit!=null);context.put("speechCharactersPerSecond",SPEECH_CHARACTERS_PER_SECOND);
        if("STORYBOARD".equals(operation))context.put(CONTINUOUS_OPENINGS,1);
        if(CreationStudioAiService.promptWriting(operation)){
            context.put("videoPromptVersion",1);context.put("actionCueVersion",2);
            context.put("frameDecisionVersion",StudioFirstFrameDecision.VERSION);
            StudioTargetDuration.validateAuthored(source);StudioVideoPrompt.frozenTargets(source);
            StudioFirstFrameDecision.allowedForTargets(source, StudioFirstFrameDecision.VERSION);
        }
        StudioTargetDuration.freeze(operation,source,context);
        if(CreationStudioAiService.refinement(operation))for(Object item:list(source.get("targetShots"))) {
            var target=map(item);double seconds=number(target.get("durationSeconds"));
            if(seconds<1||seconds>((Number)context.get("maxShotDurationSeconds")).intValue()||seconds!=Math.rint(seconds))
                throw reject("待细化或优化镜头的时长超过当前视频模型能力；请先重新拆镜，未提交文字任务");
            var registry=assets(source);
            for(String field:List.of("linkedAssetIds","excludedAssetIds"))for(String id:strings(target.get(field)))if(!registry.containsKey(id))throw reject("待优化镜头的手工素材关联已失效，请先核对设定");
            for(Object part:list(target.get("timeline"))) {
                var range=map(part);String id=string(range.get("sourceBeatId"));Map<?,?> beat=list(source.get("beats")).stream().map(CompatibleStoryboardPolicy::map).filter(value->id.equals(value.get("id"))).findFirst().orElseThrow(()->reject("待优化镜头缺少原文依据"));
                int length=((String)beat.get("text")).length();double start=number(range.get("sourceStart")),end=number(range.get("sourceEnd"));
                boolean continuation="action".equals(beat.get("kind"))&&Boolean.TRUE.equals(range.get("actionContinuation"))&&start==length&&end==length;
                if(start!=Math.rint(start)||end!=Math.rint(end)||start<0||end>length||!continuation&&end<=start
                        ||"action".equals(beat.get("kind"))&&!continuation&&(start!=0||end!=length))throw reject("待优化镜头的原文区间不完整，请重新拆镜后再优化");
            }
        }
        return context;
    }
    static boolean enabled(Map<String,Object> source) {return source.get(CONTEXT) instanceof Map<?,?> value&&"VIMIX_COMPAT".equals(value.get("origin"))&&Objects.equals(value.get("version"),1);}
    static String contextKey() {return CONTEXT;}
    static List<Map<String,Object>> providerAssets(Object value) {
        return selected(value,List.of("id","kind","name","description","identityId","lookStage","lookEvidence","voiceDescription"));
    }
    static List<Map<String,Object>> providerBeats(Object value) {
        var output=selected(value,List.of("id","kind","text","speaker","sceneName","sourceOrder","episodeId","characters","characterLooks","durationSeconds"));
        for(var beat:output)if(beat.get("text") instanceof String text) {
            beat.put("sourceLengthUtf16",text.length());
            if("dialogue".equals(beat.get("kind"))) {
                beat.put("spokenCharacterCount",spokenCharacterCount(text));beat.put("minimumDialogueSeconds",speechTicks(text)/10.0);
            }
        }
        return output;
    }
    static Map<String,Object> providerSettings(Object value) {
        var original=map(value);var result=new LinkedHashMap<String,Object>();
        for(String field:List.of("visualStyle","durationSeconds","targetDurationSeconds","aspectRatio","storyboardTemplate","storyboardDensity","directorRevision"))if(original.containsKey(field))result.put(field,original.get(field));
        if(original.get("inference") instanceof Map<?,?> inference){var saved=new LinkedHashMap<String,Object>();for(String field:List.of("template","preferredDuration","stateReviewMode","timingMode","density","speechRate","promptTemplateRevision"))if(inference.containsKey(field))saved.put(field,inference.get(field));result.put("inference",saved);}
        return result;
    }
    static List<Map<String,Object>> providerShots(Object value) {
        var output=selected(value,List.of("id","order","title","sceneName","episodeId","characters","characterLooks","durationSeconds","shotSize","camera","cameraPosition","visual","firstFramePrompt","videoPrompt","dialogue","timeline","sourceBeatIds","transition","startState","endState","prompt","promptOverride","linkedAssetIds","excludedAssetIds"));
        for(var item:output)if(item.get("timeline")!=null)item.put("timeline",selected(item.get("timeline"),List.of("startSeconds","endSeconds","dialogue","action","speaker","sourceBeatId","sourceStart","sourceEnd","actionContinuation")));
        return output;
    }
    private static List<Map<String,Object>> selected(Object value,List<String> fields) {
        var output=new ArrayList<Map<String,Object>>();for(Object item:list(value)){var original=map(item);var copy=new LinkedHashMap<String,Object>();for(String field:fields)if(original.containsKey(field))copy.put(field,original.get(field));output.add(copy);}return output;
    }

    /** Exact local parser contract: no model-generated dialogue becomes author text. */
    static void validateSource(Map<String,Object> source) {
        if(!(source.get("script") instanceof String script)||script.isBlank()||!script.equals(source.get("analysedScript")))throw reject("请先识别并保存当前剧本的原文段落");
        var expected=canonicalBeats(script);var beats=list(source.get("beats"));
        if(expected.isEmpty()||beats.size()!=expected.size())throw reject("原文段落缺失或与当前剧本不一致，请重新识别后保存");
        for(int i=0;i<expected.size();i++)for(String field:List.of("id","kind","text","speaker","sceneName"))
            if(!Objects.equals(expected.get(i).get(field),map(beats.get(i)).get(field)))throw reject("原文段落编号、说话人或文本已变化，请重新识别后保存");
        assets(source); // Check identity ambiguity before any authorization.
    }
    static List<Map<String,Object>> canonicalBeats(String script) {
        var result=new ArrayList<Map<String,Object>>();String scene="未标记场景";
        String normalized=script.startsWith("\uFEFF")?script.substring(1):script;String[] lines=normalized.replace("\r\n","\n").replace('\r','\n').split("\n",-1);
        for(int i=0;i<lines.length;i++) {
            String line=trim(lines[i]);if(line.isEmpty()||EMPTY_HEADING.matcher(line).matches())continue;
            var heading=SCENE.matcher(HEADING_PREFIX.matcher(line).replaceFirst(""));if(heading.matches()){for(int j=1;j<=4;j++)if(heading.group(j)!=null){scene=trim(heading.group(j));break;}continue;}
            if(DEFINITIONS.matcher(line).matches())continue;
            var spoken=DIALOGUE.matcher(line);String speaker=null,text=line;boolean dialogue=false;
            if(spoken.matches()){speaker=trim(spoken.group(1));dialogue=!speaker.isEmpty()&&!RESERVED.matcher(speaker).matches()&&!trim(spoken.group(2)).isEmpty();if(dialogue)text=spoken.group(2);}
            if(!dialogue){var action=ACTION.matcher(line);if(action.matches())text=action.group(1);speaker=null;}
            var beat=new LinkedHashMap<String,Object>();beat.put("id","beat-"+(i+1));beat.put("kind",dialogue?"dialogue":"action");beat.put("text",text);beat.put("sceneName",scene);if(speaker!=null)beat.put("speaker",speaker);result.add(beat);
        }
        return result;
    }

    /** DETAIL fills blanks; REFINE is an explicit selected patch. Neither can replace authored prompt/links/media. */
    static Map<String,Object> preserveDetail(Map<?,?> proposal,Map<?,?> target,Map<String,Object> source) {
        var copy=new LinkedHashMap<String,Object>();proposal.forEach((key,value)->copy.put(String.valueOf(key),value));
        if(enabled(source)&&"STORYBOARD_DETAIL".equals(map(source.get(CONTEXT)).get("operation"))) {
            for(String field:AUTHOR_FIELDS) {
                Object current=target.get(field.equals("scene")?"sceneName":field);
                if(current instanceof String text&&!text.isBlank()||current instanceof List<?> list&&!list.isEmpty()||current instanceof Map<?,?> map&&!map.isEmpty())copy.put(field,current);
            }
            if(target.get("durationSeconds")!=null)copy.put("durationSeconds",target.get("durationSeconds"));
        }
        return copy;
    }

    static void enrich(String operation,Map<String,Object> source,List<Map<String,Object>> normalized,List<?> raw,Map<String,Object> result) {
        if(!enabled(source))return;
        var context=map(source.get(CONTEXT));var registry=assets(source);var diagnostics=new ArrayList<Map<String,Object>>();
        if(!Boolean.TRUE.equals(context.get("videoCapabilityKnown")))diagnostic(diagnostics,"VIDEO_CAPABILITY_UNKNOWN","warning",null,"视频模型时长能力尚未配置；本次只规划，生成时仍须校验实际模型");
        if("PLAN".equals(context.get("stage")))diagnostic(diagnostics,"PLANNING_ONLY","info",null,"当前结果是拆镜规划，摄影细节仍可逐镜细化");
        var targets=new LinkedHashMap<String,Map<?,?>>();if(source.get("targetShots") instanceof List<?> list)for(Object item:list)targets.put(String.valueOf(map(item).get("id")),map(item));
        var byBeat=new LinkedHashMap<String,Map<?,?>>();for(Object item:list(source.get("beats")))byBeat.put(String.valueOf(map(item).get("id")),map(item));
        for(int index=0;index<normalized.size();index++) {
            var shot=normalized.get(index);var original=map(raw.get(index));var target=targets.get(shot.get("id"));
            if(target!=null)original=preserveDetail(original,target,source);
            double seconds=number(shot.get("durationSeconds"));if(seconds!=Math.rint(seconds))throw reject("兼容分镜镜长必须为整数秒，原文未缩短，候选未应用");
            var characters=strings(shot.get("characters"));var links=new java.util.LinkedHashSet<String>();
            var excluded=target==null?Set.<String>of():new HashSet<>(strings(target.get("excludedAssetIds")));
            if(target!=null)links.addAll(strings(target.get("linkedAssetIds")));
            boolean hasCharacters=registry.values().stream().anyMatch(asset->"character".equals(asset.get("kind")));
            for(String name:characters)if(find(registry,"character",name)==null) {
                boolean explicit=!name.matches("(?i)^(旁白|画外音|解说|VO|V\\.O\\.)$")&&list(source.get("beats")).stream().map(CompatibleStoryboardPolicy::map).anyMatch(beat->Objects.equals(beat.get("speaker"),name)
                        ||strings(beat.get("characters")).contains(name)&&String.valueOf(source.get("script")).contains(name));
                if(hasCharacters||!explicit)throw reject("镜头角色不属于已有设定或明确原文人物："+name);
                diagnostic(diagnostics,"CHARACTER_DEFINITION_MISSING","warning",index+1,"角色“"+name+"”尚无独立设定，未伪造素材引用");
            }
            String scene=String.valueOf(shot.get("scene"));var sceneAsset=find(registry,"scene",scene);
            boolean knownScene=sceneAsset!=null||list(source.get("beats")).stream().anyMatch(value->Objects.equals(map(value).get("sceneName"),scene));
            if(!knownScene&&"未指定场景".equals(scene)&&registry.values().stream().noneMatch(asset->"scene".equals(asset.get("kind")))
                    &&list(source.get("beats")).stream().allMatch(value->"未标记场景".equals(map(value).get("sceneName"))))knownScene=true;
            if(!knownScene)throw reject("镜头场景不属于当前剧本或设定："+scene);
            if(sceneAsset!=null)links.add((String)sceneAsset.get("id"));else diagnostic(diagnostics,"SCENE_DEFINITION_MISSING","warning",index+1,"场景“"+scene+"”尚无独立设定，未伪造素材引用");
            var props=strings(original.get("props"));
            if(target!=null&&"STORYBOARD_DETAIL".equals(operation)&&!strings(target.get("linkedAssetIds")).isEmpty())
                props=registry.values().stream().filter(asset->"prop".equals(asset.get("kind"))&&strings(target.get("linkedAssetIds")).contains(asset.get("id"))).map(asset->(String)asset.get("name")).toList();
            for(String name:props){var prop=find(registry,"prop",name);if(prop==null)throw reject("镜头物品缺少已识别设定："+name);links.add((String)prop.get("id"));}shot.put("props",props.stream().distinct().toList());
            var looks=new LinkedHashMap<String,Object>();if(original.get("characterLooks") instanceof Map<?,?> map)map.forEach((key,value)->looks.put(String.valueOf(key),value));
            if(target!=null&&target.get("characterLooks") instanceof Map<?,?> manual)manual.forEach((key,value)->looks.put(String.valueOf(key),value));
            if(looks.isEmpty())for(Object value:list(shot.get("sources"))) {
                var beat=byBeat.get(String.valueOf(map(value).get("beatId")));if(beat!=null&&beat.get("characterLooks") instanceof Map<?,?> inherited)
                    inherited.forEach((key,valueLook)->{if(characters.contains(String.valueOf(key)))looks.put(String.valueOf(key),valueLook);});
            }
            for(var look:looks.entrySet()) {
                if(!characters.contains(look.getKey())||!(look.getValue() instanceof String name))throw reject("角色造型关联不得删除或更换其主角色");
                var character=find(registry,"character",look.getKey());var variant=find(registry,"character",name);
                if(character==null||variant==null||!family(registry,character).equals(family(registry,variant)))throw reject("造型“"+name+"”不属于角色“"+look.getKey()+"”的身份");links.add((String)variant.get("id"));
            }
            for(var link:links)if(!registry.containsKey(link))throw reject("原镜头手工素材关联已失效，请先核对设定");
            links.removeAll(excluded);shot.put("characterLooks",looks);shot.put("linkedAssetIds",List.copyOf(links));
            if(!"PLAN".equals(context.get("stage"))&&List.of("shotSize","camera","cameraPosition").stream().anyMatch(field->!shot.containsKey(field)))
                diagnostic(diagnostics,"CAMERA_UNSPECIFIED","warning",index+1,"当前镜头仍有未填写的摄影字段，可继续细化；未写入占位作者内容");
            validateTimeline(shot,byBeat,index+1);
        }
        if(Integer.valueOf(1).equals(context.get(CONTINUOUS_OPENINGS))&&"STORYBOARD".equals(operation))
            alignContinuousOpenings(normalized,byBeat,diagnostics);
        for(int index=0;index<normalized.size();index++) {
            var shot=normalized.get(index);if(!"continue".equals(shot.get("transition")))continue;
            Map<?,?> previous=CreationStudioAiService.refinement(operation)?previousAuthoring(source,shot,normalized):index==0?null:normalized.get(index-1);
            if(previous==null||!continuous(previous,shot)) {shot.put("transition","rebuild");diagnostic(diagnostics,"CONTINUITY_RESET","warning",index+1,"场景、角色造型或机位发生变化，已改为独立首帧，未强行续接前镜末帧");}
        }
        balanceDuration(operation,source,normalized,byBeat,diagnostics,result);
        result.put("compatibility",metadata(source));result.put("provenance",Map.of("origin","VIMIX_COMPAT","version",1,"operation",operation,"stage",context.get("stage")));result.put("diagnostics",diagnostics);
    }

    /** New boards preserve the opening of a continuous shot across runtime clip boundaries. */
    private static void alignContinuousOpenings(List<Map<String,Object>> shots,Map<String,Map<?,?>> beats,
                                                List<Map<String,Object>> diagnostics) {
        var order=new ArrayList<>(beats.keySet());
        for(int index=1;index<shots.size();index++) {
            var previous=shots.get(index-1);var current=shots.get(index);
            String scene=String.valueOf(previous.get("scene"));
            if(!Objects.equals(scene,current.get("scene"))||Set.of("未标记场景","未指定场景").contains(scene)
                    ||!Objects.equals(previous.get("episodeId"),current.get("episodeId"))
                    ||strings(previous.get("characters")).isEmpty()
                    ||!new HashSet<>(strings(previous.get("characters"))).equals(new HashSet<>(strings(current.get("characters"))))
                    ||!Objects.equals(previous.get("characterLooks"),current.get("characterLooks")))continue;
            if(!seamSource(previous,current,scene,beats,order))continue;
            if(!(previous.get("endState") instanceof String state)||state.isBlank()
                    ||!(previous.get("cameraPosition") instanceof String position)||position.isBlank()||"待细化".equals(position)
                    ||!(previous.get("shotSize") instanceof String size)||size.isBlank()||"待细化".equals(size))continue;
            if("continue".equals(current.get("transition"))&&state.equals(current.get("startState"))
                    &&position.equals(current.get("cameraPosition"))&&size.equals(current.get("shotSize")))continue;
            var aligned=new LinkedHashMap<>(current);
            aligned.put("transition","continue");
            aligned.put("startState",state);
            aligned.put("cameraPosition",position);
            aligned.put("shotSize",size);
            aligned.put("firstFramePrompt","从前镜结束画面接续。景别："+size+"。机位："+position+"。画面状态："+state);
            if(!continuous(previous,aligned))continue;
            shots.set(index,aligned);
            diagnostic(diagnostics,"CONTINUITY_OPENING_ALIGNED","info",index+1,
                    "原文在同一场连续，已对齐前镜末态和本镜开场机位，视频制作时优先使用实际末帧");
        }
    }

    private static boolean seamSource(Map<?,?> previous,Map<?,?> current,String scene,Map<String,Map<?,?>> beats,List<String> order) {
        var left=map(list(previous.get("sources")).getLast());
        var right=map(list(current.get("sources")).getFirst());
        String leftId=String.valueOf(left.get("beatId")),rightId=String.valueOf(right.get("beatId"));
        var before=beats.get(leftId);var after=beats.get(rightId);
        if(before==null||after==null||!scene.equals(before.get("sceneName"))||!scene.equals(after.get("sceneName"))
                ||AUTHORED_CUT.matcher(String.valueOf(before.get("text"))).find()
                ||AUTHORED_CUT.matcher(String.valueOf(after.get("text"))).find())return false;
        if(leftId.equals(rightId))return number(left.get("end"))==number(right.get("start"));
        int previousOrder=order.indexOf(leftId);
        return previousOrder>=0&&previousOrder+1<order.size()&&order.get(previousOrder+1).equals(rightId)
                &&"dialogue".equals(before.get("kind"))&&"dialogue".equals(after.get("kind"))
                &&!Objects.equals(before.get("speaker"),after.get("speaker"))
                &&strings(previous.get("characters")).contains(before.get("speaker"))
                &&strings(current.get("characters")).contains(after.get("speaker"))
                &&number(left.get("end"))==String.valueOf(before.get("text")).length()&&number(right.get("start"))==0;
    }

    private static void validateTimeline(Map<?,?> shot,Map<String,Map<?,?>> byBeat,int shotNo) {
        double previousTime=0;
        for(Object value:list(shot.get("sources"))) {
            var piece=map(value);var beat=byBeat.get(String.valueOf(piece.get("beatId")));if(beat==null)throw reject("镜头原文段落缺失");
            double begin=number(piece.get("startSeconds")),finish=number(piece.get("endSeconds"));
            if(begin!=previousTime||finish<=begin)throw reject("第"+shotNo+"镜时间轴必须连续且从0开始，不能留下未安排的空段");
            previousTime=finish;
            if("dialogue".equals(beat.get("kind"))) {
                int start=((Number)piece.get("start")).intValue(),end=((Number)piece.get("end")).intValue();
                long required=speechTicks(sourceText(beat,piece));
                if(required>Math.round((finish-begin)*10))throw resultFailure("STORYBOARD_DIALOGUE_CAPACITY",shotNo,
                        "第"+shotNo+"镜原对白超出时间容量："+sourceLabel(piece.get("beatId"))+"原文区间["+start+","+end+")最低需要"+display(required/10.0)
                        +"秒，当前时码["+display(begin)+","+display(finish)+"]仅安排"+display(finish-begin)+"秒；不能压缩或删改台词，请重新编排");
            }
        }
        if(previousTime!=number(shot.get("durationSeconds")))throw reject("第"+shotNo+"镜时间轴末段必须覆盖完整镜长");
    }

    /** Adjust only a small, fully allocatable timing difference in an otherwise validated full draft. */
    private static void balanceDuration(String operation,Map<String,Object> source,List<Map<String,Object>> shots,
                                        Map<String,Map<?,?>> byBeat,List<Map<String,Object>> diagnostics,Map<String,Object> result) {
        if(CreationStudioAiService.targeted(operation)||StudioVideoPrompt.enabled(source)||hasAuthoredClock(source))return;
        Double target=StudioTargetDuration.resolve(source);
        if(target==null||target!=Math.rint(target))return;
        int original=shots.stream().mapToInt(shot->(int)number(shot.get("durationSeconds"))).sum();
        int change=target.intValue()-original,steps=Math.abs(change);
        if(steps==0||steps>3||steps*10>target)return;
        var context=map(source.get(CONTEXT));
        int max=30;
        if(context.get("maxShotDurationSeconds") instanceof Number clipLimit)max=Math.min(max,clipLimit.intValue());
        if(source.get("storyboardVideoLimitSeconds") instanceof Number clipLimit)max=Math.min(max,clipLimit.intValue());
        var candidates=new ArrayList<Retiming>();
        for(int index=0;index<shots.size();index++) {
            var shot=shots.get(index);double seconds=number(shot.get("durationSeconds"));
            int delta=Integer.signum(change);
            if(seconds+delta<1||seconds+delta>max||hasShotClock(shot,false))continue;
            var spans=new ArrayList<TimedSource>();boolean timedSource=false;
            for(Object value:list(shot.get("sources"))) {
                var piece=map(value);var beat=byBeat.get(String.valueOf(piece.get("beatId")));
                if(TIMECODE.matcher((String)beat.get("text")).find()){timedSource=true;break;}
                BigDecimal duration=BigDecimal.valueOf(number(piece.get("endSeconds"))).subtract(BigDecimal.valueOf(number(piece.get("startSeconds"))));
                spans.add(new TimedSource(piece,duration,sourceText(beat,piece),"dialogue".equals(beat.get("kind"))));
            }
            if(timedSource)continue;
            var adjusted=retimeShot(shot,spans,delta,index);
            if(adjusted==null)continue;
            try {validateTimeline(adjusted.shot(),byBeat,index+1);}
            catch(BusinessException insufficientPrecision){continue;}
            candidates.add(adjusted);
        }
        if(candidates.size()<steps)return;
        candidates.sort(Comparator.comparing(Retiming::cost)
                .thenComparing(candidate->candidate.index()==0||candidate.index()==shots.size()-1)
                .thenComparingInt(Retiming::actionClauses).thenComparingInt(Retiming::index));
        var used=candidates.subList(0,steps);
        for(var candidate:used)shots.set(candidate.index(),candidate.shot());
        String indices=used.stream().map(Retiming::index).sorted().map(index->String.valueOf(index+1)).collect(java.util.stream.Collectors.joining("、"));
        String message="已自动适配目标时长。分镜由"+original+"秒调整为"+target.intValue()+"秒，第"+indices+"镜"+(steps>1?"各":"")
                +(change<0?"缩短":"延长镜尾")+"1秒，保留原文和镜头顺序";
        diagnostic(diagnostics,"STORYBOARD_DURATION_BALANCED","info",steps==1?used.getFirst().index()+1:null,message);
        var previousWarnings=list(result.get("warnings"));
        var warnings=new ArrayList<Object>();warnings.add(message);warnings.addAll(previousWarnings.subList(0,Math.min(49,previousWarnings.size())));
        result.put("warnings",warnings);
    }

    private static boolean hasAuthoredClock(Map<String,Object> source) {
        String script=String.valueOf(source.get("script"));
        if(script.lines().map(CompatibleStoryboardPolicy::trim).map(line->HEADING_PREFIX.matcher(line).replaceFirst(""))
                .anyMatch(line->TIMECODE.matcher(line).find()&&(CLOCK_LABEL.matcher(line).find()||SCENE.matcher(line).matches())))return true;
        return list(source.get("shots")).stream().map(CompatibleStoryboardPolicy::map).anyMatch(shot->hasShotClock(shot,true));
    }

    private static boolean hasShotClock(Map<?,?> shot,boolean saved) {
        for(String field:AUTHOR_FIELDS) {
            if(!(shot.get(field) instanceof String text))continue;
            if(saved&&"visual".equals(field)&&text.endsWith(EXTENSION_CUE))text=text.substring(0,text.length()-EXTENSION_CUE.length());
            var clocks=TIMECODE.matcher(text);
            while(clocks.find())if(!"firstFramePrompt".equals(field)||!STATIC_ZERO_TIMECODE.matcher(clocks.group()).matches())return true;
        }
        boolean generatedBody=shot.get("videoPromptSourceKey") instanceof String key&&GENERATED_BODY_KEY.matcher(key).matches();
        return shot.get("prompt") instanceof String prompt&&TIMECODE.matcher(prompt).find()
                ||shot.get("promptOverride") instanceof String override&&TIMECODE.matcher(override).find()
                ||!generatedBody&&shot.get("videoPrompt") instanceof String body&&TIMECODE.matcher(body).find();
    }

    private record TimedSource(Map<?,?> piece,BigDecimal duration,String text,boolean dialogue) {
        int clauses(){return (int)ACTION_CLAUSE.splitAsStream(text).filter(clause->!clause.isBlank()).count();}
    }

    private record Retiming(int index,Map<String,Object> shot,BigDecimal cost,int actionClauses) { }

    private static Retiming retimeShot(Map<String,Object> shot,List<TimedSource> spans,int delta,int index) {
        var durations=new ArrayList<>(spans.stream().map(TimedSource::duration).toList());
        BigDecimal cost;
        if(delta>0) {
            // Keep the final source interval and state in place, with one extra second before the cut.
            if(((String)shot.get("visual")).length()+EXTENSION_CUE.length()>1000)return null;
            int last=durations.size()-1;
            durations.set(last,durations.get(last).add(BigDecimal.ONE));
            cost=spans.getLast().dialogue()?BigDecimal.ONE:BigDecimal.ZERO;
        } else {
            BigDecimal remaining=BigDecimal.ONE;
            for(int i=0;i<spans.size()&&remaining.signum()>0;i++) {
                var span=spans.get(i);
                if(!span.dialogue())continue;
                // Retain the slower 3.8 characters/s authoring pace and its existing pause.
                long naturalTicks=(long)Math.ceil((spokenCharacterCount(span.text())/3.8+0.3)*10-1e-8);
                BigDecimal slack=span.duration().subtract(BigDecimal.valueOf(naturalTicks,1)).max(BigDecimal.ZERO);
                remaining=subtract(durations,i,remaining,slack);
            }
            cost=remaining;
            var actionOrder=new ArrayList<Integer>();
            for(int i=0;i<spans.size();i++) {
                var span=spans.get(i);
                if(!span.dialogue()&&!span.text().isBlank()&&span.duration().compareTo(BigDecimal.TWO)>=0)actionOrder.add(i);
            }
            actionOrder.sort(Comparator.comparingInt(i->spans.get(i).clauses()));
            for(int i:actionOrder) {
                if(remaining.signum()==0)break;
                var span=spans.get(i);
                BigDecimal floor=MIN_ACTION.max(CLAUSE_SECONDS.multiply(BigDecimal.valueOf(span.clauses())));
                BigDecimal slack=span.duration().subtract(floor).min(span.duration().multiply(ACTION_FRACTION)).max(BigDecimal.ZERO);
                remaining=subtract(durations,i,remaining,slack);
            }
            if(remaining.signum()!=0)return null;
        }
        BigDecimal cursor=BigDecimal.ZERO;
        var retimed=new ArrayList<Map<String,Object>>();
        for(int i=0;i<spans.size();i++) {
            var piece=spans.get(i).piece();BigDecimal finish=cursor.add(durations.get(i));
            retimed.add(Map.of("beatId",piece.get("beatId"),"start",piece.get("start"),"end",piece.get("end"),
                    "startSeconds",cursor.doubleValue(),"endSeconds",finish.doubleValue()));
            cursor=finish;
        }
        var corrected=new LinkedHashMap<>(shot);
        corrected.put("durationSeconds",number(shot.get("durationSeconds"))+delta);corrected.put("sources",retimed);
        if(delta>0)corrected.put("visual",shot.get("visual")+EXTENSION_CUE);
        int clauses=spans.stream().filter(span->!span.dialogue()).mapToInt(TimedSource::clauses).sum();
        return new Retiming(index,corrected,cost,clauses);
    }

    private static BigDecimal subtract(List<BigDecimal> durations,int index,BigDecimal remaining,BigDecimal slack) {
        BigDecimal cut=remaining.min(slack);
        durations.set(index,durations.get(index).subtract(cut));
        return remaining.subtract(cut);
    }

    private static String sourceText(Map<?,?> beat,Map<?,?> piece) {
        String text=(String)beat.get("text");
        return text.substring(((Number)piece.get("start")).intValue(),((Number)piece.get("end")).intValue());
    }
    static Map<String,Object> failure(Map<String,Object> source,String raw,String message) {
        return failure(source,raw,resultFailure("STORYBOARD_VALIDATION",null,message));
    }
    static Map<String,Object> failure(Map<String,Object> source,String raw,RuntimeException cause) {
        var result=new LinkedHashMap<String,Object>();result.put("compatibility",metadata(source));
        diagnosticFields(result,raw,cause);
        String retained=raw==null?"":raw;boolean truncated=retained.length()>1_000_000;
        if(truncated){retained=retained.substring(0,1_000_000);if(Character.isHighSurrogate(retained.charAt(retained.length()-1)))retained=retained.substring(0,retained.length()-1);}
        result.put("modelResponse",retained);result.put("modelResponseTruncated",truncated);return result;
    }
    private static void diagnosticFields(Map<String,Object> result,String raw,RuntimeException cause) {
        ResultFailure controlled=cause instanceof ResultFailure safe?safe:resultFailure("STORYBOARD_STRUCTURE",null,"模型结果未通过结构或原文校验，原始回复已保留");
        var error=new LinkedHashMap<String,Object>();error.put("code","COMPATIBLE_STORYBOARD_INVALID");error.put("reasonCode",controlled.reasonCode);
        error.put("severity","error");error.put("message",controlled.getMessage());if(controlled.shot!=null)error.put("shot",controlled.shot);
        var diagnostics=new ArrayList<Map<String,Object>>();diagnostics.add(error);
        var warnings=modelWarnings(raw);for(String warning:warnings)diagnostics.add(Map.of("code","MODEL_TIMING_WARNING","severity","warning","message",warning));
        result.put("diagnostics",diagnostics);result.put("warnings",warnings);result.put("diagnosticVersion",1);result.put("diagnosticOrigin",DIAGNOSTIC_ORIGIN);
    }
    /** Re-evaluate a complete saved receipt for display only; never repair a candidate, call a model, or write history. */
    static void diagnose(String operation,String sourceJson,Map<String,Object> retained) {
        if(!Boolean.FALSE.equals(retained.get("modelResponseTruncated"))||!(retained.get("modelResponse") instanceof String raw)||raw.isBlank()||raw.length()>1_000_000)return;
        try {CreationStudioAiResult.validate(DIAGNOSTIC_JSON,operation,sourceJson,raw);}
        catch(RuntimeException invalid){diagnosticFields(retained,raw,invalid);}
    }
    static String diagnosticMessage(Map<String,Object> result) {
        if(result==null||!Objects.equals(result.get("diagnosticVersion"),1)||!DIAGNOSTIC_ORIGIN.equals(result.get("diagnosticOrigin"))
                ||!(result.get("diagnostics") instanceof List<?> diagnostics))return null;
        for(Object item:diagnostics)if(item instanceof Map<?,?> value&&"COMPATIBLE_STORYBOARD_INVALID".equals(value.get("code"))&&"error".equals(value.get("severity"))
                &&value.get("message") instanceof String message&&safeMessage(message,1000))return message;
        return null;
    }
    private static List<String> modelWarnings(String raw) {
        if(raw==null||raw.isBlank()||raw.length()>1_000_000)return List.of();
        try {var object=DIAGNOSTIC_JSON.readValue(raw.strip(),RESULT_MAP);return safeWarnings(object.get("warnings"));}
        catch(RuntimeException invalid){return List.of();}
    }
    private static List<String> safeWarnings(Object value) {
        if(!(value instanceof List<?> warnings)||warnings.size()>50)return List.of();
        var output=new ArrayList<String>();for(Object item:warnings)if(item instanceof String text&&safeMessage(text,300))output.add(text);
        return output;
    }
    private static boolean safeMessage(String text,int max) {
        return !text.isBlank()&&text.length()<=max&&!Pattern.compile("(?i)https?://|data:|bearer\\s|authorization|api[_ -]?key|access[_ -]?token").matcher(text).find()
                &&text.codePoints().noneMatch(c->c<32||c==127);
    }
    static ResultFailure emptyResult(Object warnings) {
        for(String warning:safeWarnings(warnings))if((warning.contains("时长")||warning.contains("秒"))
                &&List.of("冲突","无法","不足","不能","增加","超出","更长").stream().anyMatch(warning::contains))
            return resultFailure("STORYBOARD_EMPTY_TIMING_CONFLICT",null,"模型未返回分镜，已报告时长冲突。模型说明："+warning);
        return resultFailure("STORYBOARD_EMPTY",null,"模型未返回任何分镜，原始回复已保留；本次没有可应用的镜头");
    }
    static String sourceLabel(Object value) {return value instanceof String id&&id.matches("[A-Za-z0-9_-]{1,100}")?id:"原文段落";}
    static String display(double value){return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();}
    static final class ResultFailure extends BusinessException {
        final String reasonCode;final Integer shot;
        ResultFailure(String reasonCode,Integer shot,String message){super(ErrorCode.BAD_REQUEST,message);this.reasonCode=reasonCode;this.shot=shot;}
    }
    static ResultFailure resultFailure(String code,Integer shot,String message){return new ResultFailure(code,shot,message);}
    static Map<String,Object> metadata(Map<String,Object> source) {
        var result=new LinkedHashMap<String,Object>();map(source.get(CONTEXT)).forEach((key,value)->result.put(String.valueOf(key),value));result.remove("speechCharactersPerSecond");
        var scope=new LinkedHashMap<String,Object>();scope.put("assets",source.getOrDefault("assets",List.of()));scope.put("settings",source.getOrDefault("settings",Map.of()));scope.put("shots",source.getOrDefault("shots",List.of()));
        Double target=StudioTargetDuration.resolve(source);if(target!=null)scope.put("targetDurationSeconds",target);
        result.put("sourceScope",scope);return result;
    }
    private static Map<?,?> previousAuthoring(Map<String,Object> source,Map<?,?> shot,List<Map<String,Object>> normalized) {
        if(shot.get("id")==null)return null;var existing=list(source.getOrDefault("shots",List.of()));
        for(int i=1;i<existing.size();i++)if(Objects.equals(map(existing.get(i)).get("id"),shot.get("id"))) {
            var previous=map(existing.get(i-1));for(var candidate:normalized)if(Objects.equals(candidate.get("id"),previous.get("id")))return candidate;return previous;
        }return null;
    }
    private static boolean continuous(Map<?,?> before,Map<?,?> next) {
        Object scene=before.containsKey("scene")?before.get("scene"):before.get("sceneName");
        return Objects.equals(scene,next.get("scene"))&&new HashSet<>(strings(before.get("characters"))).equals(new HashSet<>(strings(next.get("characters"))))
                &&Objects.equals(before.getOrDefault("characterLooks",null),next.getOrDefault("characterLooks",null))
                &&Objects.equals(before.get("shotSize"),next.get("shotSize"))&&Objects.equals(before.get("cameraPosition"),next.get("cameraPosition"))
                &&!String.valueOf(next.get("visual")).matches("(?s).*(次日|翌日|第二天|多年后|闪回|换场|换装|切换机位|跳切).*");
    }
    private static LinkedHashMap<String,Map<?,?>> assets(Map<String,Object> source) {
        var byId=new LinkedHashMap<String,Map<?,?>>();var names=new HashSet<String>();
        for(Object item:list(source.getOrDefault("assets",List.of()))) {var asset=map(item);String id=string(asset.get("id")),kind=string(asset.get("kind")),name=string(asset.get("name"));
            if(!Set.of("character","scene","prop").contains(kind)||byId.put(id,asset)!=null||!names.add(kind+":"+name))throw reject("设定编号或同类型名称重复，无法精确关联镜头");}
        for(var asset:byId.values())if(asset.get("identityId")!=null)family(byId,asset);return byId;
    }
    private static String family(Map<String,Map<?,?>> assets,Map<?,?> asset) {var seen=new HashSet<String>();while(asset.get("identityId")!=null){String id=string(asset.get("id"));if(!"character".equals(asset.get("kind"))||!seen.add(id))throw reject("角色主身份关联无效或形成循环");asset=assets.get(string(asset.get("identityId")));if(asset==null||!"character".equals(asset.get("kind")))throw reject("角色主身份不存在");}return string(asset.get("id"));}
    private static Map<?,?> find(Map<String,Map<?,?>> assets,String kind,String name){return assets.values().stream().filter(asset->kind.equals(asset.get("kind"))&&name.equals(asset.get("name"))).findFirst().orElse(null);}
    private static void diagnostic(List<Map<String,Object>> target,String code,String severity,Integer shot,String message){var value=new LinkedHashMap<String,Object>();value.put("code",code);value.put("severity",severity);if(shot!=null)value.put("shot",shot);value.put("message",message);target.add(value);}
    private static Map<?,?> map(Object value){if(!(value instanceof Map<?,?> map))throw reject("兼容分镜源结构无效");return map;}
    private static List<?> list(Object value){if(value==null)return List.of();if(!(value instanceof List<?> list))throw reject("兼容分镜列表无效");return list;}
    private static List<String> strings(Object value){var output=new ArrayList<String>();for(Object item:list(value))output.add(string(item));return output;}
    private static String string(Object value){if(!(value instanceof String text)||text.isBlank())throw reject("兼容分镜名称或编号无效");return text;}
    private static double number(Object value){if(!(value instanceof Number number)||!Double.isFinite(number.doubleValue()))throw reject("兼容分镜时间无效");return number.doubleValue();}
    static long spokenCharacterCount(String value) {return value.codePoints().filter(point->{int type=Character.getType(point);return JS_WHITESPACE.indexOf(point)<0
                &&type!=Character.CONNECTOR_PUNCTUATION&&type!=Character.DASH_PUNCTUATION&&type!=Character.START_PUNCTUATION&&type!=Character.END_PUNCTUATION&&type!=Character.INITIAL_QUOTE_PUNCTUATION&&type!=Character.FINAL_QUOTE_PUNCTUATION&&type!=Character.OTHER_PUNCTUATION
                &&type!=Character.MATH_SYMBOL&&type!=Character.CURRENCY_SYMBOL&&type!=Character.MODIFIER_SYMBOL&&type!=Character.OTHER_SYMBOL;}).count();}
    static long speechTicks(String value) {return Math.max(1,(long)Math.ceil((spokenCharacterCount(value)/SPEECH_CHARACTERS_PER_SECOND+SPEECH_PAUSE_SECONDS)*10-1e-8));}
    private static String trim(String value){int first=0,last=value.length();while(first<last&&JS_WHITESPACE.indexOf(value.charAt(first))>=0)first++;while(last>first&&JS_WHITESPACE.indexOf(value.charAt(last-1))>=0)last--;return value.substring(first,last);}
    static BusinessException reject(String message){return resultFailure("STORYBOARD_VALIDATION",null,message);}
}
