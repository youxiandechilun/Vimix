package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Uses the storyboard's dialogue lower bound to assess a new script before production. */
final class StudioScriptTimingPolicy {
    private StudioScriptTimingPolicy() { }
    static final String AUTHORING_BUDGET="scriptProductionBudget";

    static Map<String,Object> authoringBudget(int targetSeconds,Integer videoLimit) {
        int maxShotSeconds=videoLimit==null?30:Math.min(30,videoLimit);
        return Map.of("targetDurationSeconds",targetSeconds,"minShotDurationSeconds",1,"maxShotDurationSeconds",maxShotSeconds,
                "minimumShotCount",(targetSeconds+maxShotSeconds-1)/maxShotSeconds,
                "videoCapabilityKnown",videoLimit!=null,"maximumDialogueCharactersPerSecond",CompatibleStoryboardPolicy.SPEECH_CHARACTERS_PER_SECOND,
                "pauseSecondsPerUtterance",CompatibleStoryboardPolicy.SPEECH_PAUSE_SECONDS);
    }

    static String validateScreenplay(Map<String,Object> source,String screenplay) {
        double target=((Number)CreationStudioScriptPolicy.brief(source.get("scriptBrief"),true).get("durationSeconds")).doubleValue();
        var budget=dialogueBudget(screenplay,target);
        if(Boolean.TRUE.equals(budget.get("exceedsTarget")))throw CompatibleStoryboardPolicy.resultFailure("SCRIPT_DIALOGUE_BUDGET",null,String.format(Locale.ROOT,
                "AI剧本的原句对白与逐句停顿至少需要%s秒，超过创作目标%s秒，且尚未计入动作与换场；原始回包保留，请按目标精简原创剧情与台词，不能留给后续分镜删改原句硬凑时长",
                display((Number)budget.get("minimumDialogueSeconds")),display(target)));
        if(!source.containsKey(AUTHORING_BUDGET))return null;
        int actionCount=(int)budget.get("actionCount"),sceneChanges=(int)budget.get("sceneChanges");
        Number remaining=(Number)budget.get("remainingSecondsForActions");
        // One second per action line and half a second per cut are a screening heuristic only.
        // The required acting time depends on what is happening, and adjoining lines may share a beat.
        if(actionCount>0&&remaining.doubleValue()<actionCount+sceneChanges*0.5)
            return "目标"+display(target)+"秒内，原句对白和停顿至少占"+display((Number)budget.get("minimumDialogueSeconds"))
                    +"秒，余"+display(remaining)+"秒安排"+actionCount+"段动作及"+sceneChanges
                    +"次换场。建议使用前核对连续动作、反应及衔接是否能在余时内演完。";
        return null;
    }

    /** Called only for new full-storyboard submissions, before authorizing a model task. */
    static void preflightStoryboard(Map<String,Object> source) {
        Double target=StudioTargetDuration.resolve(source);
        if(target==null)return;
        if(!(source.get("script") instanceof String script))throw new BusinessException(ErrorCode.BAD_REQUEST,"请提供完整剧本后再生成分镜");
        var budget=dialogueBudget(script,target);
        if(Boolean.TRUE.equals(budget.get("exceedsTarget")))throw new BusinessException(ErrorCode.BAD_REQUEST,String.format(Locale.ROOT,
                "当前原句对白与逐句停顿至少需要%s秒，超过已绑定的目标成片%s秒，且尚未计入动作与换场；请先精简剧本或调整创作目标，原文与目标保持原稿，尚未提交新的分镜文字任务",
                display((Number)budget.get("minimumDialogueSeconds")),display(target)));
    }

    /** Uses the same parser and per-utterance character/tick calculation as storyboard validation. */
    static Map<String,Object> dialogueBudget(String script,double targetSeconds) {
        if(script==null||script.length()>50000||!Double.isFinite(targetSeconds)||targetSeconds<1||targetSeconds>3600)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"剧本与目标时长无效，无法核实对白时间预算");
        long characters=0,ticks=0;int count=0,actions=0,sceneChanges=0;String previousScene=null;
        for(var beat:CompatibleStoryboardPolicy.canonicalBeats(script)) {
            String scene=(String)beat.get("sceneName");
            if(previousScene!=null&&!previousScene.equals(scene))sceneChanges++;
            previousScene=scene;
            if("dialogue".equals(beat.get("kind"))) {
                String text=(String)beat.get("text");
                characters+=CompatibleStoryboardPolicy.spokenCharacterCount(text);
                ticks+=CompatibleStoryboardPolicy.speechTicks(text);count++;
            }else actions++;
        }
        BigDecimal minimum=BigDecimal.valueOf(ticks,1),target=BigDecimal.valueOf(targetSeconds);
        var budget=new LinkedHashMap<String,Object>();budget.put("targetDurationSeconds",targetSeconds);
        budget.put("dialogueCount",count);budget.put("spokenCharacterCount",characters);budget.put("minimumDialogueSeconds",minimum);
        budget.put("actionCount",actions);budget.put("sceneChanges",sceneChanges);
        budget.put("remainingSecondsForActions",target.subtract(minimum));
        // Keep the existing full-film 100ms comparison tolerance; never reject
        // a boundary that the final total-duration validator already accepts.
        budget.put("exceedsTarget",ticks*100-Math.round(targetSeconds*1000)>100);
        return budget;
    }

    private static String display(Number value) {return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();}
}
