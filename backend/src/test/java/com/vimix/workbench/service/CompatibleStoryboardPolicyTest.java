package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class CompatibleStoryboardPolicyTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    private static final String SCRIPT="【场景：客厅】\n甲：一二三四五六七八九十。\n甲拿起信。";
    private static Map<String,Object> source() {
        var value=new LinkedHashMap<String,Object>();value.put("script",SCRIPT);value.put("analysedScript",SCRIPT);value.put("storyboardSourceScript",SCRIPT);
        value.put("beats",CompatibleStoryboardPolicy.canonicalBeats(SCRIPT));value.put("shots",List.of());
        value.put("settings",Map.of("visualStyle","水彩","durationSeconds",30,"storyboardTemplate","FIXED_30","video",Map.of("voiceReferences",List.of(Map.of("url","https://private.invalid/voice")))));
        value.put("assets",List.of(Map.of("id","actor","kind","character","name","甲","description","原人物","imageUrl","https://private.invalid/image"),
                Map.of("id","look","kind","character","name","甲雨衣","description","原造型","identityId","actor"),
                Map.of("id","other","kind","character","name","乙","description","另一角色"),Map.of("id","room","kind","scene","name","客厅","description","原客厅"),Map.of("id","letter","kind","prop","name","信","description","原信封")));
        return copy(value);
    }
    private static Map<String,Object> piece(String id,int start,int end,double begin,double finish) {return Map.of("beatId",id,"start",start,"end",end,"startSeconds",begin,"endSeconds",finish);}
    private static Map<String,Object> shot() {
        var value=new LinkedHashMap<String,Object>();value.put("title","拿起信");value.put("scene","客厅");value.put("visual","甲先说话，再拿起信");value.put("durationSeconds",6);
        value.put("characters",List.of("甲"));value.put("props",List.of("信"));value.put("characterLooks",Map.of("甲","甲雨衣"));
        value.put("shotSize","中景");value.put("camera","固定镜头");value.put("cameraPosition","平视");value.put("startState","甲站在桌边");value.put("endState","甲拿着信");value.put("transition","rebuild");
        value.put("sources",List.of(piece("beat-2",0,11,0,3),piece("beat-3",0,5,3,6)));return value;
    }
    private static Map<String,Object> copy(Map<String,Object> value) {return JSON.readValue(JSON.writeValueAsString(value),MAP);}
    private static Map<String,Object> validate(String operation,Map<String,Object> source,List<Map<String,Object>> shots,Integer cap) {
        source.put("compatibleStoryboardContext",CompatibleStoryboardPolicy.freeze(operation,source,cap));if(cap!=null)source.put("storyboardVideoLimitSeconds",cap);
        return CreationStudioAiResult.validate(JSON,operation,JSON.writeValueAsString(source),JSON.writeValueAsString(Map.of("shots",shots,"compatibility",Map.of("origin","MODEL_FORGED"))));
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> first(Map<String,Object> result) {return (Map<String,Object>)((List<?>)result.get("shots")).getFirst();}
    private static Map<String,Object> authored(Map<String,Object> proposal,String id) {
        var value=copy(proposal);value.put("id",id);value.put("sceneName",value.remove("scene"));var timeline=new ArrayList<Map<String,Object>>();
        for(Object item:(List<?>)value.remove("sources")){var piece=(Map<?,?>)item;timeline.add(Map.of("sourceBeatId",piece.get("beatId"),"sourceStart",piece.get("start"),"sourceEnd",piece.get("end"),"startSeconds",piece.get("startSeconds"),"endSeconds",piece.get("endSeconds")));}
        value.put("timeline",timeline);return value;
    }
    @Test void parserUsesCanonicalLineIdsOriginalUnicodeDialogueAndAuthoredSceneBoundaries() {
        var beats=CompatibleStoryboardPolicy.canonicalBeats("\uFEFF# 场景：室内\r\n人物：甲、乙\r\n甲：你好😀。\r\n动作：开门。\r\n");
        assertEquals(2,beats.size());assertEquals("beat-3",beats.getFirst().get("id"));assertEquals("你好😀。",beats.getFirst().get("text"));assertEquals("甲",beats.getFirst().get("speaker"));
        assertEquals("室内",beats.getLast().get("sceneName"));assertEquals("开门。",beats.getLast().get("text"));
    }
    @Test void canonicalParserAndSpeechTimingUseEcmaWhitespaceIncludingFullWidthAndFeffButRetainControlSeparators() {
        for(String space:List.of("\u3000","\u00A0","\uFEFF","\u202F","\u2007")) {
            var beats=CompatibleStoryboardPolicy.canonicalBeats("#"+space+"场景："+space+"室内\n人物："+space+"甲\n甲："+space+"你好😀。\n动作："+space+"开门。");
            assertEquals(2,beats.size());assertEquals("室内",beats.getFirst().get("sceneName"));assertEquals("你好😀。",beats.getFirst().get("text"));assertEquals("开门。",beats.getLast().get("text"));
            assertEquals(8,CompatibleStoryboardPolicy.speechTicks("一"+space+"二"));
        }
        assertEquals(6,CompatibleStoryboardPolicy.speechTicks("\u001C"));
        assertEquals("\u001C你好",CompatibleStoryboardPolicy.canonicalBeats("甲：\u001C你好").getFirst().get("text"));
    }
    @Test void sourceOmissionEditedTextAndIdentityAmbiguityAreRejectedBeforeModelAuthorization() {
        for(String change:List.of("omitted","text","speaker","duplicateAsset","identityCycle")) {
            var source=source();if(change.equals("omitted"))source.put("beats",List.of());
            if(change.equals("text")||change.equals("speaker")){var beat=(Map<String,Object>)((List<?>)source.get("beats")).getFirst();beat.put(change,change.equals("text")?"改写对白":"乙");}
            if(change.equals("duplicateAsset")){var assets=new ArrayList<Object>((List<?>)source.get("assets"));assets.add(assets.getFirst());source.put("assets",assets);}
            if(change.equals("identityCycle"))((Map<String,Object>)((List<?>)source.get("assets")).getFirst()).put("identityId","look");
            assertThrows(BusinessException.class,()->CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6),change);
        }
    }
    @Test void planningThirtySecondsDoesNotOverrideRealSixSecondCapAndServerProvenanceCannotBeForged() {
        var source=source();var result=validate("STORYBOARD",source,List.of(shot()),6);var compatibility=(Map<?,?>)result.get("compatibility");
        assertEquals("VIMIX_COMPAT",compatibility.get("origin"));assertEquals(30,compatibility.get("planningDurationSeconds"));assertEquals(6,compatibility.get("maxShotDurationSeconds"));
        assertEquals(JSON.readTree(JSON.writeValueAsString(source.get("assets"))),JSON.readTree(JSON.writeValueAsString(((Map<?,?>)compatibility.get("sourceScope")).get("assets"))));
        var tooLong=shot();tooLong.put("durationSeconds",15);assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(tooLong),6));
        tooLong.put("durationSeconds",6.5);assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(tooLong),30));
    }
    @Test void logicalSegmentPreferenceNeverPadsOrDuplicatesOneShortShot() {
        for(int planning:List.of(15,30)) {
            var source=source();source.put("settings",Map.of("durationSeconds",6,"storyboardTemplate","FIXED_"+planning));
            var result=validate("STORYBOARD",source,List.of(shot()),6);
            assertEquals(planning,((Map<?,?>)result.get("compatibility")).get("planningDurationSeconds"));
            assertEquals(1,((List<?>)result.get("shots")).size());
            assertEquals(6.0,((Number)first(result).get("durationSeconds")).doubleValue());
            assertEquals(shot().get("sources"),first(result).get("sources"));
        }
    }
    @Test void twelveSecondTargetRejectsFortySixSecondsWithoutTrimmingOriginalActionsOrChangingTheDraft() {
        for(String operation:List.of("STORYBOARD","STORYBOARD_SPLIT","STORYBOARD_REGENERATE")) {
            var source=source();source.put("settings",Map.of("durationSeconds",15,"storyboardTemplate","FIXED_15","targetDurationSeconds",12));
            var shots=new ArrayList<Map<String,Object>>();shots.add(shot());
            for(int index=1;index<8;index++) {
                var continued=shot();int seconds=index==5?4:6;continued.put("durationSeconds",seconds);
                continued.put("sources",List.of(piece("beat-3",5,5,0,seconds)));shots.add(continued);
            }
            var before=JSON.writeValueAsString(shots);var script=source.get("script");
            var invalid=assertThrows(BusinessException.class,()->validate(operation,source,shots,6));
            assertTrue(invalid.getMessage().contains("46秒"));assertTrue(invalid.getMessage().contains("12秒"));
            assertEquals(before,JSON.writeValueAsString(shots));assertEquals(script,source.get("script"));
            assertEquals(12.0,((Map<?,?>)source.get("compatibleStoryboardContext")).get("targetDurationSeconds"));
        }
    }
    @Test void oneSecondOvershootCanUseProvenDialogueSlackWhileKeepingEveryActionWindow() {
        var source=source();source.put("settings",Map.of("targetDurationSeconds",11));
        var first=shot();first.put("sources",List.of(piece("beat-2",0,11,0,4.2),piece("beat-3",0,5,4.2,6)));
        var second=shot();second.put("sources",List.of(piece("beat-3",5,5,0,6)));
        var result=validate("STORYBOARD",source,List.of(first,second),6);
        assertEquals(5.0,first(result).get("durationSeconds"));
        assertEquals(List.of(piece("beat-2",0,11,0,3.2),piece("beat-3",0,5,3.2,5)),first(result).get("sources"));
        var normalized=(List<?>)result.get("shots");
        assertEquals(second.get("sources"),((Map<?,?>)normalized.getLast()).get("sources"));
        assertEquals(List.of(piece("beat-2",0,11,0,4.2),piece("beat-3",0,5,4.2,6)),first.get("sources"));
        assertTrue(((List<?>)result.get("diagnostics")).stream().anyMatch(item->
                "STORYBOARD_DURATION_BALANCED".equals(((Map<?,?>)item).get("code"))));

        String raw=JSON.writeValueAsString(Map.of("shots",List.of(first,second),"warnings",List.of()));
        var retained=Map.<String,Object>of("modelResponse",raw,"modelResponseTruncated",false);
        assertEquals(normalized,LegacyStudioResultCandidate.recover("STORYBOARD",JSON.writeValueAsString(source),retained).orElseThrow().get("shots"));
        assertEquals(raw,retained.get("modelResponse"));
    }
    @Test void oneSecondOvershootCannotConsumeRequiredSpeechOrChangeExplicitTiming() {
        for(double dialogueEnd:List.of(3.0,3.9,4.2)) {
            var source=source();source.put("settings",Map.of("targetDurationSeconds",11));
            var proposed=shot();double actionEnd=dialogueEnd+1;
            proposed.put("sources",List.of(piece("beat-2",0,11,0,dialogueEnd),piece("beat-3",0,5,dialogueEnd,actionEnd),piece("beat-3",5,5,actionEnd,6)));
            if(dialogueEnd==4.2)proposed.put("visual","前4.2秒说完这句话，再拿信");
            var continuation=shot();continuation.put("sources",List.of(piece("beat-3",5,5,0,6)));
            var invalid=assertThrows(BusinessException.class,()->validate("STORYBOARD",source,List.of(proposed,continuation),6));
            assertTrue(invalid.getMessage().contains("总时长为12秒"));
        }
    }
    @Test void smallActionAdjustmentUsesInteriorShotAndKeepsOffsetsAndOrderInBothDirections() {
        for(int target:List.of(11,13)) {
            var source=actionSource(3,target,false);
            var proposed=actionShots(4,4,4);
            proposed.get(2).put("startState",proposed.get(1).get("endState"));
            var result=validate("STORYBOARD",source,proposed,5);
            assertEquals(List.of(4.0,target-8.0,4.0),durations(result));
            var corrected=(Map<?,?>)((List<?>)result.get("shots")).get(1);
            assertEquals(List.of(piece("beat-3",0,5,0,target-8)),corrected.get("sources"));
            assertTrue(String.valueOf(corrected.get("visual")).startsWith(String.valueOf(proposed.get(1).get("visual"))));
            assertEquals(target==13,String.valueOf(corrected.get("visual")).contains("最后1秒保持既定镜尾状态"));
            assertEquals(proposed.get(1).get("endState"),corrected.get("endState"));
            assertEquals(((Map<?,?>)((List<?>)result.get("shots")).getLast()).get("startState"),corrected.get("endState"));
            assertTrue(((List<?>)result.get("warnings")).getFirst().toString().contains("第2镜"));
        }
    }
    @Test void threeSecondDifferenceIsDistributedAndInsufficientSafeWindowsRejectAtomically() {
        for(int target:List.of(30,36)) {
            var source=actionSource(6,target,false);
            var proposed=actionShots(6,6,6,5,5,5);
            var result=validate("STORYBOARD",source,proposed,7);
            var actual=durations(result);
            assertEquals((double)target,actual.stream().mapToDouble(Double::doubleValue).sum());
            assertEquals(3,java.util.stream.IntStream.range(0,6).filter(index->
                    Math.abs(actual.get(index)-((Number)proposed.get(index).get("durationSeconds")).doubleValue())==1).count());
            proposed.subList(2,6).forEach(shot->shot.put("visual","前2秒保持构图"));
            var saved=JSON.writeValueAsString(proposed);
            assertThrows(BusinessException.class,()->validate("STORYBOARD",source,proposed,7));
            assertEquals(saved,JSON.writeValueAsString(proposed));
        }
    }
    @Test void authoredSceneClockAndVideoModelMaximumAreRespected() {
        var clock=assertThrows(BusinessException.class,()->validate("STORYBOARD",actionSource(3,11,true),actionShots(4,4,4),5));
        assertTrue(clock.getMessage().contains("总时长为12秒"));
        var cap=assertThrows(BusinessException.class,()->validate("STORYBOARD",actionSource(3,13,false),actionShots(4,4,4),4));
        assertTrue(cap.getMessage().contains("总时长为12秒"));
    }
    @Test void staticFrameZeroAndGeneratedVideoBodyDoNotOverrideTheTarget() {
        var source=actionSource(3,11,false);
        source.put("shots",List.of(Map.of("videoPrompt","[0–4秒] 甲拿信","videoPromptSourceKey","svps1:abc",
                "visual","甲拿信（动作与对白完成后，最后1秒保持既定镜尾状态）")));
        var proposed=actionShots(4,4,4);
        proposed.forEach(shot->shot.put("firstFramePrompt","0秒时，甲站在桌边"));
        assertEquals(List.of(4.0,3.0,4.0),durations(validate("STORYBOARD",source,proposed,5)));

        source.put("shots",List.of(Map.of("videoPrompt","[0–4秒] 作者要求甲拿信")));
        assertThrows(BusinessException.class,()->validate("STORYBOARD",source,proposed,5));
        source.put("shots",List.of(Map.of("videoPrompt","[0–4秒] 甲拿信","videoPromptSourceKey","svps1:abc","promptOverride","停留3秒")));
        assertThrows(BusinessException.class,()->validate("STORYBOARD",source,proposed,5));
    }
    @Test void visibleTimingWarningFitsWithinExistingWarningLimit() {
        var source=actionSource(3,11,false);
        source.put("compatibleStoryboardContext",CompatibleStoryboardPolicy.freeze("STORYBOARD",source,5));
        var result=CreationStudioAiResult.validate(JSON,"STORYBOARD",JSON.writeValueAsString(source),
                JSON.writeValueAsString(Map.of("shots",actionShots(4,4,4),"warnings",java.util.Collections.nCopies(50,"模型提示"))));
        var warnings=(List<?>)result.get("warnings");
        assertEquals(50,warnings.size());
        assertTrue(warnings.getFirst().toString().contains("由12秒调整为11秒"));
    }

    private static Map<String,Object> actionSource(int count,int target,boolean clock) {
        String script=(clock?"【场景：客厅 0—12秒】\n":"【场景：客厅】\n")+String.join("\n",java.util.Collections.nCopies(count,"甲拿起信。"));
        var source=source();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("settings",Map.of("targetDurationSeconds",target));
        return source;
    }
    private static List<Map<String,Object>> actionShots(int... durations) {
        var output=new ArrayList<Map<String,Object>>();
        for(int index=0;index<durations.length;index++) {
            var item=shot();item.put("durationSeconds",durations[index]);item.put("visual","甲拿起信");
            item.put("sources",List.of(piece("beat-"+(index+2),0,5,0,durations[index])));
            output.add(item);
        }
        return output;
    }
    private static List<Double> durations(Map<String,Object> result) {
        return ((List<?>)result.get("shots")).stream().map(item->((Number)((Map<?,?>)item).get("durationSeconds")).doubleValue()).toList();
    }
    @Test void inferredScreenplayTargetIsFrozenInResultScopeSoChangingTheBriefCannotApplyAnOldCandidate() {
        var source=source();source.put("scriptDraft",source.get("script"));
        source.put("scriptBrief",Map.of("idea","拿起信","characterCount",1,"sceneCount",1,"durationSeconds",12,
                "genre","","characters","","scenes","","props","","dialogueStyle",""));
        var continued=shot();continued.put("sources",List.of(piece("beat-3",5,5,0,6)));
        var result=validate("STORYBOARD",source,List.of(shot(),continued),6);
        var context=(Map<?,?>)result.get("compatibility");var scope=(Map<?,?>)context.get("sourceScope");
        assertEquals(12.0,context.get("targetDurationSeconds"));assertEquals(12.0,scope.get("targetDurationSeconds"));
        var changed=new LinkedHashMap<>((Map<String,Object>)source.get("scriptBrief"));changed.put("durationSeconds",18);source.put("scriptBrief",changed);
        assertEquals(18.0,StudioTargetDuration.resolve(source));assertEquals(12.0,scope.get("targetDurationSeconds"));
    }
    @Test void selectedRefinementValidatesOnlyItsFrozenLengthWhileKeepingTheFullFilmTargetInProvenance() {
        var source=source();source.put("settings",Map.of("durationSeconds",15,"targetDurationSeconds",12));
        var target=authored(shot(),"one");source.put("shots",List.of(target));source.put("targetShots",List.of(target));
        var proposal=shot();proposal.put("id","one");
        var result=validate("STORYBOARD_REFINE",source,List.of(proposal),6);var context=(Map<?,?>)result.get("compatibility");
        assertEquals(12.0,context.get("targetDurationSeconds"));assertEquals(6.0,context.get("scopeDurationSeconds"));
        proposal.put("durationSeconds",5);proposal.put("sources",List.of(piece("beat-2",0,11,0,3),piece("beat-3",0,5,3,5)));
        var invalid=assertThrows(BusinessException.class,()->validate("STORYBOARD_REFINE",source,List.of(proposal),6));
        assertTrue(invalid.getMessage().contains("冻结总时长6秒"));
    }
    @Test void knownPropsSceneAndSameIdentityLookDeriveOnlyRealAssetIdsAndRejectAnUnrelatedLook() {
        var proposal=shot();proposal.put("linkedAssetIds",List.of("model-invented-id"));var result=first(validate("STORYBOARD",source(),List.of(proposal),6));
        assertEquals(List.of("信"),result.get("props"));assertEquals(Map.of("甲","甲雨衣"),result.get("characterLooks"));assertEquals(List.of("room","letter","look"),result.get("linkedAssetIds"));
        proposal.put("characterLooks",Map.of("甲","乙"));assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(proposal),6));
        var foreign=shot();foreign.put("props",List.of("不存在的剑"));assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(foreign),6));
    }
    @Test void dialogueSpeechTicksMatchOriginalTimingAndOverloadedReplyIsNotShortenedOrRetried() {
        assertEquals(3,CompatibleStoryboardPolicy.speechTicks("😀，！"));assertEquals(13,CompatibleStoryboardPolicy.speechTicks("一二三四。"));
        assertEquals(58,CompatibleStoryboardPolicy.speechTicks("一".repeat(23)));assertEquals(61,CompatibleStoryboardPolicy.speechTicks("一".repeat(24)));
        var overloaded=shot();overloaded.put("sources",List.of(piece("beat-2",0,11,0,2),piece("beat-3",0,5,2,6)));
        assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(overloaded),6));
    }
    @Test void timelineMustStartAtZeroRemainContinuousAndEndAtTheIntegerShotDuration() {
        for(var ranges:List.of(List.of(piece("beat-2",0,11,1,4),piece("beat-3",0,5,4,6)),List.of(piece("beat-2",0,11,0,3),piece("beat-3",0,5,4,6)),List.of(piece("beat-2",0,11,0,3),piece("beat-3",0,5,3,5)))) {
            var proposal=shot();proposal.put("sources",ranges);assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(proposal),6));
        }
    }
    @Test void wholeActionMayContinueWithoutRepeatingSourceCharactersButCannotBeCutInHalf() {
        var source=source();var first=shot();var continued=shot();continued.put("sources",List.of(piece("beat-3",5,5,0,6)));continued.put("visual","延续前镜已开始的动作");
        assertDoesNotThrow(()->validate("STORYBOARD",source,List.of(first,continued),6));
        var cut=shot();cut.put("sources",List.of(piece("beat-2",0,11,0,3),piece("beat-3",0,2,3,6)));var next=shot();next.put("sources",List.of(piece("beat-3",2,5,0,6)));
        assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(cut,next),6));
    }
    @Test void detailOnlyFillsBlanksAndRetainsAuthoredPromptIdentityLinksAndExcludedAssets() {
        var source=source();var target=authored(shot(),"one");target.put("title","作者标题");target.put("visual","作者画面");target.put("prompt","用户手工全文");target.put("promptOverride",true);target.put("linkedAssetIds",List.of("letter"));target.put("excludedAssetIds",List.of("room"));
        source.put("shots",List.of(target));source.put("targetShots",List.of(target));var proposal=shot();proposal.put("id","one");proposal.put("title","AI改名");proposal.put("scene","外星");proposal.put("visual","AI重写");proposal.put("characterLooks",Map.of("甲","乙"));proposal.put("prompt","模型不能替换");
        var output=first(validate("STORYBOARD_DETAIL",source,List.of(proposal),6));assertEquals("作者标题",output.get("title"));assertEquals("作者画面",output.get("visual"));assertEquals("客厅",output.get("scene"));assertEquals(Map.of("甲","甲雨衣"),output.get("characterLooks"));
        assertFalse(output.containsKey("prompt"));assertEquals(List.of("letter","look"),output.get("linkedAssetIds"));
    }
    @Test void adjacentDialogueStartsFromPreviousVisualStateAndKeepsTheOriginalTiming() {
        String script="【场景：客厅】\n甲：你等我吗？\n乙：嗯。\n甲拿起信。";
        var source=source();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));
        var before=shot();var after=shot();
        before.put("characters",List.of("甲","乙"));after.put("characters",List.of("甲","乙"));
        before.put("endState","甲手上空着，信留在桌上，乙看向甲");
        before.put("sources",List.of(piece("beat-2",0,5,0,6)));
        after.put("startState","甲已拿起信");after.put("cameraPosition","侧方俯拍");after.put("shotSize","特写");
        after.put("sources",List.of(piece("beat-3",0,2,0,2),piece("beat-4",0,5,2,6)));
        var result=validate("STORYBOARD",source,List.of(before,after),6);
        var next=(Map<?,?>)((List<?>)result.get("shots")).getLast();
        assertEquals("continue",next.get("transition"));
        assertEquals(before.get("endState"),next.get("startState"));
        assertEquals(before.get("cameraPosition"),next.get("cameraPosition"));
        assertEquals(before.get("shotSize"),next.get("shotSize"));
        assertEquals(after.get("visual"),next.get("visual"));
        assertEquals(JSON.readTree(JSON.writeValueAsString(after.get("sources"))),JSON.readTree(JSON.writeValueAsString(next.get("sources"))));
        assertTrue(((String)next.get("firstFramePrompt")).contains("信留在桌上"));

        String cut="【场景：客厅】\n甲：你等我吗？\n镜头：切至乙的背影。\n乙：嗯。\n甲拿起信。";
        source.put("script",cut);source.put("analysedScript",cut);source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(cut));
        before.put("sources",List.of(piece("beat-2",0,5,0,5),piece("beat-3",0,7,5,6)));
        after.put("sources",List.of(piece("beat-4",0,2,0,2),piece("beat-5",0,5,2,6)));
        var explicit=(Map<?,?>)((List<?>)validate("STORYBOARD",source,List.of(before,after),6).get("shots")).getLast();
        assertEquals("rebuild",explicit.get("transition"));
        assertEquals("侧方俯拍",explicit.get("cameraPosition"));
    }
    @Test void detailKeepsAuthoredStaticFrameAndProviderProjectionCarriesItWithoutPrivateMedia() {
        var source=source();var target=authored(shot(),"one");
        String authoredFrame="甲站在桌边左侧，信平放桌上尚未拿起；窗光从左侧进入，背景客厅保留原布置。";
        target.put("firstFramePrompt",authoredFrame);target.put("imageUrl","https://private.invalid/reference");
        source.put("targetShots",List.of(target));var proposal=shot();proposal.put("id","one");proposal.put("firstFramePrompt","模型建议的不同构图");
        var output=first(validate("STORYBOARD_DETAIL",source,List.of(proposal),6));
        assertEquals(authoredFrame,output.get("firstFramePrompt"));
        var projected=CompatibleStoryboardPolicy.providerShots(List.of(target)).getFirst();
        assertEquals(authoredFrame,projected.get("firstFramePrompt"));assertFalse(projected.containsKey("imageUrl"));
    }
    @Test void selectedRefineReturnsOnlyThatExactShotAndResetsAnUnsafeCameraContinuation() {
        var source=source();var before=shot();before.put("sources",List.of(piece("beat-2",0,11,0,3)));before.put("durationSeconds",3);var a=authored(before,"one");
        var selected=shot();selected.put("sources",List.of(piece("beat-3",0,5,0,3)));selected.put("durationSeconds",3);var b=authored(selected,"two");source.put("shots",List.of(a,b));source.put("targetShots",List.of(b));
        selected.put("id","two");selected.put("cameraPosition","俯视");selected.put("transition","continue");var output=validate("STORYBOARD_REFINE",source,List.of(selected),6);
        assertEquals(1,((List<?>)output.get("shots")).size());assertEquals("two",first(output).get("id"));assertEquals("rebuild",first(output).get("transition"));
        assertTrue(((List<?>)output.get("diagnostics")).stream().anyMatch(value->"CONTINUITY_RESET".equals(((Map<?,?>)value).get("code"))));
    }
    @Test void minimalUnnamedIdeaCanPlanWithNoAssetNoInventedRoleAndNeutralOrEmptyScene() {
        for(String scene:List.of("","未指定场景","未标记场景")) {
            String script="起身跳舞";var source=new LinkedHashMap<String,Object>();source.put("script",script);source.put("analysedScript",script);source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("assets",List.of());source.put("settings",Map.of());source.put("shots",List.of());
            var proposal=shot();proposal.put("title","起身跳舞");proposal.put("visual","按原文起身后跳舞");proposal.put("startState","尚未起身");proposal.put("endState","已起身并开始跳舞");proposal.put("scene",scene);proposal.put("characters",List.of());proposal.put("props",List.of());proposal.put("characterLooks",Map.of());proposal.put("sources",List.of(piece("beat-1",0,4,0,6)));proposal.remove("shotSize");proposal.remove("camera");proposal.remove("cameraPosition");
            var result=validate("STORYBOARD_SPLIT",source,List.of(proposal),null);assertEquals("PLAN",((Map<?,?>)result.get("compatibility")).get("stage"));assertEquals(List.of(),first(result).get("linkedAssetIds"));assertFalse(first(result).containsKey("camera"));
        }
    }
    @Test void modelInputContainsOnlyAuthoringDataAndFailureRetainsOneOriginalReplyWithScopeDiagnostics() {
        var source=source();var assets=CompatibleStoryboardPolicy.providerAssets(source.get("assets"));assertFalse(assets.getFirst().containsKey("imageUrl"));
        assertFalse(CompatibleStoryboardPolicy.providerSettings(source.get("settings")).containsKey("video"));
        var authored=authored(shot(),"one");authored.put("imageUrl","https://private.invalid/actual");authored.put("originalRequest",Map.of("system","PRIVATE_SENTINEL"));
        var sent=CompatibleStoryboardPolicy.providerShots(List.of(authored));assertFalse(sent.getFirst().containsKey("imageUrl"));assertFalse(sent.getFirst().containsKey("originalRequest"));
        source.put("compatibleStoryboardContext",CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6));String raw=" invalid raw \n";
        var failure=CompatibleStoryboardPolicy.failure(source,raw,"原文缺失");assertEquals(raw,failure.get("modelResponse"));assertEquals(false,failure.get("modelResponseTruncated"));assertEquals("VIMIX_COMPAT",((Map<?,?>)failure.get("compatibility")).get("origin"));
        assertEquals("error",((Map<?,?>)((List<?>)failure.get("diagnostics")).getFirst()).get("severity"));
    }
    @Test void providerSuppliesExactUtf16LengthsAndProductionDialogueBudgetsWithoutMutatingOriginalBeats() {
        String text="一二😀……，三。";
        var beat=new LinkedHashMap<String,Object>();beat.put("id","b");beat.put("kind","dialogue");beat.put("text",text);
        beat.put("sourceLengthUtf16",999);beat.put("minimumDialogueSeconds",0);beat.put("spokenCharacterCount",999);
        var sent=CompatibleStoryboardPolicy.providerBeats(List.of(beat)).getFirst();
        assertEquals(text.length(),sent.get("sourceLengthUtf16"));
        assertEquals(3L,sent.get("spokenCharacterCount"));
        assertEquals(CompatibleStoryboardPolicy.speechTicks(text)/10.0,sent.get("minimumDialogueSeconds"));
        assertEquals(999,beat.get("sourceLengthUtf16"));assertEquals(999,beat.get("spokenCharacterCount"));
    }
    @Test void invalidWholeActionRangesAndDialogueCapacityExposeOnlyControlledCoordinates() {
        var source=source();var wrong=shot();wrong.put("sources",List.of(piece("beat-2",0,53,0,3),piece("beat-3",0,5,3,6)));
        var range=assertThrows(BusinessException.class,()->validate("STORYBOARD",source,List.of(wrong),6));
        assertTrue(range.getMessage().contains("第1镜beat-2"));assertTrue(range.getMessage().contains("[0,53)"));assertTrue(range.getMessage().contains("长度为11"));
        var rushed=shot();rushed.put("sources",List.of(piece("beat-2",0,11,0,1),piece("beat-3",0,5,1,6)));
        var capacity=assertThrows(BusinessException.class,()->validate("STORYBOARD",source(),List.of(rushed),6));
        assertTrue(capacity.getMessage().contains("最低需要2.7秒"));assertTrue(capacity.getMessage().contains("当前时码[0,1]"));
        var retained=CompatibleStoryboardPolicy.failure(source,"{\"shots\":[],\"warnings\":[\"时长冲突：12秒无法自然演完\",\"Bearer private-secret\",\"https://private.invalid\"]}",capacity);
        assertEquals(List.of("时长冲突：12秒无法自然演完"),retained.get("warnings"));
        assertTrue(CompatibleStoryboardPolicy.diagnosticMessage(retained).contains("第1镜"));
        assertFalse(((List<?>)retained.get("diagnostics")).toString().contains("private"));
        var unexpected=CompatibleStoryboardPolicy.failure(source,"",new IllegalStateException("private token https://secret.invalid"));
        assertFalse(CompatibleStoryboardPolicy.diagnosticMessage(unexpected).contains("private"));
    }
}
