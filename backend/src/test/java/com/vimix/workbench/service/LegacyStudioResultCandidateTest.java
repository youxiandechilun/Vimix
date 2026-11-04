package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class LegacyStudioResultCandidateTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private Map<String,Object> source() {
        String script="【场景：厅】\n甲拿起信。";
        var source=new LinkedHashMap<String,Object>();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("settings",Map.of("durationSeconds",6));source.put("shots",List.of());
        source.put("assets",List.of(Map.of("id","actor","kind","character","name","甲"),Map.of("id","room","kind","scene","name","厅"),Map.of("id","letter","kind","prop","name","信")));
        var historical=CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6);historical.remove("videoPromptVersion");
        source.put("compatibleStoryboardContext",historical);return source;
    }
    private Map<String,Object> shot() {
        var shot=new LinkedHashMap<String,Object>();shot.put("title","拿信");shot.put("scene","厅");shot.put("visual","甲拿起信");
        shot.put("durationSeconds",6);shot.put("characters",List.of("甲"));shot.put("props",List.of("信"));shot.put("characterLooks",Map.of());
        shot.put("shotSize","中景");shot.put("camera","固定");shot.put("cameraPosition","平视");shot.put("startState","信仍在桌上");shot.put("endState","甲拿着信");shot.put("transition","rebuild");
        shot.put("sources",List.of(Map.of("beatId","beat-2","start",0,"end",5,"startSeconds",0,"endSeconds",6)));return shot;
    }
    private String candidate(Map<String,Object> shot) {return json.writeValueAsString(Map.of("shots",List.of(shot),"warnings",List.of()));}
    private Map<String,Object> retained(String raw) {return Map.of("modelResponse",raw,"modelResponseTruncated",false);}
    @Test void oneCompleteLegacyObjectGetsASeparateStrictCandidateWithFrozenSourceScope() {
        var source=source();String raw=candidate(shot())+"\n分镜说明仅供阅读。";var retained=retained(raw);
        var result=LegacyStudioResultCandidate.recover("STORYBOARD",json.writeValueAsString(source),retained).orElseThrow();
        assertEquals(1,((List<?>)result.get("shots")).size());
        var scope=(Map<?,?>)((Map<?,?>)result.get("compatibility")).get("sourceScope");
        assertEquals(source.get("assets"),scope.get("assets"));assertEquals(source.get("settings"),scope.get("settings"));assertEquals(List.of(),scope.get("shots"));
        assertEquals(raw,retained.get("modelResponse"));assertEquals(2,retained.size());
        assertThrows(RuntimeException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),raw));
    }
    @Test void ambiguousWrappersTruncationMultipleValuesAndDuplicateKeysNeverOfferARecovery() {
        String valid=candidate(shot()),source=json.writeValueAsString(source());
        for(String raw:List.of(valid.substring(0,valid.length()-1),valid+valid,valid+"\n[]",valid+"\nnull",valid+"\n42",
                "说明："+valid,"```json\n"+valid+"\n```",valid+"\n说明中还有{}",valid.replace("\"durationSeconds\":6","\"durationSeconds\":6,\"durationSeconds\":5")))
            assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",source,retained(raw)).isEmpty());
        assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",source,Map.of("modelResponse",valid,"modelResponseTruncated",true)).isEmpty());
        assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",source,Map.of("modelResponse",valid)).isEmpty());
        assertTrue(LegacyStudioResultCandidate.recover("ORIGINAL_STORYBOARD",source,retained(valid)).isEmpty());
    }
    @Test void aCurrentReceiptCannotUseTheHistoricalSchemaToBypassMissingVideoBody() {
        var source=source();var historical=CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6);historical.put("videoPromptVersion",1);source.put("compatibleStoryboardContext",historical);
        assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",json.writeValueAsString(source),retained(candidate(shot()))).isEmpty());
        var oldBody=shot();oldBody.put("videoPrompt","[0–6秒] 甲拿起信，镜末保持持信状态。");
        assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",json.writeValueAsString(source),retained(candidate(oldBody))).isPresent());
    }
    @Test void nativeSchemaAndOriginalTextAssetsAndDurationAreStillEnforced() {
        for(var patch:List.of(Map.of("extra","untrusted"),Map.of("characters",List.of("乙")),Map.of("props",List.of("未知物")),
                Map.of("durationSeconds",7),Map.of("sources",List.of(Map.of("beatId","beat-2","start",0,"end",4,"startSeconds",0,"endSeconds",6))),
                Map.of("firstFramePrompt","x".repeat(2001)))) {
            var shot=shot();shot.putAll(patch);
            assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",json.writeValueAsString(source()),retained(candidate(shot)+"\n说明。 ")).isEmpty());
        }
        var missing=shot();missing.remove("cameraPosition");
        assertTrue(LegacyStudioResultCandidate.recover("STORYBOARD",json.writeValueAsString(source()),retained(candidate(missing))).isEmpty());
    }
}
