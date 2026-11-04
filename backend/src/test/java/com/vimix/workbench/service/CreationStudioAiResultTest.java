package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioAiResultTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private final Map<String,Object> document=Map.of("script","【场景：咖啡店】\n林夏：你好😀。\n林夏拿起信。", "beats",List.of(
            Map.of("id","b1","kind","dialogue","text","你好😀。","speaker","林夏"),
            Map.of("id","b2","kind","action","text","林夏拿起信。")),"assets",List.of());

    @Test void directorDetailPreservesExactSourceRangesStaticFrameAndProvidedCameraWithoutExtraPromptFields() {
        var pieces=List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5));var proposal=shot(pieces);
        String first="林夏在咖啡店桌前，信留在桌上尚未被拿起，保持已有角色与场景设定。";
        String dynamic="林夏先说出原句，随后伸手接触桌上的信，将信从桌面拿起；镜末保持持信状态。";
        proposal.put("visual",dynamic);proposal.put("firstFramePrompt",first);proposal.put("shotSize","中景");
        proposal.put("cameraPosition","平视");proposal.put("camera","保持同一机位，完整观察说话及拿信动作");
        var source=new LinkedHashMap<String,Object>(document);source.put("settings",Map.of("targetDurationSeconds",5,"targetDurationSourceScript",document.get("script")));
        var result=CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal))));
        var output=(Map<?,?>)((List<?>)result.get("shots")).getFirst();
        assertEquals(dynamic,output.get("visual"));assertEquals(first,output.get("firstFramePrompt"));assertEquals(pieces,output.get("sources"));
        assertEquals(proposal.get("camera"),output.get("camera"));assertEquals("林夏拿起信",output.get("endState"));
        assertFalse(output.containsKey("dialogue"));assertFalse(output.containsKey("prompt"));assertEquals(5.0,output.get("durationSeconds"));
    }

    @Test void assetEvidenceAndIdentityAreVerifiedAndUnknownAssetIdsCannotBeInjected() {
        var asset=new LinkedHashMap<String,Object>(Map.of("kind","character","name","林夏","description","原文未说明年龄与服装", "sourceText","林夏：你好😀。","assetId",999,"imageUrl","https://foreign.invalid/person.png"));
        var result=validate("ASSETS",Map.of("assets",List.of(asset),"warnings",List.of("外观未说明")));
        var normalized=(Map<?,?>)((List<?>)result.get("assets")).getFirst();
        assertFalse(normalized.containsKey("assetId"));assertFalse(normalized.containsKey("imageUrl"));
        asset.put("sourceText","新来的王先生");assertThrows(BusinessException.class,()->validate("ASSETS",Map.of("assets",List.of(asset))));
    }
    @Test void invalidKindsDuplicateAssetsAndIdentityCyclesAreRejected() {
        var asset=new LinkedHashMap<String,Object>(Map.of("kind","character","name","林夏","description","青年","sourceText","林夏"));
        assertThrows(BusinessException.class,()->validate("ASSETS",Map.of("assets",List.of(asset,asset))));
        asset.put("kind","animal");assertThrows(BusinessException.class,()->validate("ASSETS",Map.of("assets",List.of(asset))));
        var one=Map.of("kind","character","name","林夏","description","青年","sourceText","林夏","identityName","夏");
        var two=Map.of("kind","character","name","夏","description","青年","sourceText","夏","identityName","林夏");
        assertThrows(BusinessException.class,()->validate("ASSETS",Map.of("assets",List.of(one,two))));
    }
    @Test void storyboardCoversOriginalDialogueAndActionsWithoutRewriting() {
        var result=validate("STORYBOARD",Map.of("shots",List.of(shot(List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5))))));
        var shot=(Map<?,?>)((List<?>)result.get("shots")).getFirst();
        assertEquals("同场连续动作",shot.get("visual"));
        assertEquals(2,((List<?>)shot.get("sources")).size());
        assertFalse(shot.containsKey("dialogue"));
        assertFalse(shot.containsKey("firstFramePrompt"),"Legacy visual must never be silently copied into the static frame");
    }
    @Test void staticFirstFrameKeepsCompositionLightAndBackgroundWithoutReplacingDynamicAction() {
        var proposal=shot(List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5)));
        String first="林夏坐在画面左侧三分之一，信仍平放在木桌上尚未拿起。\n窗在右后方，侧逆光照亮发缘，背景咖啡杯和墙面虚化。";
        proposal.put("firstFramePrompt",first);proposal.put("visual","林夏说完原句，然后伸手拿起信，保持原文动作顺序");
        var result=validate("STORYBOARD",Map.of("shots",List.of(proposal)));
        var normalized=(Map<?,?>)((List<?>)result.get("shots")).getFirst();
        assertEquals(first,normalized.get("firstFramePrompt"));
        assertEquals(proposal.get("visual"),normalized.get("visual"));
        proposal.put("firstFramePrompt","光".repeat(2001));
        assertThrows(BusinessException.class,()->validate("STORYBOARD",Map.of("shots",List.of(proposal))));
        proposal.put("firstFramePrompt",123);
        assertThrows(BusinessException.class,()->validate("STORYBOARD",Map.of("shots",List.of(proposal))));
    }
    @Test void missingDuplicatedReorderedOrOutOfRangeSourceCannotPass() {
        for(List<Map<String,Object>> sources:List.of(
                List.of(piece("b1",0,5,0,5)),
                List.of(piece("b2",0,6,0,5),piece("b1",0,5,0,5)),
                List.of(piece("b1",0,7,0,2),piece("b2",0,6,2,5)),
                List.of(piece("b1",0,5,0,2),piece("b1",0,5,2,3),piece("b2",0,6,3,5))))
            assertThrows(BusinessException.class,()->validate("STORYBOARD",Map.of("shots",List.of(shot(sources)))));
    }
    @Test void surrogateSplitsAndOverlappingOrOverlongTimelineAreRejected() {
        for(List<Map<String,Object>> sources:List.of(
                List.of(piece("b1",0,3,0,1),piece("b1",3,5,1,2),piece("b2",0,6,2,5)),
                List.of(piece("b1",0,5,0,3),piece("b2",0,6,2,5)),
                List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,6))))
            assertThrows(BusinessException.class,()->validate("STORYBOARD",Map.of("shots",List.of(shot(sources)))));
    }
    @Test void unknownOnscreenCharacterCannotBeInvented() {
        var shot=shot(List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5)));shot.put("characters",List.of("新角色"));
        assertThrows(BusinessException.class,()->validate("STORYBOARD",Map.of("shots",List.of(shot))));
    }
    @Test void sourceWhitespaceIsNotTrimmedOrChanged() {
        var source=Map.of("script","林夏： 你好。 ","beats",List.of(Map.of("id","b1","text"," 你好。 ","kind","dialogue")));
        assertDoesNotThrow(()->CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(shot(List.of(piece("b1",0,5,0,5))))))));
    }
    @Test void invalidJsonOrOversizedReplyIsNotPublished() {
        assertThrows(RuntimeException.class,()->CreationStudioAiResult.validate(json,"ASSETS",json.writeValueAsString(document),"我已经帮你生成了"));
        assertThrows(RuntimeException.class,()->CreationStudioAiResult.validate(json,"ASSETS",json.writeValueAsString(document),"x".repeat(1000001)));
    }
    @Test void validStoryboardFollowedByAssistantCommentaryIsStillRejectedWithoutRelaxingSourceValidation() {
        String candidate=json.writeValueAsString(Map.of("shots",List.of(shot(List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5))))));
        assertDoesNotThrow(()->CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(document),candidate));
        assertThrows(RuntimeException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(document),candidate+"\n附加说明不属于结构化结果"));
    }
    @Test void singleDescriptionUsesOriginalTargetAndRejectsOtherFieldsOrEmptyText() {
        var source=new LinkedHashMap<String,Object>(document);
        source.put("targetAsset",Map.of("id","actor-1","kind","character","name"," 林夏 ","description","原来的描述"));
        var result=CreationStudioAiResult.validate(json,"ASSET_DESCRIPTION",json.writeValueAsString(source),"{\"description\":\"静态服装与外观\"}");
        var item=(Map<?,?>)result.get("assetDescription");
        assertEquals("actor-1",item.get("id"));assertEquals(" 林夏 ",item.get("name"));
        assertEquals("静态服装与外观",item.get("description"));assertFalse(result.containsKey("assets"));
        for(var invalid:List.of(Map.of("description",""),Map.of("description","新描述","name","换一个人"),Map.of("description","x".repeat(2001))))
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_DESCRIPTION",json.writeValueAsString(source),json.writeValueAsString(invalid)));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_DESCRIPTION",json.writeValueAsString(document),"{\"description\":\"缺少目标\"}"));
    }
    @Test void storyboardHonorsFrozenVideoDurationAndRetainsLegacyThirtySecondValidation() {
        var source=new LinkedHashMap<String,Object>(document);source.put("storyboardVideoLimitSeconds",6);
        var shot=shot(List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5)));
        shot.put("durationSeconds",7);
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(shot)))));
        assertDoesNotThrow(()->validate("STORYBOARD",Map.of("shots",List.of(shot))));
        shot.put("durationSeconds",6);shot.put("shotSize","中景");shot.put("camera","缓慢推进");shot.put("cameraPosition","平视");
        var result=CreationStudioAiResult.validate(json,"STORYBOARD",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(shot))));
        var normalized=(Map<?,?>)((List<?>)result.get("shots")).getFirst();assertEquals("平视",normalized.get("cameraPosition"));
        shot.put("camera","x".repeat(161));assertThrows(BusinessException.class,()->validate("STORYBOARD",Map.of("shots",List.of(shot))));
    }
    @Test void auditRequiresCompleteParagraphAndPropCoverageAndPreservesFrozenCorrectionIdentity() {
        var source=auditSource(false);var result=CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(source),json.writeValueAsString(auditResult()));
        var correction=(Map<?,?>)((List<?>)result.get("corrections")).getFirst();
        assertEquals("letter",correction.get("id"));assertEquals(" 原信封 ",correction.get("originalDescription"));
        assertFalse(correction.containsKey("assetId"));assertFalse(correction.containsKey("imageUrl"));
        var addition=(Map<?,?>)((List<?>)result.get("additions")).getFirst();assertEquals("【场景：咖啡店】",addition.get("sourceText"));
        assertEquals(3,((List<?>)result.get("coverage")).size());assertEquals("letter",((Map<?,?>)((List<?>)result.get("propChecks")).getFirst()).get("id"));
    }
    @Test void auditRejectsMissingDuplicateUnknownCoverageAndUnverifiedPropState() {
        var source=auditSource(false);
        for(var patch:List.of(Map.of("coverage",List.of()),Map.of("coverage",List.of(
                Map.of("sourceId",1,"assets",List.of()),Map.of("sourceId",1,"assets",List.of()),Map.of("sourceId",3,"assets",List.of()))),
                Map.of("propChecks",List.of()),Map.of("propChecks",List.of(Map.of("name","信","fitsAllUses",false,"uses",List.of(),"changeNames",List.of()))))) {
            var raw=auditResult();raw.putAll(patch);
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(source),json.writeValueAsString(raw)));
        }
        var raw=auditResult();raw.put("coverage",List.of(Map.of("sourceId",1,"assets",List.of(Map.of("kind","prop","name","未补全的剑"))),
                Map.of("sourceId",2,"assets",List.of()),Map.of("sourceId",3,"assets",List.of())));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(source),json.writeValueAsString(raw)));
    }
    @Test void auditRejectsLockedCorrectionsFabricatedEvidenceAndTargetInjection() {
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(auditSource(true)),json.writeValueAsString(auditResult())));
        for(var correction:List.of(Map.of("kind","prop","name","信","description","更清楚","sourceQuote","完全不存在的事件"),
                Map.of("kind","prop","name","信","description","更清楚","sourceQuote","林夏拿起信。","id","foreign"))) {
            var raw=auditResult();raw.put("corrections",List.of(correction));
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(auditSource(false)),json.writeValueAsString(raw)));
        }
    }
    @Test void auditMayAssociateNewCharacterOutfitToAnExistingIdentityWithoutDuplicatingThatIdentity() {
        var raw=auditResult();raw.put("additions",List.of(Map.of("kind","character","name","林夏雨衣","description","原文人物的中性造型","sourceQuote","林夏：你好😀。","identityName","林夏")));
        var result=CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(auditSource(false)),json.writeValueAsString(raw));
        assertEquals("林夏",((Map<?,?>)((List<?>)result.get("additions")).getFirst()).get("identityName"));
        raw.put("additions",List.of(Map.of("kind","character","name","林夏雨衣","description","中性造型","sourceQuote","林夏：你好😀。","identityName","不存在的主身份")));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ASSET_AUDIT",json.writeValueAsString(auditSource(false)),json.writeValueAsString(raw)));
    }
    @Test void targetedRefinementOnlyReturnsTheOriginalTargetAndKeepsEverySourceRange() {
        var source=refineSource();var proposal=shot(List.of(piece("b1",0,5,0,5)));proposal.put("id","local-first");
        proposal.put("visual","缓慢推近说话者，保留当前空间");proposal.put("camera","缓慢推近");proposal.put("prompt","AI不能覆盖手写要求");
        var result=CreationStudioAiResult.validate(json,"STORYBOARD_REFINE",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal))));
        var normalized=(Map<?,?>)((List<?>)result.get("shots")).getFirst();assertEquals("local-first",normalized.get("id"));
        assertEquals("缓慢推近",normalized.get("camera"));assertFalse(normalized.containsKey("prompt"));
        assertEquals(List.of(piece("b1",0,5,0,5)),normalized.get("sources"));
        assertDoesNotThrow(()->CreationStudioAiResult.validate(json,"STORYBOARD_DETAIL",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal)))));
    }
    @Test void targetedRefinementRejectsChangedIdsSourceRangesMissingTargetsAndModelOverflow() {
        for(var replacement:List.of(Map.of("id","different"),Map.of("sources",List.of(piece("b1",0,4,0,5))),Map.of("durationSeconds",7))) {
            var proposal=shot(List.of(piece("b1",0,5,0,5)));proposal.put("id","local-first");proposal.putAll(replacement);
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD_REFINE",json.writeValueAsString(refineSource()),json.writeValueAsString(Map.of("shots",List.of(proposal)))));
        }
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD_REFINE",json.writeValueAsString(refineSource()),"{\"shots\":[]}"));
    }
    @Test void splitAndRegenerateRemainFullCoverageOperations() {
        for(String operation:List.of("STORYBOARD_SPLIT","STORYBOARD_REGENERATE")) {
            assertDoesNotThrow(()->validate(operation,Map.of("shots",List.of(shot(List.of(piece("b1",0,5,0,2),piece("b2",0,6,2,5)))))));
            assertThrows(BusinessException.class,()->validate(operation,Map.of("shots",List.of(shot(List.of(piece("b1",0,5,0,5)))))));
        }
    }
    @Test void refinementRetainsLegalActionContinuationMarkersButNeverAcceptsEmptyDialogue() {
        var source=new LinkedHashMap<String,Object>(document);
        source.put("targetShots",List.of(Map.of("id","continued-action","timeline",List.of(Map.of(
                "sourceBeatId","b2","sourceStart",6,"sourceEnd",6,"actionContinuation",true)))));
        var proposal=shot(List.of(piece("b2",6,6,0,5)));proposal.put("id","continued-action");
        var result=CreationStudioAiResult.validate(json,"STORYBOARD_REFINE",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal))));
        var normalized=(Map<?,?>)((List<?>)result.get("shots")).getFirst();assertEquals(List.of(piece("b2",6,6,0,5)),normalized.get("sources"));
        source.put("targetShots",List.of(Map.of("id","continued-action","timeline",List.of(Map.of(
                "sourceBeatId","b1","sourceStart",5,"sourceEnd",5,"actionContinuation",true)))));
        proposal.put("sources",List.of(piece("b1",5,5,0,5)));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD_REFINE",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal)))));
        source.put("targetShots",List.of(Map.of("id","continued-action","timeline",List.of(Map.of(
                "sourceBeatId","b2","sourceStart",6,"sourceEnd",6,"actionContinuation",false)))));
        proposal.put("sources",List.of(piece("b2",6,6,0,5)));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"STORYBOARD_REFINE",json.writeValueAsString(source),json.writeValueAsString(Map.of("shots",List.of(proposal)))));
    }
    private Map<String,Object> auditSource(boolean locked) {
        var source=new LinkedHashMap<String,Object>(document);source.put("assets",List.of(
                Map.of("id","actor","kind","character","name","林夏","description","青年","imageUrl","/original.png","assetId",12),
                Map.of("id","letter","kind","prop","name","信","description"," 原信封 ","identityLocked",locked)));
        return source;
    }
    private static LinkedHashMap<String,Object> auditResult() {
        return new LinkedHashMap<>(Map.of("additions",List.of(Map.of("kind","scene","name","咖啡店","description","咖啡店的固定环境","sourceQuote","【场景：咖啡店】")),
                "corrections",List.of(Map.of("kind","prop","name","信","description","保持信的原始状态","sourceQuote","林夏拿起信。")),
                "coverage",List.of(Map.of("sourceId",1,"assets",List.of()),Map.of("sourceId",2,"assets",List.of(Map.of("kind","character","name","林夏"))),Map.of("sourceId",3,"assets",List.of(Map.of("kind","prop","name","信")))),
                "propChecks",List.of(Map.of("name","信","fitsAllUses",false,"uses",List.of(Map.of("sourceId",3,"state","原始信封")),"changeNames",List.of("信"))),"warnings",List.of()));
    }
    private Map<String,Object> refineSource() {
        var source=new LinkedHashMap<String,Object>(document);source.put("storyboardVideoLimitSeconds",6);
        source.put("targetShots",List.of(Map.of("id","local-first","prompt","用户手写要求","timeline",List.of(Map.of("sourceBeatId","b1","sourceStart",0,"sourceEnd",5)))));
        return source;
    }
    private Map<String,Object> validate(String operation,Object result){return CreationStudioAiResult.validate(json,operation,json.writeValueAsString(document),json.writeValueAsString(result));}
    private static Map<String,Object> piece(String beat,int start,int end,double begin,double finish){return Map.of("beatId",beat,"start",start,"end",end,"startSeconds",begin,"endSeconds",finish);}
    private static LinkedHashMap<String,Object> shot(List<Map<String,Object>> sources){return new LinkedHashMap<>(Map.of("title","镜头1","scene","咖啡店","visual","同场连续动作","durationSeconds",5,"characters",List.of("林夏"),"startState","林夏坐在桌前","endState","林夏拿起信","transition","rebuild","sources",sources));}
}
