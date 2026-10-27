package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.CreationStudioAiModels.RunRequest;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioOriginalRequestTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private static final List<String> LEGACY=List.of("短剧15秒分镜专用","老马AI短剧","短剧专用","首尾帧（弯弓重排）","标准分镜","自由创作");

    private Map<String,Object> source() {
        return new LinkedHashMap<>(Map.of("schemaVersion",1,"script","林夏：你好。", "assets",List.of(
                Map.of("id","actor","kind","character","name","林夏","description","用户原设定","imageUrl","/uploaded.png")),
                "settings",Map.of("visualStyle","真人写实","inference",Map.of("template","标准分镜","preferredDuration",15,"stateReviewMode","fast"))));
    }
    private Map<String,Object> request(Map<String,Object> source) {
        var value=new LinkedHashMap<String,Object>();
        value.put("version",1);value.put("template","标准分镜");
        value.put("system","原客户端完整 system\n保留原台词。");value.put("content"," {\"script\":\"林夏：你好。\"} ");
        value.put("sourceScript",source.get("script"));value.put("sourceAssets",source.get("assets"));value.put("sourceSettings",source.get("settings"));
        value.put("input",Map.of("project",Map.of("id","4"),"chunk",source.get("script"),"template","标准分镜"));
        return value;
    }

    @Test void allSixPortableLegacyTemplatesAcceptTheExactStoredSnapshotWithoutRewritingMessages() {
        var source=source();
        for(String template:LEGACY) {
            var request=request(source);request.put("template",template);
            String before=json.writeValueAsString(request);
            assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source),template);
            assertEquals(before,json.writeValueAsString(request));
        }
    }
    @Test void reorderUsesOnlyTheFirstFrozenAttemptAndExactCurrentNativeAndEditorSnapshots() {
        var source=source();source.put("shots",List.of(Map.of("id","one","prompt","原提示词")));
        source.put("originalStoryboard",Map.of("version",1,"rawShots",List.of(),"responseText","原回包"));
        var request=request(source);request.put("mode","original-reorder-v1");request.put("attempt",1);
        request.put("singleRequestKey","request_test_1");request.put("flowKey","request_test_1");request.put("priorResponses",List.of());
        request.put("targetShotIds",List.of("one"));request.put("sourceShots",source.get("shots"));request.put("sourceOriginalState",source.get("originalStoryboard"));
        assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source));
        for(var mutation:Map.<String,Object>of("attempt",2,"priorResponses",List.of("first reply"),"sourceShots",List.of(),
                "sourceOriginalState",Map.of(),"targetShotIds",List.of("one","one"),"flowKey","another_key").entrySet()) {
            var changed=new LinkedHashMap<>(request);changed.put(mutation.getKey(),mutation.getValue());
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(changed,source),mutation.getKey());
        }
        assertEquals(" invalid JSON \n",CreationStudioAiResult.validate(json,"ORIGINAL_STORYBOARD_REORDER",json.writeValueAsString(source)," invalid JSON \n").get("originalResponse"));
    }
    @Test void privateSegmentAndStagedTemplatesCannotBeSentAsPortableTextMessages() {
        var source=source();
        for(String template:List.of("智能导演分镜","短剧专用15秒分镜","短剧专用30秒分镜","short-drama-15","short-drama-30","director-staged-v1","FAKE")) {
            var request=request(source);request.put("template",template);
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,source),template);
        }
    }
    @Test void originalAssetsModesDoNotNeedADirectorTemplateAndKeepTheirExactMessagesAndCaps() {
        var source=source();
        for(var entry:Map.of("asset-extraction-fast",32768,"asset-extraction-single",8192).entrySet()) {
            var request=request(source);request.remove("template");request.put("mode",entry.getKey());
            request.put("modelKey","original-upstream-code");request.put("maxOutputTokens",entry.getValue());
            request.put("input",Map.of("project",Map.of("id","4","scriptText",source.get("script"))));
            String before=json.writeValueAsString(request);
            assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source),entry.getKey());
            assertEquals(before,json.writeValueAsString(request));
            var run=new RunRequest("ORIGINAL_ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,request);
            assertEquals(request,json.readValue(json.writeValueAsString(run),RunRequest.class).originalRequest());
        }
    }
    @Test void originalOutputCapMustBeAnIntegerWithinTheHostAdmissionBounds() {
        var source=source();
        for(String mode:List.of("asset-extraction-fast","asset-extraction-single")) {
            for(Object cap:List.of(0,-1,1.5,new BigDecimal("8192.01"),1000001,Long.MAX_VALUE,"8192",true,Double.NaN,Double.POSITIVE_INFINITY)) {
                var request=request(source);request.put("mode",mode);request.put("maxOutputTokens",cap);
                assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,source),mode+":"+cap);
            }
            for(int cap:List.of(1,8192,32768,1000000)) {
                var request=request(source);request.put("mode",mode);request.put("maxOutputTokens",cap);
                assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source));
            }
        }
        var legacy=request(source);assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(legacy,source));
        legacy.put("maxOutputTokens",null);assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(legacy,source));
        var unknown=request(source);unknown.put("mode","asset-extraction-invented");
        assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(unknown,source));
    }
    @Test void originalAssetsRawResponseBypassesInventedAssetSchemaAndRetainsMalformedModelOutputForRecovery() {
        String source=json.writeValueAsString(source());
        for(String raw:List.of(" \n{\"characters\":[],\"scenes\":[],\"props\":[]}\n ","```json\n{\"characters\":[\n```","模型拒绝，原诊断")) {
            assertEquals(Map.of("originalResponse",raw),CreationStudioAiResult.validate(json,"ORIGINAL_ASSETS",source,raw));
        }
        for(String raw:List.of(" \n", "x".repeat(1000001)))
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ORIGINAL_ASSETS",source,raw));
    }
    @Test void versionMustBeExactlyOneRatherThanANumberTruncatedToOne() {
        var source=source();
        for(Object version:List.of(0,2,1.25,new BigDecimal("1.0001"),"1",true)) {
            var request=request(source);request.put("version",version);
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,source),String.valueOf(version));
        }
        var missing=request(source);missing.remove("version");
        assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(missing,source));
    }
    @Test void sourceScriptAssetsAndAllSettingsMustMatchStoredDocument() {
        var source=source();
        for(var entry:Map.<String,Object>of("sourceScript","林夏：改写。", "sourceAssets",List.of(),
                "sourceSettings",Map.of("visualStyle","水墨")).entrySet()) {
            var request=request(source);request.put(entry.getKey(),entry.getValue());
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,source),entry.getKey());
        }
        var live=source();live.put("assets",List.of(Map.of("id","actor","name","林夏","imageUrl","/replaced.png")));
        assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request(source),live));
        assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request(source),new LinkedHashMap<>(source)));
    }
    @Test void missingWrongTypeEmptyAndOverlongPayloadFieldsAreRejectedBeforeDispatch() {
        var source=source();
        assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(null,source));
        for(String key:List.of("system","content","input")) {
            var missing=request(source);missing.remove(key);
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(missing,source),key);
            var wrong=request(source);wrong.put(key,42);
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(wrong,source),key);
        }
        for(String key:List.of("system","content")) {
            var blank=request(source);blank.put(key," \n\t");
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(blank,source));
            var tooLong=request(source);tooLong.put(key,"x".repeat("system".equals(key)?300001:500001));
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(tooLong,source));
        }
    }
    @Test void rawRepliesIncludingInvalidJsonAndWhitespaceAreRetainedForTheOriginalClientDecoder() {
        String source=json.writeValueAsString(source());
        for(String raw:List.of("\n  {\"shots\":[]}\n", "```json\n{\"shots\":[\n```", "not JSON, 原始诊断。", "x".repeat(1000000))) {
            var result=CreationStudioAiResult.validate(json,"ORIGINAL_STORYBOARD",source,raw);
            assertEquals(Map.of("originalResponse",raw),result);
        }
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ORIGINAL_STORYBOARD",source,null));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ORIGINAL_STORYBOARD",source," \n"));
        assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(json,"ORIGINAL_STORYBOARD",source,"x".repeat(1000001)));
    }
    @Test void legacyRunRequestConstructorsKeepTheirOriginalBytesWithoutNewNullMetadata() {
        String legacy="{\"operation\":\"ASSETS\",\"expectedRevision\":2,\"clientRequestId\":\"request_test_1\",\"textModelId\":10,\"priceVersionId\":20,\"reasoningEffort\":\"high\",\"maxPoints\":30}";
        for(var request:List.of(new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L),
                new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null),
                new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null),
                new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,null))) {
            assertEquals(legacy,json.writeValueAsString(request));
            assertFalse(json.readTree(json.writeValueAsString(request)).has("originalRequest"));
        }
    }
}
