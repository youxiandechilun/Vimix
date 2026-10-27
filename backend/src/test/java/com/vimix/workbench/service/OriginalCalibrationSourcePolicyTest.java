package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Exact source projection only; actual A5/gC prompts and parser are exercised by the original frontend kernel tests. */
class OriginalCalibrationSourcePolicyTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };

    static Map<String,Object> source(String template,int preferred) {
        var source=new LinkedHashMap<String,Object>();source.put("schemaVersion",1);source.put("script","林夏：你好。");
        source.put("assets",List.of(Map.of("id","actor","kind","character","name","林夏","description","原设定","identityId","actor","voiceDescription","平静","imageUrl","/actor.png")));
        source.put("settings",Map.of("visualStyle","真人写实","inference",Map.of("template",template,"preferredDuration",preferred,"stateReviewMode","same")));
        var view=Map.<String,Object>of("id","one","title","招呼","prompt","原分镜提示词","durationSeconds",15,"imageUrl","/old.png","videoCandidateId",42);
        source.put("shots",List.of(view));
        var nativeShot=Map.<String,Object>of("title","招呼","sceneName","客厅","visual","林夏说话","dialogue","你好。","prompt","原分镜提示词",
                "durationSeconds",15,"timeline",List.of(Map.of("startSeconds",0,"endSeconds",15,"action","林夏说话")),"imageUrl","/native.png","videoTaskId","upstream-real-task");
        source.put("originalStoryboard",Map.of("version",1,"sourceScript",source.get("script"),"template",template,
                "packed",Map.of("durationSeconds",preferred,"shots",List.of(nativeShot)),"shotIds",List.of("one"),
                "editorFingerprint",JSON.writeValueAsString(List.of(Map.of("id","one","title","招呼","prompt","原分镜提示词","durationSeconds",15)))));
        return source;
    }
    static Map<String,Object> request(Map<String,Object> source,String projectId,String key,int attempt,Long parent,String raw) {
        var settings=(Map<?,?>)source.get("settings");var inference=(Map<?,?>)settings.get("inference");var template=(String)inference.get("template");
        int preferred=((Number)inference.get("preferredDuration")).intValue(),duration=preferred;
        if(List.of("智能导演分镜","短剧专用15秒分镜","短剧专用30秒分镜").contains(template))duration=preferred==30?30:15;
        else if(List.of("短剧专用","短剧15秒分镜专用").contains(template))duration=15;
        var scope=new LinkedHashMap<String,Object>();scope.put("modelId","10");scope.put("duration",duration);scope.put("template",template);
        scope.put("stateReviewModelId","10");scope.put("directorSettings",Map.of("duration",preferred==30?30:15,"timingMode","fixed","density","compact"));
        var project=new LinkedHashMap<String,Object>();project.put("id",projectId);project.put("scriptText",source.get("script"));project.put("visualStyle",settings.get("visualStyle"));
        project.put("characters",((List<?>)source.get("assets")).stream().filter(item->"character".equals(((Map<?,?>)item).get("kind"))).toList());
        project.put("scenes",List.of());project.put("props",List.of());
        var state=(Map<?,?>)source.get("originalStoryboard");var packed=(Map<?,?>)state.get("packed");
        var nativeShot=new LinkedHashMap<String,Object>((Map<String,Object>)((List<?>)packed.get("shots")).getFirst());nativeShot.put("id","one");project.put("storyboards",List.of(nativeShot));
        var signature=new LinkedHashMap<String,Object>();signature.put("projectId",projectId);signature.put("script",source.get("script"));signature.put("visualStyle",settings.get("visualStyle"));
        for(String field:List.of("modelId","duration","template","stateReviewModelId"))signature.put(field,scope.get(field));
        var actor=(Map<?,?>)((List<?>)project.get("characters")).getFirst();signature.put("characters",List.of(Map.of("id",actor.get("id"),"name",actor.get("name"),"description",actor.get("description"))));signature.put("scenes",List.of());signature.put("props",List.of());
        if("智能导演分镜".equals(template)) {signature.put("directorSettings",scope.get("directorSettings"));var identity=new LinkedHashMap<String,Object>();for(String field:List.of("id","identityId","lookStage","lookEvidence","voiceDescription"))if(actor.containsKey(field))identity.put(field,actor.get(field));signature.put("identities",List.of(identity));}
        var semanticShot=new LinkedHashMap<>(nativeShot);semanticShot.remove("imageUrl");semanticShot.remove("videoTaskId");
        var value=new LinkedHashMap<String,Object>();value.put("version",1);value.put("mode","original-storyboard-calibration-v1");value.put("template",template);
        value.put("attempt",attempt);value.put("singleRequestKey",key);value.put("modelId","10");if(parent!=null)value.put("parentTaskId",parent);
        value.put("system","原 A5 system\n");value.put("content",attempt==1?"原 k5 首轮":"原 k5 第二轮");value.put("maxOutputTokens",8192);
        value.put("input",Map.of("project",project,"scope",scope));value.put("inputSignature",JSON.writeValueAsString(signature));value.put("shotsSignature",JSON.writeValueAsString(List.of(semanticShot)));
        value.put("sourceScript",source.get("script"));value.put("sourceAssets",source.get("assets"));value.put("sourceSettings",source.get("settings"));value.put("sourceShots",source.get("shots"));value.put("sourceOriginalState",source.get("originalStoryboard"));
        value.put("priorResponses",attempt==1?List.of():List.of(raw));return copy(value);
    }
    static Map<String,Object> copy(Map<String,Object> value) {return JSON.readValue(JSON.writeValueAsString(value),MAP);}
    private static Map<String,Object> nativeShot(Map<String,Object> value) {return (Map<String,Object>)((List<?>)((Map<?,?>)((Map<?,?>)value.get("originalStoryboard")).get("packed")).get("shots")).getFirst();}
    private static Map<String,Object> asset(Map<String,Object> value) {return (Map<String,Object>)((List<?>)value.get("assets")).getFirst();}

    @Test void acceptsEveryOriginalTemplateDurationProjectionWithoutRewritingFrozenEvidence() {
        for(String template:List.of("标准分镜","自由创作","老马AI短剧","短剧专用","短剧15秒分镜专用","短剧专用15秒分镜","短剧专用30秒分镜","智能导演分镜"))
            for(int duration:List.of(10,15,30)) {
                var source=source(template,duration);var request=request(source,"4","first_calibration_4",1,null,null);String before=JSON.writeValueAsString(request);
                assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source),template+duration);assertEquals(before,JSON.writeValueAsString(request));
            }
    }
    @Test void actualImageAndVideoReferencesMayChangeWithoutTheR5FullMediaLock() {
        var source=source("标准分镜",15);var request=request(source,"4","first_calibration_4",1,null,null);var current=copy(source);
        nativeShot(current).put("imageUrl","/new-native.png");nativeShot(current).put("videoTaskId","upstream-new-task");
        var view=(Map<String,Object>)((List<?>)current.get("shots")).getFirst();view.put("imageCandidateId",88);view.put("videoCandidateId",99);view.put("videoUrl","/new.mp4");view.put("firstFrameSignatureVersion",2);
        asset(current).put("imageUrl","/new-actor.png");asset(current).put("identityLocked",true);
        assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,current));
    }
    @Test void onlyTheTwoNativeYsFieldsAreExcludedAndNoOtherStructureCanDrift() {
        var source=source("标准分镜",15);var request=request(source,"4","first_calibration_4",1,null,null);
        for(Consumer<Map<String,Object>> mutation:List.<Consumer<Map<String,Object>>>of(
                value->nativeShot(value).put("durationSeconds",30),value->nativeShot(value).put("referenceImages",List.of("/ref.png")),
                value->nativeShot(value).put("videoUrl","/unexpected.mp4"),value->nativeShot(value).put("prompt","改稿"),
                value->asset(value).put("description","不同设定"),value->value.put("script","不同剧本"),
                value->((Map<String,Object>)value.get("settings")).put("visualStyle",Map.of("name","不同风格")))) {
            var current=copy(source);mutation.accept(current);assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,current));
        }
    }
    @Test void identityMetadataEntersOdOnlyForTheIntelligentDirectorTemplate() {
        for(String template:List.of("标准分镜","智能导演分镜")) {
            var source=source(template,15);var request=request(source,"4","first_calibration_4",1,null,null);var current=copy(source);asset(current).put("voiceDescription","改变声线");
            if("智能导演分镜".equals(template))assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,current));
            else assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,current));
        }
    }
    @Test void calibrationDoesNotRejectAnUnchangedManualNativeShotOrPretendToParseTheRawReply() {
        var source=copy(source("标准分镜",15));nativeShot(source).put("promptOrigin","manual");
        var request=request(source,"4","first_calibration_4",1,null,null);var stable=source;
        assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,stable));
        for(String raw:List.of(" invalid JSON \n","```json\n{\"changes\":[]"," 原校准诊断 "))
            assertEquals(Map.of("originalResponse",raw),CreationStudioAiResult.validate(JSON,"ORIGINAL_STORYBOARD_CALIBRATION",JSON.writeValueAsString(source),raw));
    }
    @Test void immutablePackedHistoryIdIsReboundToTheAuthoringIdAndEmptyPromptIsRetained() {
        var source=copy(source("标准分镜",15));nativeShot(source).put("id","historical-upstream-id");nativeShot(source).put("prompt","");
        var request=request(source,"4","first_calibration_4",1,null,null);
        assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source));
        var input=(Map<?,?>)((Map<?,?>)request.get("input")).get("project");var shot=(Map<?,?>)((List<?>)input.get("storyboards")).getFirst();
        assertEquals("one",shot.get("id"));assertEquals("",shot.get("prompt"));
        assertEquals("historical-upstream-id",nativeShot(source).get("id"));
    }
    @Test void forgedSignaturesAndNonNativeMessagesAreRejectedBeforeAnyHostSubmission() {
        var source=source("标准分镜",15);var request=request(source,"4","first_calibration_4",1,null,null);
        for(var mutation:Map.<String,Object>of("shotsSignature","[]","inputSignature","{}","maxOutputTokens",8191,"attempt",2,"parentTaskId",42).entrySet()) {
            var value=copy(request);value.put(mutation.getKey(),mutation.getValue());assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(value,source),mutation.getKey());
        }
        var value=copy(request);var project=(Map<String,Object>)((Map<?,?>)value.get("input")).get("project");
        ((Map<String,Object>)((List<?>)project.get("storyboards")).getFirst()).put("durationSeconds",30);
        assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(value,source));
    }
}
