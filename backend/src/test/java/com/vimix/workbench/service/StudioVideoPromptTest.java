package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class StudioVideoPromptTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private static final String BODY=" \r\n[0–2秒] 林夏在桌前说：『你好😀。』\r\n[2–5秒] 林夏伸手拿起桌上的信，中景平视保持同一机位，镜末手中持信。\t";
    private static final String DIRECTED_BODY=" \r\n[0–2秒] 林夏在桌前说：『你好😀。』\r\n[2–5秒] 中景平视，手和桌上信封同框。（2–3.2秒）林夏的手从身侧伸到信封边缘。（3.2–5秒）她捏住信封抬离桌面，镜末手中持信。\t";
    private Map<String,Object> source(boolean current) {
        String script="【场景：客厅】\n林夏：你好😀。\n林夏拿起信。";
        var source=new LinkedHashMap<String,Object>();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("assets",List.of());source.put("settings",Map.of("targetDurationSeconds",5));
        var context=CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6);if(current)context.put("videoPromptVersion",1);
        source.put(CompatibleStoryboardPolicy.contextKey(),context);return source;
    }
    private static Map<String,Object> shot(String body) {
        var shot=new LinkedHashMap<String,Object>();shot.put("title","拿起信");shot.put("scene","客厅");shot.put("visual","林夏说话后拿信");
        shot.put("durationSeconds",5);shot.put("characters",List.of("林夏"));shot.put("startState","林夏站在桌前");shot.put("endState","林夏拿着信");shot.put("transition","rebuild");
        shot.put("sources",List.of(Map.of("beatId","beat-2","start",0,"end",5,"startSeconds",0,"endSeconds",2),
                Map.of("beatId","beat-3","start",0,"end",6,"startSeconds",2,"endSeconds",5)));
        if(body!=null)shot.put("videoPrompt",body);return shot;
    }
    private Map<String,Object> validate(Map<String,Object> source,String body) {
        return CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(shot(body)))));
    }
    @Test void newContractPreservesTheExactAiBodyAndProjectsItWithoutRewriting() {
        var source=source(true);assertEquals(1,((Map<?,?>)source.get(CompatibleStoryboardPolicy.contextKey())).get("videoPromptVersion"));
        var result=validate(source,BODY);var output=(Map<?,?>)((List<?>)result.get("shots")).getFirst();
        assertArrayEquals(BODY.getBytes(StandardCharsets.UTF_8),((String)output.get("videoPrompt")).getBytes(StandardCharsets.UTF_8));
        assertEquals(BODY,CompatibleStoryboardPolicy.providerShots(List.of(shot(BODY))).getFirst().get("videoPrompt"));
        assertFalse(output.containsKey("prompt"));
        for(String separator:List.of("-","–","—"))assertDoesNotThrow(()->validate(source(true),BODY.replace("–",separator)));
        assertDoesNotThrow(()->validate(source(true),BODY.replace("[0–2秒]","[ 0.000 - 2.0 秒 ]").replace("[2–5秒]","[2.000—5秒]")));
    }
    @Test void currentFullAndRefinementRepliesNeedBodiesButSplitAndOldReceiptsCanOmitThem() {
        for(String operation:List.of("STORYBOARD","STORYBOARD_REGENERATE","STORYBOARD_DETAIL","STORYBOARD_REFINE"))
            assertThrows(BusinessException.class,()->StudioVideoPrompt.validate(operation,source(true),List.of(shot(null))),operation);
        assertDoesNotThrow(()->StudioVideoPrompt.validate("STORYBOARD_SPLIT",source(true),List.of(shot(null))));
        assertDoesNotThrow(()->validate(source(false),null));
        assertThrows(BusinessException.class,()->validate(source(true),null));
    }
    @Test void missingOrIncorrectTimingOriginalWordsAndSpeakerOrderFailRatherThanGettingTemplateRepairs() {
        for(String invalid:List.of(BODY.replace("[0–2秒]","[0–3秒]"),BODY.replace("[2–5秒]",""),BODY+"[0–5秒] 全镜概要",
                BODY.replace("你好😀。","您好。"),BODY.replace("林夏在桌前说：『你好😀。』","她在桌前说：『你好😀。』"),
                BODY.replace("林夏在桌前说：『你好😀。』","『你好😀。』，林夏说。"),BODY.replace("你好😀。","你好😀"))) {
            var raw=invalid;
            assertThrows(BusinessException.class,()->validate(source(true),raw),raw);
            assertEquals(raw,StudioVideoPrompt.read(raw,false),"Validation must never repair the AI body");
        }
        var missing=shot(BODY);missing.put("characters",List.of("林夏","乙"));
        assertThrows(BusinessException.class,()->StudioVideoPrompt.validate("STORYBOARD",source(true),List.of(missing)));
    }
    @Test void textLimitsRejectWithoutTruncationAndSourceTimingUsesNumericMilliseconds() {
        for(Object invalid:List.of(123,true," ","文".repeat(16001)))assertThrows(BusinessException.class,()->StudioVideoPrompt.read(invalid,false));
        assertEquals("文".repeat(16000),StudioVideoPrompt.read("文".repeat(16000),true));
        var shot=shot(BODY);shot.put("sources",List.of(Map.of("beatId","beat-2","start",0,"end",5,"startSeconds",0,"endSeconds",2.25),
                Map.of("beatId","beat-3","start",0,"end",6,"startSeconds",2.25,"endSeconds",5)));
        shot.put("videoPrompt",BODY.replace("0–2秒","0–2.25秒").replace("2–5秒","2.250–5秒"));
        assertDoesNotThrow(()->StudioVideoPrompt.validate("STORYBOARD",source(true),List.of(shot)));
    }
    @Test void quotedOriginalTimingTextNeverBecomesAnExtraDirectorSegment() {
        for(String original:List.of("请读[0–2秒]这行。","[0–5秒]"))for(String[] quotes:List.of(
                new String[]{"『","』"},new String[]{"「","」"},new String[]{"“","”"},new String[]{"\"","\""},new String[]{"'","'"})) {
            String script="【场景：客厅】\n林夏："+original;var source=source(true);
            source.put("script",script);source.put("analysedScript",script);source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));
            var context=CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6);context.put("videoPromptVersion",1);source.put(CompatibleStoryboardPolicy.contextKey(),context);
            String body="[0–5秒] 林夏看着文字说："+quotes[0]+original+quotes[1];var shot=shot(body);
            shot.put("sources",List.of(Map.of("beatId","beat-2","start",0,"end",original.length(),"startSeconds",0,"endSeconds",5)));
            var result=CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(shot))));
            assertEquals(body,((Map<?,?>)((List<?>)result.get("shots")).getFirst()).get("videoPrompt"));
            shot.put("videoPrompt",body+"[1–2秒] 额外导演时段");
            assertThrows(BusinessException.class,()->StudioVideoPrompt.validate("STORYBOARD",source,List.of(shot)));
        }
    }
    private Map<String,Object> writingSource() {
        return writingSource("林夏拿起信。", 5);
    }
    private Map<String,Object> writingSource(String action, int durationSeconds) {
        var source = source(false);
        String script = "【场景：客厅】\n林夏：你好😀。\n" + action;
        source.put("script", script);
        source.put("analysedScript", script);
        source.put("storyboardSourceScript", script);
        source.put("beats", CompatibleStoryboardPolicy.canonicalBeats(script));
        source.put("settings", Map.of("targetDurationSeconds", durationSeconds));
        var target=new LinkedHashMap<String,Object>();target.put("id","one");target.put("durationSeconds",durationSeconds);target.put("characters",List.of("林夏"));
        target.put("visual","原分镜摘要");target.put("prompt","原手写全文");target.put("promptOverride",true);
        target.put("timeline",List.of(Map.of("sourceBeatId","beat-2","sourceStart",0,"sourceEnd",5,"startSeconds",0,"endSeconds",2,"speaker","林夏","dialogue","你好😀。"),
                Map.of("sourceBeatId","beat-3","sourceStart",0,"sourceEnd",action.length(),"startSeconds",2,"endSeconds",durationSeconds,"action",action)));
        source.put("shots",List.of(target));source.put("targetShots",List.of(target));source.put(CompatibleStoryboardPolicy.contextKey(),CompatibleStoryboardPolicy.freeze("VIDEO_PROMPT",source,null));return source;
    }
    private static Map<String,Object> reply(String id, String body, String mode) {
        return Map.of("id", id, "videoPrompt", body,
                "firstFrameDecision", Map.of("mode", mode, "reason", "按冻结起点与镜头构图安排"));
    }
    private static String validatedBody(Map<String,Object> source, String body) {
        return (String) StudioVideoPrompt.result(source, List.of(reply("one", body, "GENERATE")))
                .getFirst().get("videoPrompt");
    }
    @Test void separateWriterReturnsExactBodiesAndVersionedFrameDecisionsWithoutChangingShots() {
        var source=writingSource();String before=json.writeValueAsString(source.get("targetShots"));
        var proposal=reply("one",DIRECTED_BODY,"GENERATE");
        var result=CreationStudioAiResult.validate(json,"VIDEO_PROMPT",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal),"warnings",List.of())));
        var output=(Map<?,?>)((List<?>)result.get("shots")).getFirst();assertEquals(proposal,output);
        var context=(Map<?,?>)result.get("compatibility");assertEquals("VIDEO_PROMPT",context.get("stage"));assertEquals(1,context.get("videoPromptVersion"));
        assertEquals(2,context.get("frameDecisionVersion"));
        assertEquals(before,json.writeValueAsString(source.get("targetShots")));assertEquals(source.get("shots"),((Map<?,?>)context.get("sourceScope")).get("shots"));
        for(Map<String,Object> patch:List.<Map<String,Object>>of(Map.of("durationSeconds",12),Map.of("id","wrong"),
                Map.of("sources",List.of()),Map.of("videoPromptSourceKey","fake"),Map.of("firstFrameAssetId",12))) {
            var injected=new LinkedHashMap<>(proposal);injected.putAll(patch);
            assertThrows(BusinessException.class,()->StudioVideoPrompt.result(source,List.of(injected)));
        }
        assertThrows(BusinessException.class,()->StudioVideoPrompt.result(source,List.of()));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"VIDEO_PROMPT",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal),"warnings",List.of(),"visual","extra"))));
    }
    @Test void frameDecisionsAreMandatoryOnlyForTheFrozenNewContractAndRejectExtraFields() {
        var source=writingSource();
        var oldReply=Map.of("id","one","videoPrompt",DIRECTED_BODY);
        assertThrows(BusinessException.class,()->StudioVideoPrompt.result(source,List.of(oldReply)));
        for(var decision:List.of(Map.of("mode","GENERATE","reason"," "),Map.of("mode","GENERATE","reason","x".repeat(301)),
                Map.of("mode","GENERATE","reason","实际图片已生成","assetId",43),Map.of("mode","DIRECT","reason","有效理由"))) {
            assertThrows(BusinessException.class,()->StudioVideoPrompt.result(source,List.of(
                    Map.of("id","one","videoPrompt",DIRECTED_BODY,"firstFrameDecision",decision))));
        }
        ((Map<?,?>)source.get(CompatibleStoryboardPolicy.contextKey())).remove("frameDecisionVersion");
        assertEquals(oldReply,StudioVideoPrompt.result(source,List.of(oldReply)).getFirst());
        assertThrows(BusinessException.class,()->StudioVideoPrompt.result(source,List.of(reply("one",DIRECTED_BODY,"DIRECT"))));
    }
    @Test void legacyFrozenTextModeRetainsDirectAndNewWriterUsesAnActualImage() {
        var source = writingSource();
        @SuppressWarnings("unchecked")
        var target = (Map<String,Object>) ((List<?>) source.get("targetShots")).getFirst();
        target.put("startState", "林夏双手放在桌沿，尚未拿信");
        source.put("settings", Map.of("video", Map.of("referenceMode", "text")));
        assertEquals(List.of("GENERATE"), StudioFirstFrameDecision.allowedForTargets(source).get("one"));
        assertThrows(BusinessException.class, () -> StudioVideoPrompt.result(source, List.of(reply("one", BODY, "DIRECT"))));

        @SuppressWarnings("unchecked")
        var context = (Map<String,Object>) source.get(CompatibleStoryboardPolicy.contextKey());
        context.put("frameDecisionVersion", 1);
        var direct = reply("one", BODY, "DIRECT");
        assertEquals(direct, StudioVideoPrompt.result(source, List.of(direct)).getFirst());
        assertThrows(BusinessException.class, () -> StudioVideoPrompt.result(source, List.of(reply("one", BODY, "GENERATE"))));

        source.put("settings", Map.of("video", Map.of("referenceMode", "first")));
        assertFalse(target.containsKey("firstFramePrompt"));
        assertEquals(List.of("GENERATE"), StudioFirstFrameDecision.allowedForTargets(source).get("one"));
        var generated = reply("one", BODY, "GENERATE");
        assertEquals(generated, StudioVideoPrompt.result(source, List.of(generated)).getFirst());
        assertThrows(BusinessException.class, () -> StudioVideoPrompt.result(source, List.of(direct)));

        target.remove("startState");
        assertThrows(BusinessException.class, () -> StudioFirstFrameDecision.allowedForTargets(source));
        target.put("firstFrameSource", "MANUAL");target.put("firstFrameAssetId", 123);
        assertEquals(List.of("GENERATE"), StudioFirstFrameDecision.allowedForTargets(source).get("one"));
    }
    @Test void previousTailUsesTheRealAdjacentShotAndLegacyFrozenDecisionsRemainValid() {
        var source = writingSource();
        @SuppressWarnings("unchecked")
        var shot = (Map<String,Object>) ((List<?>) source.get("targetShots")).getFirst();
        shot.putAll(Map.of("sceneName","客厅","episodeId","episode-1","shotSize","中景","cameraPosition","平视",
                "characterLooks",Map.of("林夏","正装"),"startState","林夏站在桌前，信仍在桌面","transition","continue"));
        var adjacent = new LinkedHashMap<>(shot);adjacent.put("id","adjacent");adjacent.put("endState",shot.get("startState"));
        var first = new LinkedHashMap<>(adjacent);first.put("id","first");
        source.put("shots", List.of(first, adjacent, shot));source.put("targetShots", List.of(first, shot));
        var strict = List.of(reply("first", BODY, "GENERATE"), reply("one", BODY, "PREVIOUS_TAIL"));
        assertEquals(strict, StudioVideoPrompt.result(source, strict));
        shot.put("firstFrameAssetId", 61L);shot.put("firstFrameSource", "MANUAL");
        assertEquals(List.of("PREVIOUS_TAIL"), StudioFirstFrameDecision.allowedForTargets(source).get("one"));
        assertThrows(BusinessException.class, () -> StudioVideoPrompt.result(source, List.of(strict.getFirst(),reply("one",BODY,"GENERATE"))));
        adjacent.put("videoAssetId",62L);
        assertEquals(List.of("GENERATE"), StudioFirstFrameDecision.allowedForTargets(source).get("one"));
        adjacent.remove("videoAssetId");shot.remove("firstFrameAssetId");shot.remove("firstFrameSource");

        @SuppressWarnings("unchecked")
        var context = (Map<String,Object>) source.get(CompatibleStoryboardPolicy.contextKey());
        context.put("frameDecisionVersion", 1);
        var proposed = List.of(reply("first", BODY, "DIRECT"), reply("one", BODY, "PREVIOUS_TAIL"));
        assertEquals(proposed, StudioVideoPrompt.result(source, proposed));
        var generated=List.of(reply("first",BODY,"DIRECT"),reply("one",BODY,"GENERATE"));
        var reused=StudioVideoPrompt.result(source,generated).getLast();
        assertEquals("PREVIOUS_TAIL",((Map<?,?>)reused.get("firstFrameDecision")).get("mode"));
        assertEquals(BODY,reused.get("videoPrompt"));
        assertEquals(reused,StudioVideoPrompt.result(source,List.of(reply("first",BODY,"DIRECT"),reply("one",BODY,"DIRECT"))).getLast());
        shot.put("firstFrameAssetId",61L);
        assertEquals(generated,StudioVideoPrompt.result(source,generated));
        shot.remove("firstFrameAssetId");
        adjacent.put("videoAssetId",62L);
        assertEquals(generated,StudioVideoPrompt.result(source,generated));
        adjacent.put("videoCandidateId",63L);
        assertEquals(reused,StudioVideoPrompt.result(source,generated).getLast());
        adjacent.remove("videoAssetId");
        adjacent.remove("videoCandidateId");

        for (Map<String,Object> breakAt : List.<Map<String,Object>>of(Map.of("sceneName","走廊"),Map.of("episodeId","episode-2"),
                Map.of("cameraPosition","俯视"),Map.of("shotSize","特写"),Map.of("startState","林夏已经拿到信"),
                Map.of("characterLooks",Map.of("林夏","睡衣")),Map.of("characters",List.of("林夏","甲")),
                Map.of("visual","次日林夏来到桌前"),Map.of("transition","rebuild"))) {
            var changed = new LinkedHashMap<>(shot);changed.putAll(breakAt);
            source.put("shots", List.of(first, adjacent, changed));source.put("targetShots", List.of(first, changed));
            var failure = assertThrows(BusinessException.class, () -> StudioVideoPrompt.result(source, proposed));
            assertTrue(failure.getMessage().contains("前镜连续性"), failure.getMessage());
        }
        source.put("targetShots", List.of(first, shot));
        var incompatibleAdjacent = new LinkedHashMap<>(adjacent);
        incompatibleAdjacent.put("endState", "林夏离开桌边");
        source.put("shots", List.of(first, incompatibleAdjacent, shot));
        assertThrows(BusinessException.class, () -> StudioVideoPrompt.result(source, proposed));
        assertEquals(generated,StudioVideoPrompt.result(source,generated));
    }
    @Test void versionTwoAllowsStaticHoldsOrdinaryActionsAndOneExplicitBeat() {
        var stationary = writingSource("林夏坐在桌边安静等候。", 6);
        assertEquals(2, ((Map<?,?>) stationary.get(CompatibleStoryboardPolicy.contextKey())).get("actionCueVersion"));
        String hold = "[0–2秒] 林夏说：『你好😀。』\n[2–6秒] 林夏坐在桌边安静等候，机位与坐姿保持稳定。";
        assertEquals(hold, validatedBody(stationary, hold));

        var action = writingSource();
        assertEquals(BODY, validatedBody(action, BODY));
        String oneBeat = BODY.replace("[2–5秒]", "[2–5秒]（2–5秒）");
        assertEquals(oneBeat, validatedBody(action, oneBeat));
        assertEquals(DIRECTED_BODY, validatedBody(action, DIRECTED_BODY));
    }
    @Test void versionTwoRejectsEmptyActionAndMalformedExplicitBeatIntervals() {
        var source = writingSource();
        String emptyAction = BODY.substring(0, BODY.indexOf("[2–5秒]")) + "[2–5秒]";
        for (String invalid : List.of(emptyAction + "  \t", emptyAction + " 林夏。",
                DIRECTED_BODY.replace("3.2–5秒", "3.3–5秒"),
                DIRECTED_BODY.replace("3.2–5秒", "3.1–5秒"),
                DIRECTED_BODY.replace("3.2–5秒", "3.2–5.1秒"),
                DIRECTED_BODY.replace("3.2–5秒", "3.2–4.9秒"),
                DIRECTED_BODY.replace("林夏的手从身侧伸到信封边缘。", ""),
                BODY.replace("[2–5秒]", "[2–5秒]（2–4秒）"))) {
            assertThrows(BusinessException.class, () -> validatedBody(source, invalid), invalid);
        }
    }
    @Test void versionOneKeepsItsTwoBeatRequirementAndUnmarkedReceiptsStayCompatible() {
        var source = writingSource();
        @SuppressWarnings("unchecked")
        var context = (Map<String,Object>) source.get(CompatibleStoryboardPolicy.contextKey());
        context.put("actionCueVersion", 1);
        var failure = assertThrows(BusinessException.class, () -> validatedBody(source, BODY));
        assertTrue(failure.getMessage().contains("动作拍点"), failure.getMessage());
        assertEquals(DIRECTED_BODY, validatedBody(source, DIRECTED_BODY));

        context.remove("actionCueVersion");
        assertEquals(BODY, validatedBody(source, BODY));
    }
    @Test void writerRejectsStaleOrEditedFrozenSourceAndNewStoryboardingNoLongerRequiresBodies() {
        var stale=writingSource();stale.put("storyboardSourceScript","旧剧本");assertThrows(BusinessException.class,()->StudioVideoPrompt.frozenTargets(stale));
        var source=writingSource();var target=(Map<String,Object>)((List<?>)source.get("targetShots")).getFirst();
        var changed=new LinkedHashMap<>((Map<String,Object>)((List<?>)target.get("timeline")).getFirst());changed.put("speaker","另一人");
        target.put("timeline",List.of(changed));var invalid=source;assertThrows(BusinessException.class,()->StudioVideoPrompt.frozenTargets(invalid));
        var fresh=source(false);assertFalse(((Map<?,?>)fresh.get(CompatibleStoryboardPolicy.contextKey())).containsKey("videoPromptVersion"));
        assertDoesNotThrow(()->validate(fresh,null));
        assertThrows(BusinessException.class,()->validate(fresh,BODY),"A fused storyboard reply must not bypass the separate writer");
    }
    @Test void writerCannotChangeFrozenOrderSourceOffsetsOrTimingEvenWithAPlausibleCaption() {
        var source=writingSource();var first=(Map<String,Object>)((List<?>)source.get("targetShots")).getFirst();
        var second=new LinkedHashMap<>(first);second.put("id","two");source.put("shots",List.of(first,second));source.put("targetShots",List.of(first,second));source.put("settings",Map.of("targetDurationSeconds",10));
        source.put(CompatibleStoryboardPolicy.contextKey(),CompatibleStoryboardPolicy.freeze("VIDEO_PROMPT",source,null));
        assertThrows(BusinessException.class,()->StudioVideoPrompt.result(source,List.of(reply("two",BODY,"GENERATE"),reply("one",BODY,"GENERATE"))));
        for(Map<String,Object> patch:List.<Map<String,Object>>of(Map.of("sourceStart",3),Map.of("sourceEnd",6),Map.of("startSeconds",1),Map.of("dialogue","改写后的台词"))){
            var changed=writingSource();var target=(Map<String,Object>)((List<?>)changed.get("targetShots")).getFirst();var timeline=(List<?>)target.get("timeline");
            var piece=new LinkedHashMap<>((Map<String,Object>)timeline.getFirst());piece.putAll(patch);target.put("timeline",List.of(piece,timeline.get(1)));
            assertThrows(BusinessException.class,()->StudioVideoPrompt.frozenTargets(changed),patch.toString());
        }
    }
}
