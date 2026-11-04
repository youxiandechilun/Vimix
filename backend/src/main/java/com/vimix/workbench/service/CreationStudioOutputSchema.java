package com.vimix.workbench.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Machine-readable result boundary; exact source and authoring checks stay in CreationStudioAiResult. */
final class CreationStudioOutputSchema {
    private CreationStudioOutputSchema() { }

    static Map<String,Object> forOperation(String operation) {
        return forOperation(operation,false);
    }
    /** Historical recovery uses the output contract frozen before AI video bodies were introduced. */
    static Map<String,Object> forOperation(String operation,boolean requireVideoPrompt) {
        Map<String,Object> fields=new LinkedHashMap<>();
        switch(operation) {
            case "SCRIPT_CREATE" -> fields.put("screenplay",text(50000));
            case "SCRIPT_RECOMMEND" -> fields.put("scriptRecommendation",object(Map.of(
                    "idea",text(4000),"characterCount",integer(1,20),"sceneCount",integer(1,20),
                    "durationSeconds",integer(10,3600),"genre",text(100),"characters",text(2000),
                    "scenes",text(2000),"props",text(2000),"dialogueStyle",text(2000)),
                    List.of("idea","characterCount","sceneCount","durationSeconds","genre","characters","scenes","props","dialogueStyle")));
            case "ASSET_DESCRIPTION" -> { return object(Map.of("description",text(2000)),List.of("description")); }
            case "VIDEO_PROMPT" -> {
                var decision=object(Map.of("mode",enumeration(StudioFirstFrameDecision.MODES.toArray(String[]::new)),
                        "reason",text(StudioFirstFrameDecision.REASON_LIMIT)),List.of("mode","reason"));
                fields.put("shots",array(object(Map.of("id",text(100),"videoPrompt",text(StudioVideoPrompt.MAX_LENGTH),
                        "firstFrameDecision",decision),List.of("id","videoPrompt","firstFrameDecision")),300));
            }
            case "ASSETS" -> fields.put("assets",array(asset("sourceText",true),300));
            case "ASSET_AUDIT" -> {
                fields.put("additions",array(asset("sourceQuote",true),100));
                fields.put("corrections",array(asset("sourceQuote",false),100));
                var reference=object(Map.of("kind",enumeration("character","scene","prop"),"name",text(100)),List.of("kind","name"));
                fields.put("coverage",array(object(Map.of("sourceId",integer(1,10000),"assets",array(reference,100)),List.of("sourceId","assets")),10000));
                fields.put("propChecks",array(object(Map.of("name",text(100),"fitsAllUses",Map.of("type","boolean"),
                        "uses",array(object(Map.of("sourceId",integer(1,10000),"state",text(100)),List.of("sourceId","state")),6),
                        "changeNames",array(text(100),20)),List.of("name","fitsAllUses","uses","changeNames")),100));
            }
            case "STORYBOARD","STORYBOARD_SPLIT","STORYBOARD_DETAIL","STORYBOARD_REFINE","STORYBOARD_REGENERATE" -> {
                var shot=new LinkedHashMap<String,Object>();
                for(String key:List.of("id","title","scene"))shot.put(key,text(100));
                shot.put("visual",text(1000));shot.put("firstFramePrompt",text(2000));shot.put("durationSeconds",integer(1,30));
                if(requireVideoPrompt)shot.put("videoPrompt",text(StudioVideoPrompt.MAX_LENGTH));
                shot.put("characters",array(text(100),100));shot.put("props",array(text(100),100));
                shot.put("characterLooks",Map.of("type","object","additionalProperties",text(100)));
                for(String key:List.of("shotSize","camera","cameraPosition"))shot.put(key,text(160));
                shot.put("startState",text(500));shot.put("endState",text(500));shot.put("transition",enumeration("rebuild","continue"));
                shot.put("sources",array(object(Map.of("beatId",text(100),"start",integer(0,50000),"end",integer(1,50000),
                        "startSeconds",number(0,30),"endSeconds",number(0,30)),List.of("beatId","start","end","startSeconds","endSeconds")),1000));
                var required=new java.util.ArrayList<>(shot.keySet());
                required.remove("firstFramePrompt"); // Legacy saved/model results remain valid without the new channel.
                if(!requireVideoPrompt||"STORYBOARD_SPLIT".equals(operation))required.remove("videoPrompt");
                if(!CreationStudioAiService.refinement(operation))required.remove("id");
                fields.put("shots",array(object(shot,required),300));
            }
            default -> { return null; } // Original wire protocols retain their separate decoder.
        }
        fields.put("warnings",array(text(300),50));
        return object(fields,List.copyOf(fields.keySet()));
    }

    static String instructions(String operation) {
        return CreationStudioAiResult.instructions(operation).replace("不调用工具","不调用业务工具")
                +"\n最终结果必须且只能通过 submit_result 提交，工具参数严格符合提供的输出结构。"
                +"该工具仅提交本次文字结果，没有制作或其他业务操作。不要把最终JSON放进普通回复，不要在JSON前后追加总结。";
    }

    private static Map<String,Object> asset(String evidence,boolean identityFields) {
        var properties=new LinkedHashMap<String,Object>();
        properties.put("kind",enumeration("character","scene","prop"));properties.put("name",text(100));
        properties.put("description",text(2000));properties.put(evidence,text("sourceText".equals(evidence)?2000:1000));
        if(identityFields){
            for(String key:List.of("identityName","lookStage"))properties.put(key,text(100));
            properties.put("voiceDescription",text(500));
        }
        return object(properties,List.of("kind","name","description",evidence));
    }
    private static Map<String,Object> object(Map<String,Object> properties,List<String> required) {
        return Map.of("type","object","properties",properties,"required",required,"additionalProperties",false);
    }
    private static Map<String,Object> array(Map<String,Object> items,int max) {return Map.of("type","array","items",items,"maxItems",max);}
    private static Map<String,Object> text(int max) {return Map.of("type","string","maxLength",max);}
    private static Map<String,Object> integer(int min,int max) {return Map.of("type","integer","minimum",min,"maximum",max);}
    private static Map<String,Object> number(int min,int max) {return Map.of("type","number","minimum",min,"maximum",max);}
    private static Map<String,Object> enumeration(String... values) {return Map.of("type","string","enum",List.of(values));}
}
