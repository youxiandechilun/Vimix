package com.vimix.workbench.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Checks literal source coverage, not whether prose or a generated video fulfills its meaning. */
final class StudioVideoPrompt {
    static final int MAX_LENGTH=16000;
    private static final Pattern TIME=Pattern.compile("\\[\\s*(\\d+(?:\\.\\d+)?)\\s*[-–—]\\s*(\\d+(?:\\.\\d+)?)\\s*秒\\s*\\]");
    private static final Pattern ACTION_CUE=Pattern.compile("[(（]\\s*(\\d+(?:\\.\\d+)?)\\s*[-–—]\\s*(\\d+(?:\\.\\d+)?)\\s*秒\\s*[)）]");
    private StudioVideoPrompt() { }

    static String read(Object value,boolean required) {
        if(value==null&&!required)return null;
        if(!(value instanceof String body)||body.isBlank()||body.length()>MAX_LENGTH)
            throw CompatibleStoryboardPolicy.reject("视频导演正文需为1至16000字符，原回包保留，不会截断或用模板补写");
        return body; // Retain the exact model text, including leading/trailing whitespace and line endings.
    }
    static boolean enabled(Map<String,Object> source) {
        return CompatibleStoryboardPolicy.enabled(source)
                && source.get(CompatibleStoryboardPolicy.contextKey()) instanceof Map<?,?> context
                && Integer.valueOf(1).equals(context.get("videoPromptVersion"));
    }
    /** Build coverage evidence only from the saved editor timeline, never from the writer's reply. */
    static List<Map<String,Object>> frozenTargets(Map<String,Object> source) {
        if(!(source.get("script") instanceof String script)||!script.equals(source.get("storyboardSourceScript")))
            throw CompatibleStoryboardPolicy.reject("现有分镜对应旧剧本，请先完成当前剧本的分镜");
        if(!(source.get("targetShots") instanceof List<?> targets)||targets.isEmpty()||targets.size()>300)
            throw CompatibleStoryboardPolicy.reject("请选择1至300个已完成的分镜编写视频正文");
        var beats=new LinkedHashMap<String,Map<?,?>>();
        if(!(source.get("beats") instanceof List<?> rows)||rows.isEmpty())throw CompatibleStoryboardPolicy.reject("分镜缺少已保存的原文段落");
        for(Object value:rows){
            if(!(value instanceof Map<?,?> beat)||!(beat.get("id") instanceof String id)||!(beat.get("text") instanceof String)
                    ||beats.put(id,beat)!=null)throw CompatibleStoryboardPolicy.reject("分镜原文段落无效或重复");
        }
        var output=new ArrayList<Map<String,Object>>();var ids=new java.util.HashSet<String>();
        for(Object value:targets){
            if(!(value instanceof Map<?,?> target)||!(target.get("id") instanceof String id)||id.isBlank()||id.length()>100||!ids.add(id))
                throw CompatibleStoryboardPolicy.reject("待编写视频正文的镜头编号无效或重复");
            double duration=numeric(target.get("durationSeconds"),1,30);if(duration!=Math.rint(duration))throw CompatibleStoryboardPolicy.reject("分镜视频时长需为整数秒");
            if(!(target.get("timeline") instanceof List<?> timeline)||timeline.isEmpty()||timeline.size()>1000)
                throw CompatibleStoryboardPolicy.reject("待编写视频正文的分镜缺少完整时间轴");
            var sources=new ArrayList<Map<String,Object>>();long previous=0;
            for(Object item:timeline){
                if(!(item instanceof Map<?,?> part)||!(part.get("sourceBeatId") instanceof String beatId)||!beats.containsKey(beatId))
                    throw CompatibleStoryboardPolicy.reject("待编写视频正文的镜头缺少有效原文关联");
                var beat=beats.get(beatId);String original=(String)beat.get("text");
                double rawStart=numeric(part.get("sourceStart"),0,original.length()),rawEnd=numeric(part.get("sourceEnd"),0,original.length());
                int start=(int)rawStart,end=(int)rawEnd;
                boolean continuation="action".equals(beat.get("kind"))&&Boolean.TRUE.equals(part.get("actionContinuation"))&&start==original.length()&&end==start;
                if(rawStart!=start||rawEnd!=end||end<=start&&!continuation||splits(original,start)||splits(original,end))
                    throw CompatibleStoryboardPolicy.reject("分镜原文区间无效，不能改写、遗漏原句或拆开Unicode字符");
                double begin=numeric(part.get("startSeconds"),0,duration),finish=numeric(part.get("endSeconds"),0,duration);
                if(Math.round(begin*1000)!=previous||finish<=begin)throw CompatibleStoryboardPolicy.reject("分镜时间轴须连续从0秒覆盖到镜末");previous=Math.round(finish*1000);
                String quote=original.substring(start,end);
                if("dialogue".equals(beat.get("kind"))){
                    if(!(beat.get("speaker") instanceof String speaker)||speaker.isBlank()
                            ||part.containsKey("speaker")&&!speaker.equals(part.get("speaker"))
                            ||part.containsKey("dialogue")&&!quote.equals(part.get("dialogue")))
                        throw CompatibleStoryboardPolicy.reject("冻结分镜的对白或说话人与原文不符，请先核对分镜");
                }else if(!continuation&&part.containsKey("action")&&!quote.equals(part.get("action")))
                    throw CompatibleStoryboardPolicy.reject("冻结分镜的动作原文不符，请先核对分镜");
                sources.add(Map.of("beatId",beatId,"start",start,"end",end,"startSeconds",begin,"endSeconds",finish));
            }
            if(previous!=Math.round(duration*1000))throw CompatibleStoryboardPolicy.reject("分镜时间轴未覆盖镜末，不能由正文编写补改结构");
            Object characters=target.containsKey("characters")?target.get("characters"):List.of();
            if(!(characters instanceof List<?> people)||people.size()>100||people.stream().anyMatch(person->!(person instanceof String name)||name.isBlank()||name.length()>100))
                throw CompatibleStoryboardPolicy.reject("冻结分镜的角色列表无效");
            var frozen=new LinkedHashMap<String,Object>();frozen.put("id",id);frozen.put("characters",characters);frozen.put("durationSeconds",duration);frozen.put("sources",sources);output.add(frozen);
        }
        return output;
    }
    static List<Map<String,Object>> result(Map<String,Object> source,Object proposed) {
        if(!enabled(source))throw CompatibleStoryboardPolicy.reject("视频正文任务缺少冻结版本，原回包保留");
        var frozen=frozenTargets(source);
        var authoredTargets=(List<?>)source.get("targetShots");
        boolean hasFrameDecisions=StudioFirstFrameDecision.required(source);
        var fields=hasFrameDecisions?Set.of("id","videoPrompt","firstFrameDecision"):Set.of("id","videoPrompt");
        var allowedModes=hasFrameDecisions?StudioFirstFrameDecision.allowedForTargets(source):Map.<Object,List<String>>of();
        if(!(proposed instanceof List<?> replies)||replies.size()!=frozen.size())throw CompatibleStoryboardPolicy.reject("视频正文结果必须覆盖全部选中镜头");
        var output=new ArrayList<Map<String,Object>>();var checked=new ArrayList<Map<String,Object>>();
        for(int index=0;index<replies.size();index++){
            if(!(replies.get(index) instanceof Map<?,?> reply)||!reply.keySet().equals(fields)
                    ||!frozen.get(index).get("id").equals(reply.get("id")))
                throw CompatibleStoryboardPolicy.reject("视频正文只能按冻结顺序返回原镜头id与本次要求的正文和首帧决策，不能修改镜头结构");
            String body=read(reply.get("videoPrompt"),true);var shot=new LinkedHashMap<>(frozen.get(index));shot.put("videoPrompt",body);checked.add(shot);
            var resultShot=new LinkedHashMap<String,Object>();
            Object id=frozen.get(index).get("id");resultShot.put("id",id);resultShot.put("videoPrompt",body);
            if(hasFrameDecisions) {
                var allowed=allowedModes.get(id);
                var decision=StudioFirstFrameDecision.validate(reply.get("firstFrameDecision"),allowed,index+1);
                resultShot.put("firstFrameDecision",StudioFirstFrameDecision.reuseCompatibleTail(decision,allowed,(Map<?,?>)authoredTargets.get(index)));
            }
            output.add(resultShot);
        }
        validate("VIDEO_PROMPT",source,checked);return output;
    }
    private static double numeric(Object value,double min,double max){
        if(!(value instanceof Number number)||!Double.isFinite(number.doubleValue())||number.doubleValue()<min||number.doubleValue()>max)
            throw CompatibleStoryboardPolicy.reject("冻结分镜的时长或原文区间无效");return number.doubleValue();
    }
    private static boolean splits(String value,int at){return at>0&&at<value.length()&&Character.isHighSurrogate(value.charAt(at-1))&&Character.isLowSurrogate(value.charAt(at));}
    static void validate(String operation,Map<String,Object> source,List<Map<String,Object>> shots) {
        if(!enabled(source))return;
        Object actionCueVersion="VIDEO_PROMPT".equals(operation)
                &&source.get(CompatibleStoryboardPolicy.contextKey()) instanceof Map<?,?> context ? context.get("actionCueVersion") : null;
        boolean fixedCueCount=Integer.valueOf(1).equals(actionCueVersion);
        boolean adaptiveCues=Integer.valueOf(2).equals(actionCueVersion);
        var beats=new LinkedHashMap<String,Map<?,?>>();
        if(source.get("beats") instanceof List<?> rows)for(Object value:rows)if(value instanceof Map<?,?> beat&&beat.get("id") instanceof String id)beats.put(id,beat);
        for(int index=0;index<shots.size();index++) {
            var shot=shots.get(index);String body=read(shot.get("videoPrompt"),!"STORYBOARD_SPLIT".equals(operation));
            if(body==null)continue;
            String label="第"+(index+1)+"镜视频导演正文";
            if(!(shot.get("sources") instanceof List<?> sources))throw CompatibleStoryboardPolicy.reject(label+"缺少有效原文区间");
            var quoted=quotedOriginals(body,sources,beats);
            var markers=new ArrayList<Marker>();var matcher=TIME.matcher(body);
            while(matcher.find()){
                int at=matcher.start();if(quoted.stream().anyMatch(range->at>=range.begin()&&at<range.end()))continue;
                markers.add(new Marker(ticks(matcher.group(1)),ticks(matcher.group(2)),matcher.start(),matcher.end()));
            }
            if(sources.size()!=markers.size())
                throw CompatibleStoryboardPolicy.reject(label+"需按sources逐段写明[开始–结束秒]，不能遗漏、合并或增加时段；原回包保留");
            for(int part=0;part<sources.size();part++) {
                if(!(sources.get(part) instanceof Map<?,?> piece))throw CompatibleStoryboardPolicy.reject(label+"缺少有效原文区间");
                var marker=markers.get(part);
                if(!(piece.get("startSeconds") instanceof Number begin)||!(piece.get("endSeconds") instanceof Number end)
                        ||marker.begin()!=Math.round(begin.doubleValue()*1000)||marker.end()!=Math.round(end.doubleValue()*1000))
                    throw CompatibleStoryboardPolicy.reject(label+"的第"+(part+1)+"段时码与sources不符；原回包保留");
                var beat=beats.get(String.valueOf(piece.get("beatId")));
                if(beat==null)throw CompatibleStoryboardPolicy.reject(label+"的原文段落不存在");
                String section=body.substring(marker.after(),part+1<markers.size()?markers.get(part+1).before():body.length());
                if(!"dialogue".equals(beat.get("kind"))){
                    if(fixedCueCount||adaptiveCues)validateActionCues(section,marker,label+"的第"+(part+1)+"段",shot.get("characters"),fixedCueCount);
                    continue;
                }
                String original=((String)beat.get("text")).substring(((Number)piece.get("start")).intValue(),((Number)piece.get("end")).intValue());
                String speaker=beat.get("speaker") instanceof String value?value:"";
                int speakerAt=speaker.isBlank()?-1:section.indexOf(speaker);
                if(speakerAt<0||section.indexOf(original,speakerAt+speaker.length())<0)
                    throw CompatibleStoryboardPolicy.reject(label+"的第"+(part+1)+"段缺少原说话人或逐字原句，须先写说话人再写原句；原回包保留");
            }
            if(shot.get("characters") instanceof List<?> characters)for(Object person:characters)
                if(person instanceof String name&&!body.contains(name))throw CompatibleStoryboardPolicy.reject(label+"遗漏本镜角色“"+name+"”；原回包保留");
        }
    }
    /** The outer timeline is frozen. Subdivision only makes the director's action plan explicit. */
    private static void validateActionCues(String section,Marker parent,String label,Object characters,boolean fixedCueCount) {
        if(section.isBlank())throw CompatibleStoryboardPolicy.reject(label+"缺少动作或持续画面描述；原回包保留");
        var cues=new ArrayList<Marker>();var matcher=ACTION_CUE.matcher(section);
        while(matcher.find())cues.add(new Marker(ticks(matcher.group(1)),ticks(matcher.group(2)),matcher.start(),matcher.end()));
        if(cues.isEmpty()&&(!fixedCueCount||parent.end()-parent.begin()<3000)){
            if(!fixedCueCount&&!hasActionDescription(section,characters))
                throw CompatibleStoryboardPolicy.reject(label+"缺少动作或持续画面描述；原回包保留");
            return;
        }
        if(fixedCueCount&&cues.size()<2)throw CompatibleStoryboardPolicy.reject(label+"需至少两个连续的圆括号动作拍点，如（0–1秒）；原回包保留");
        long next=parent.begin();
        for(int index=0;index<cues.size();index++){
            var cue=cues.get(index);
            if(cue.begin()!=next||cue.end()<=cue.begin()||cue.end()>parent.end())
                throw CompatibleStoryboardPolicy.reject(label+"的动作拍点须连续且位于本段时码内；原回包保留");
            String description=section.substring(cue.after(),index+1<cues.size()?cues.get(index+1).before():section.length());
            if(fixedCueCount?description.isBlank():!hasActionDescription(description,characters))
                throw CompatibleStoryboardPolicy.reject(label+"的第"+(index+1)+"个动作拍点缺少动作描述；原回包保留");
            next=cue.end();
        }
        if(next!=parent.end())throw CompatibleStoryboardPolicy.reject(label+"的动作拍点未覆盖到段末；原回包保留");
    }
    /** Do not infer motion from prose or impose word count: reject only bare names and punctuation. */
    private static boolean hasActionDescription(String text,Object characters){
        if(characters instanceof List<?> names){
            for(String name:names.stream().filter(String.class::isInstance).map(String.class::cast)
                    .sorted(java.util.Comparator.comparingInt(String::length).reversed()).toList())text=text.replace(name,"");
        }
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }
    /** Literal quoted dialogue may itself contain [0–2秒]; it is source text, not a director marker. */
    private static List<Quoted> quotedOriginals(String body,List<?> sources,Map<String,Map<?,?>> beats) {
        var ranges=new ArrayList<Quoted>();
        for(Object value:sources)if(value instanceof Map<?,?> piece){
            var beat=beats.get(String.valueOf(piece.get("beatId")));if(beat==null||!"dialogue".equals(beat.get("kind")))continue;
            String original=((String)beat.get("text")).substring(((Number)piece.get("start")).intValue(),((Number)piece.get("end")).intValue());
            for(String[] quotes:List.of(new String[]{"『","』"},new String[]{"「","」"},new String[]{"“","”"},new String[]{"\"","\""},new String[]{"'","'"})) {
                String literal=quotes[0]+original+quotes[1];int from=0,at;
                while((at=body.indexOf(literal,from))>=0){ranges.add(new Quoted(at+quotes[0].length(),at+quotes[0].length()+original.length()));from=at+literal.length();}
            }
        }
        return ranges;
    }
    private static long ticks(String value) {
        double seconds=Double.parseDouble(value);
        if(!Double.isFinite(seconds)||seconds<0||seconds>30)throw CompatibleStoryboardPolicy.reject("视频导演正文时码需在本镜0至30秒内");
        return Math.round(seconds*1000);
    }
    private record Marker(long begin,long end,int before,int after) { }
    private record Quoted(int begin,int end) { }
}
