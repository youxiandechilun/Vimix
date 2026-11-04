package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StudioScriptTimingPolicyTest {
    private static final String CURRENT_SHORT_SCRIPT="""
            【场景：演唱会散场通道】
            追星女孩小满抱着应援灯牌，匆匆捡起滚到脚边的一张工作证。歌手陆星从通道拐角出来，停下脚步。

            陆星：你捡到我的证了？

            小满认出他，愣了一瞬，把证递过去。

            小满：奇遇算不算……先帮你找回工作证？

            【场景：空荡的舞台】
            陆星把应援灯牌翻到背面，写下签名，递还给小满。小满抬头，舞台灯忽然亮起一盏。

            陆星：今晚，你来开场。

            小满握住灯牌，踏上舞台中央。

            小满：那我唱给你听。
            """.strip();
    private static Map<String,Object> source(String script,int seconds) {
        var source=new LinkedHashMap<String,Object>();source.put("script",script);source.put("scriptBrief",brief(seconds));
        source.put("settings",Map.of("targetDurationSeconds",seconds,"targetDurationSourceScript",script));return source;
    }
    private static Map<String,Object> brief(int seconds) {
        return Map.of("idea","追星女孩的奇遇","characterCount",2,"sceneCount",2,"durationSeconds",seconds,
                "genre","","characters","","scenes","","props","","dialogueStyle","");
    }
    @Test void current203CharacterScriptHas32SpokenCharactersAndNineSecondsRatherThanTreatingActionAsSpeech() {
        assertEquals(203,CURRENT_SHORT_SCRIPT.length());var source=source(CURRENT_SHORT_SCRIPT,12);var before=source.toString();
        var budget=StudioScriptTimingPolicy.dialogueBudget(CURRENT_SHORT_SCRIPT,12);
        assertEquals(32L,budget.get("spokenCharacterCount"));assertEquals(4,budget.get("dialogueCount"));
        assertEquals(9.0,((Number)budget.get("minimumDialogueSeconds")).doubleValue());
        assertEquals(3.0,((Number)budget.get("remainingSecondsForActions")).doubleValue());assertEquals(false,budget.get("exceedsTarget"));
        assertDoesNotThrow(()->StudioScriptTimingPolicy.validateScreenplay(source,CURRENT_SHORT_SCRIPT));
        assertDoesNotThrow(()->StudioScriptTimingPolicy.preflightStoryboard(source));assertEquals(before,source.toString());
        var fullStoryBudget=StudioScriptTimingPolicy.dialogueBudget(CURRENT_SHORT_SCRIPT,24);
        assertEquals(15.0,((Number)fullStoryBudget.get("remainingSecondsForActions")).doubleValue());
        assertDoesNotThrow(()->StudioScriptTimingPolicy.preflightStoryboard(source(CURRENT_SHORT_SCRIPT,24)));
    }
    @Test void newDraftReportsTightActionReserveWithoutChangingTextOrBlockingCreation() {
        assertEquals(8,StudioScriptTimingPolicy.authoringBudget(45,6).get("minimumShotCount"));
        assertEquals(30,StudioScriptTimingPolicy.authoringBudget(45,null).get("maxShotDurationSeconds"));
        var shortSource=source(CURRENT_SHORT_SCRIPT,12);
        shortSource.put(StudioScriptTimingPolicy.AUTHORING_BUDGET,StudioScriptTimingPolicy.authoringBudget(12,6));
        var before=shortSource.toString();
        String warning=StudioScriptTimingPolicy.validateScreenplay(shortSource,CURRENT_SHORT_SCRIPT);
        assertTrue(warning.contains("原句对白和停顿至少占9秒"));assertTrue(warning.contains("余3秒安排4段动作及1次换场"));
        assertEquals(before,shortSource.toString());
        assertDoesNotThrow(()->StudioScriptTimingPolicy.preflightStoryboard(shortSource));
        var roomySource=source(CURRENT_SHORT_SCRIPT,24);
        roomySource.put(StudioScriptTimingPolicy.AUTHORING_BUDGET,StudioScriptTimingPolicy.authoringBudget(24,null));
        assertNull(StudioScriptTimingPolicy.validateScreenplay(roomySource,CURRENT_SHORT_SCRIPT));
    }
    @Test void provableDialogueOverflowFailsBothCreationResultAndNewStoryboardWithoutChangingSourceOrTarget() {
        String script="【场景：通道】\n小满："+"你好".repeat(30)+"。";var source=source(script,10);var before=source.toString();
        var creation=assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.validateScreenplay(source,script));
        assertTrue(creation.getMessage().contains("14.6秒"));assertTrue(creation.getMessage().contains("创作目标10秒"));
        assertEquals("SCRIPT_DIALOGUE_BUDGET",assertInstanceOf(CompatibleStoryboardPolicy.ResultFailure.class,creation).reasonCode);
        var planning=assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.preflightStoryboard(source));
        assertTrue(planning.getMessage().contains("尚未提交新的分镜文字任务"));assertEquals(before,source.toString());
        source.put("beats",java.util.List.of());assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.preflightStoryboard(source));
    }
    @Test void canonicalParserExcludesHeadingsDefinitionAndReservedActionLabelsButRetainsSpeakerNotesAndNarration() {
        String script="\uFEFF## 【场景：通道】\r\n人物：小满（青年）\r\n道具：灯牌\r\n动作：先站定，随后抬手。\r\n字幕：这里的说明不是对白\r\n小满（轻声）：你Ａ2👋，\u00a0好。\r\nV.O.：再见。";
        var budget=StudioScriptTimingPolicy.dialogueBudget(script,12);
        assertEquals(2,budget.get("dialogueCount"));assertEquals(6L,budget.get("spokenCharacterCount"));
        assertEquals(2.1,((Number)budget.get("minimumDialogueSeconds")).doubleValue());
    }
    @Test void perUtterancePausesAndRoundingAreSharedWithTheActualStoryboardRule() {
        String script="【场景：通道】\n"+"小满：啊。\n".repeat(20);var budget=StudioScriptTimingPolicy.dialogueBudget(script,10);
        assertEquals(20,budget.get("dialogueCount"));assertEquals(12.0,((Number)budget.get("minimumDialogueSeconds")).doubleValue());
        assertTrue((Boolean)budget.get("exceedsTarget"));assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.preflightStoryboard(source(script,10)));
    }
    @Test void actionOnlyProseAndLocalActionEstimatesNeverBecomeAFalseHardLowerBound() {
        String script="【场景：通道】\n"+"人物站在灯牌旁。".repeat(300);var budget=StudioScriptTimingPolicy.dialogueBudget(script,10);
        assertEquals(0,budget.get("dialogueCount"));assertEquals(0.0,((Number)budget.get("minimumDialogueSeconds")).doubleValue());
        assertDoesNotThrow(()->StudioScriptTimingPolicy.preflightStoryboard(source(script,10)));
    }
    @Test void storyboardTargetMustBeBoundToTheCurrentSourceOrAnUnchangedCreatedDraft() {
        String script="【场景：通道】\n小满："+"你好".repeat(30);var unbound=source(script,10);
        unbound.put("settings",Map.of("durationSeconds",15,"targetDurationSeconds",10,"targetDurationSourceScript","其他原文"));
        assertDoesNotThrow(()->StudioScriptTimingPolicy.preflightStoryboard(unbound));
        unbound.put("scriptDraft",script);assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.preflightStoryboard(unbound));
        unbound.put("scriptDraft","已改过的创作草稿");assertDoesNotThrow(()->StudioScriptTimingPolicy.preflightStoryboard(unbound));
    }
    @Test void invalidBudgetInputsFailAndTheExistingTotalDurationToleranceRemainsConsistent() {
        for(double target:new double[]{0,3601,Double.NaN,Double.POSITIVE_INFINITY})assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.dialogueBudget("甲：你好。",target));
        assertThrows(BusinessException.class,()->StudioScriptTimingPolicy.dialogueBudget("字".repeat(50001),12));
        String script="甲："+"啊".repeat(8); // 2.3 seconds, including the one required pause.
        assertEquals(false,StudioScriptTimingPolicy.dialogueBudget(script,2.2).get("exceedsTarget"));
        assertEquals(true,StudioScriptTimingPolicy.dialogueBudget(script,2.1).get("exceedsTarget"));
    }
}
