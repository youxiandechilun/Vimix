package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Explicit Vimix compatibility rules, not an assertion that the original private service was recovered. */
final class CompatibleStoryboardPolicy {
    private CompatibleStoryboardPolicy() { }
    private static final String CONTEXT="compatibleStoryboardContext";
    private static final String JS_WHITESPACE="\t\n\013\f\r \u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF";
    private static final Set<String> AUTHOR_FIELDS=Set.of("title","scene","visual","firstFramePrompt","shotSize","camera","cameraPosition","characters","characterLooks","startState","endState");
    private static final Pattern SCENE=expression("^(?:【\\s*场景\\s*[：:]?\\s*(.+?)\\s*】|\\[\\s*场景\\s*[：:]?\\s*(.+?)\\s*\\]|场景(?:[一二三四五六七八九十\\d]+)?\\s*[：:]\\s*(.+)|(?:INT\\.|EXT\\.|内景|外景)\\s*[-—·：:]?\\s*(.+))$",Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
    private static final Pattern DIALOGUE=expression("^([^：:\\n]{1,24})\\s*[：:]\\s*(.*)$",0);
    private static final Pattern RESERVED=Pattern.compile("^(?:动作|画面|旁注|镜头|时间|地点|道具|人物|角色|字幕|备注|转场|音效|音乐|场景\\d*|第.+集)$");
    private static final Pattern ACTION=expression("^(?:动作|画面|旁注|镜头)\\s*[：:]\\s*(.+)$",0);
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
        context.put("stage",switch(operation){case "STORYBOARD_SPLIT"->"PLAN";case "STORYBOARD_DETAIL"->"DETAIL";case "STORYBOARD_REFINE"->"REFINE";case "STORYBOARD_REGENERATE"->"REGENERATE";default->"DIRECT";});
        context.put("planningDurationSeconds",planning);context.put("maxShotDurationSeconds",actualVideoLimit==null?30:Math.min(30,actualVideoLimit));
        context.put("videoCapabilityKnown",actualVideoLimit!=null);context.put("speechCharactersPerSecond",4.2);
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
        return selected(value,List.of("id","kind","text","speaker","sceneName","sourceOrder","episodeId","characters","characterLooks","durationSeconds"));
    }
    static Map<String,Object> providerSettings(Object value) {
        var original=map(value);var result=new LinkedHashMap<String,Object>();
        for(String field:List.of("visualStyle","durationSeconds","aspectRatio","storyboardTemplate","storyboardDensity","directorRevision"))if(original.containsKey(field))result.put(field,original.get(field));
        if(original.get("inference") instanceof Map<?,?> inference){var saved=new LinkedHashMap<String,Object>();for(String field:List.of("template","preferredDuration","stateReviewMode","timingMode","density","speechRate","promptTemplateRevision"))if(inference.containsKey(field))saved.put(field,inference.get(field));result.put("inference",saved);}
        return result;
    }
    static List<Map<String,Object>> providerShots(Object value) {
        var output=selected(value,List.of("id","order","title","sceneName","episodeId","characters","characterLooks","durationSeconds","shotSize","camera","cameraPosition","visual","firstFramePrompt","dialogue","timeline","sourceBeatIds","transition","startState","endState","prompt","promptOverride","linkedAssetIds","excludedAssetIds"));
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
            double previousTime=0;
            for(Object value:list(shot.get("sources"))) {
                var piece=map(value);var beat=byBeat.get(String.valueOf(piece.get("beatId")));if(beat==null)throw reject("镜头原文段落缺失");
                double begin=number(piece.get("startSeconds")),finish=number(piece.get("endSeconds"));
                if(begin!=previousTime||finish<=begin)throw reject("第"+(index+1)+"镜时间轴必须连续且从0开始，不能留下未安排的空段");previousTime=finish;
                if("dialogue".equals(beat.get("kind"))) {
                    String text=(String)beat.get("text");int start=((Number)piece.get("start")).intValue(),end=((Number)piece.get("end")).intValue();
                    if(speechTicks(text.substring(start,end))>Math.round((finish-begin)*10))throw reject("第"+(index+1)+"镜原对白超出时间容量，请增加镜头数量，不能压缩或删改台词");
                }
            }
            if(previousTime!=seconds)throw reject("第"+(index+1)+"镜时间轴末段必须覆盖完整镜长");
        }
        for(int index=0;index<normalized.size();index++) {
            var shot=normalized.get(index);if(!"continue".equals(shot.get("transition")))continue;
            Map<?,?> previous=CreationStudioAiService.refinement(operation)?previousAuthoring(source,shot,normalized):index==0?null:normalized.get(index-1);
            if(previous==null||!continuous(previous,shot)) {shot.put("transition","rebuild");diagnostic(diagnostics,"CONTINUITY_RESET","warning",index+1,"场景、角色造型或机位发生变化，已改为独立首帧，未强行续接前镜末帧");}
        }
        result.put("compatibility",metadata(source));result.put("provenance",Map.of("origin","VIMIX_COMPAT","version",1,"operation",operation,"stage",context.get("stage")));result.put("diagnostics",diagnostics);
    }
    static Map<String,Object> failure(Map<String,Object> source,String raw,String message) {
        var result=new LinkedHashMap<String,Object>();result.put("compatibility",metadata(source));
        result.put("diagnostics",List.of(Map.of("code","COMPATIBLE_STORYBOARD_INVALID","severity","error","message",message)));
        String retained=raw==null?"":raw;boolean truncated=retained.length()>1_000_000;
        if(truncated){retained=retained.substring(0,1_000_000);if(Character.isHighSurrogate(retained.charAt(retained.length()-1)))retained=retained.substring(0,retained.length()-1);}
        result.put("modelResponse",retained);result.put("modelResponseTruncated",truncated);return result;
    }
    private static Map<String,Object> metadata(Map<String,Object> source) {
        var result=new LinkedHashMap<String,Object>();map(source.get(CONTEXT)).forEach((key,value)->result.put(String.valueOf(key),value));result.remove("speechCharactersPerSecond");
        result.put("sourceScope",Map.of("assets",source.getOrDefault("assets",List.of()),"settings",source.getOrDefault("settings",Map.of()),"shots",source.getOrDefault("shots",List.of())));return result;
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
    static long speechTicks(String value) {long spoken=value.codePoints().filter(point->{int type=Character.getType(point);return JS_WHITESPACE.indexOf(point)<0
                &&type!=Character.CONNECTOR_PUNCTUATION&&type!=Character.DASH_PUNCTUATION&&type!=Character.START_PUNCTUATION&&type!=Character.END_PUNCTUATION&&type!=Character.INITIAL_QUOTE_PUNCTUATION&&type!=Character.FINAL_QUOTE_PUNCTUATION&&type!=Character.OTHER_PUNCTUATION
                &&type!=Character.MATH_SYMBOL&&type!=Character.CURRENCY_SYMBOL&&type!=Character.MODIFIER_SYMBOL&&type!=Character.OTHER_SYMBOL;}).count();return Math.max(1,(long)Math.ceil((spoken/4.2+0.3)*10-1e-8));}
    private static String trim(String value){int first=0,last=value.length();while(first<last&&JS_WHITESPACE.indexOf(value.charAt(first))>=0)first++;while(last>first&&JS_WHITESPACE.indexOf(value.charAt(last-1))>=0)last--;return value.substring(first,last);}
    static BusinessException reject(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
}
