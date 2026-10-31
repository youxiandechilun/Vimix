package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioScriptPolicyTest {
    private final JsonMapper json=JsonMapper.builder().build();
    static Map<String,Object> brief() {
        return new LinkedHashMap<>(Map.of("idea","一位旅客和守站人在末班车离开前解决误会。","characterCount",2,"sceneCount",2,
                "durationSeconds",60,"genre","温暖剧情","characters","旅客与守站人","scenes","候车室、站台","props","旧车票","dialogueStyle","简短自然"));
    }
    @Test void boundedCompleteBriefPreservesAuthorWordsAndDraftCanBeEmpty(){
        var source=brief();assertEquals(source,CreationStudioScriptPolicy.brief(source,true));
        source.put("idea","");assertEquals("",CreationStudioScriptPolicy.brief(source,false).get("idea"));
        assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.brief(source,true));
    }
    @Test void malformedCountsOversizedTextAndUnknownKeysFailBeforeModelCall(){
        for(Object value:List.of(0,21,1.5,"2")){var source=brief();source.put("characterCount",value);assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.brief(source,true));}
        for(Object value:List.of(0,21,1.5,"2")){var source=brief();source.put("sceneCount",value);assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.brief(source,true));}
        for(Object value:List.of(9,3601,60.5,"60")){var source=brief();source.put("durationSeconds",value);assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.brief(source,true));}
        var source=brief();source.put("props","物".repeat(2001));assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.brief(source,true));
        var invalid=brief();invalid.put("modelId",99);assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.brief(invalid,true));
    }
    @Test void emptyOriginalScriptIsAllowedAndCreatedScreenplayIsValidatedAsNewContent(){
        String script="【场景：候车室】\n旅客攥着旧车票走近守站人。\n旅客：我以为你已经走了。\n【场景：站台】\n守站人：我在等你把话说完。";
        var result=CreationStudioAiResult.validate(json,"SCRIPT_CREATE",json.writeValueAsString(Map.of("script","","scriptBrief",brief())),json.writeValueAsString(Map.of("screenplay",script,"warnings",List.of())));
        assertEquals(script,result.get("screenplay"));assertEquals(List.of(),result.get("warnings"));
        assertFalse(result.containsKey("assets"));assertFalse(result.containsKey("shots"));
    }
    @Test void malformedOrUnboundedScreenplayCannotBecomeSuccessfulCreativeOutput(){
        String source=json.writeValueAsString(Map.of("script","","scriptBrief",brief()));
        for(Map<String,Object> output:List.<Map<String,Object>>of(Map.of("screenplay","","warnings",List.of()),Map.of("screenplay","只有一个想法，没有可编辑剧本"),
                Map.of("screenplay","【场景：车站】\n"+"长".repeat(50001)),Map.of("screenplay","【场景：车站】\n旅客：你好。","assets",List.of())))
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"SCRIPT_CREATE",source,json.writeValueAsString(output)));
    }
    @Test void creationPromptUsesUserConstraintsAndDoesNotReuseAnalysisNoNewDialogueRules(){
        var prompt=CreationStudioAiResult.instructions("SCRIPT_CREATE");
        for(String requirement:List.of("characterCount","sceneCount","durationSeconds","props","dialogueStyle","【场景：地点名称】","不调用工具"))assertTrue(prompt.contains(requirement),requirement);
        assertFalse(prompt.contains("不要新增剧本没有"));
    }
    @Test void ideaOnlyRecommendationCanInferDifferentCountsAndRemainsStructuredEditableRequirements(){
        var source=brief();for(String key:List.of("genre","characters","scenes","props","dialogueStyle"))source.put(key,"");
        var recommended=brief();recommended.put("characterCount",3);recommended.put("sceneCount",1);recommended.put("durationSeconds",90);
        recommended.put("characters","旅客、守站人、司机，各有不同的误解。");recommended.put("scenes","站台，人物从入口走向站台中央。");
        var result=CreationStudioAiResult.validate(json,"SCRIPT_RECOMMEND",json.writeValueAsString(Map.of("script","","scriptBrief",source)),
                json.writeValueAsString(Map.of("scriptRecommendation",recommended,"warnings",List.of())));
        assertEquals(recommended,result.get("scriptRecommendation"));assertFalse(result.containsKey("screenplay"));
        assertEquals(3,((Map<?,?>)result.get("scriptRecommendation")).get("characterCount"));
    }
    @Test void recommendationsCannotReplacePremiseOrDropExplicitRequirements(){
        var source=brief();var proposed=brief();proposed.put("idea","另一个完全无关的故事");
        assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.recommendation(source,proposed));
        for(String key:List.of("genre","characters","scenes","props","dialogueStyle")) {
            var changed=brief();changed.put(key,"无关新要求");assertThrows(BusinessException.class,()->CreationStudioScriptPolicy.recommendation(source,changed));
        }
        var expanded=brief();expanded.put("characters",source.get("characters")+"，从误会到互相理解。");assertEquals(expanded,CreationStudioScriptPolicy.recommendation(source,expanded));
    }
    @Test void recommendationDoesNotAcceptScreenplayOrMalformedSuggestionAsSettings(){
        String source=json.writeValueAsString(Map.of("script","","scriptBrief",brief()));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"SCRIPT_RECOMMEND",source,json.writeValueAsString(Map.of("screenplay","【场景：车站】\n旅客：你好。"))));
        var malformed=brief();malformed.put("characterCount",0);
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"SCRIPT_RECOMMEND",source,json.writeValueAsString(Map.of("scriptRecommendation",malformed))));
        var prompt=CreationStudioAiResult.instructions("SCRIPT_RECOMMEND");assertTrue(prompt.contains("不写剧本正文"));assertTrue(prompt.contains("不生成图片或视频"));assertTrue(prompt.contains("只是当前可编辑表单的初始值"));
    }
}
