package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Frozen source/binding/raw contract only; rC/VE/jE parsing is tested against the original frontend engine. */
class OriginalAssetDescriptionRequestTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    static Map<String,Object> source(String kind) {
        return new LinkedHashMap<>(Map.of("schemaVersion",1,"script","林夏拿起信。","assets",List.of(Map.of(
                "id","actor","kind",kind,"name"," 原目标 ","description"," 原描述 ","identityLocked",true,"assetId",12,
                "imageUrl","/actual.png","referenceImages",List.of("/ref.png"))),"settings",Map.of("visualStyle","水彩")));
    }
    static Map<String,Object> request(Map<String,Object> source) {
        var asset=(Map<?,?>)((List<?>)source.get("assets")).getFirst();
        String kind=switch((String)asset.get("kind")){case "character"->"characters";case "scene"->"scenes";case "prop"->"props";default->throw new IllegalArgumentException();};
        var style=Map.of("presetId","custom","customPrompt","水彩");var project=new LinkedHashMap<String,Object>();
        project.put("id","4");project.put("scriptText",source.get("script"));project.put("visualStyle",style);
        for(String category:List.of("characters","scenes","props"))project.put(category,category.equals(kind)?source.get("assets"):List.of());
        var value=new LinkedHashMap<String,Object>();value.put("version",1);value.put("mode","original-asset-description-v1");
        value.put("system","原 $E system\n");value.put("content"," 原 VE content \n");value.put("maxOutputTokens",8192);
        value.put("outputContract",Map.of("kind","asset-description","assetKind",kind,"assetName",asset.get("name"),"visualStyle",style));
        value.put("modelId","10");value.put("singleRequestKey","request_test_1");value.put("sourceScript",source.get("script"));value.put("sourceAssets",source.get("assets"));value.put("sourceSettings",source.get("settings"));
        value.put("input",Map.of("project",project,"target",Map.of("id",asset.get("id"),"kind",kind,"name",asset.get("name"),"description",asset.get("description"))));
        return copy(value);
    }
    static Map<String,Object> copy(Map<String,Object> value) {return JSON.readValue(JSON.writeValueAsString(value),MAP);}
    @Test void allThreeOriginalDescriptionKindsBindTheSavedTargetAndAllowLockedUploadedAssets() {
        for(String kind:List.of("character","scene","prop")) {
            var source=source(kind);var request=request(source);String before=JSON.writeValueAsString(request);
            assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request,source));assertEquals(before,JSON.writeValueAsString(request));
        }
    }
    @Test void targetAndFrozenProjectMustMatchTheCurrentSavedSourceWithoutRenamingOrSwappingKinds() {
        var source=source("character");var request=request(source);
        for(var field:Map.<String,Object>of("id","missing","kind","scenes","name","改名","description","改描述").entrySet()) {
            var changed=copy(request);((Map<String,Object>)((Map<?,?>)changed.get("input")).get("target")).put(field.getKey(),field.getValue());
            assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(changed,source),field.getKey());
        }
        var changed=copy(request);((Map<String,Object>)((Map<?,?>)changed.get("input")).get("project")).put("characters",List.of());
        assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(changed,source));
        var live=copy(source);live.put("script","已更新剧本");assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(request,live));
    }
    @Test void originalSingleDescriptionDoesNotAcceptContinuationFieldsOrAnInventedOutputLimit() {
        var source=source("character");var request=request(source);
        for(var field:Map.<String,Object>of("attempt",1,"priorResponses",List.of(),"parentTaskId",42L,"maxOutputTokens",32768).entrySet()) {
            var changed=copy(request);changed.put(field.getKey(),field.getValue());assertThrows(BusinessException.class,()->CreationStudioAiService.validateOriginalRequest(changed,source),field.getKey());
        }
        var empty=source("prop");empty.put("script","");assertDoesNotThrow(()->CreationStudioAiService.validateOriginalRequest(request(empty),empty),"rC can optimize an existing asset without a screenplay");
    }
    @Test void rawReplyIsRetainedVerbatimWithoutInventingASecondRequestOrBackendDescriptionParser() {
        for(String raw:List.of(" \n{\"description\":\"优化文字\"}\n ","```json\n{\"characters\":["," 原上游诊断 "))
            assertEquals(Map.of("originalResponse",raw),CreationStudioAiResult.validate(JSON,"ORIGINAL_ASSET_DESCRIPTION",JSON.writeValueAsString(source("character")),raw));
    }
}
