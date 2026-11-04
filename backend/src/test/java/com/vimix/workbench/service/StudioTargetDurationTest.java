package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StudioTargetDurationTest {
    private static Map<String,Object> source() {
        var source=new LinkedHashMap<String,Object>();source.put("script","甲拿起信。");source.put("scriptDraft"," \n甲拿起信。\uFEFF");
        source.put("scriptBrief",Map.of("idea","拿起旧信","characterCount",1,"sceneCount",1,"durationSeconds",12,
                "genre","","characters","","scenes","","props","","dialogueStyle",""));
        source.put("settings",Map.of("durationSeconds",15,"storyboardTemplate","FIXED_15"));return source;
    }
    @Test void currentScreenplayKeepsItsBriefTargetWithoutConfusingDirectorSegmentsWithFilmLength() {
        var source=source();assertEquals(12.0,StudioTargetDuration.resolve(source));
        source.put("settings",Map.of("durationSeconds",30,"storyboardTemplate","FIXED_30"));assertEquals(12.0,StudioTargetDuration.resolve(source));
        source.remove("scriptDraft");assertNull(StudioTargetDuration.resolve(source));
        source.put("scriptDraft","另外一份剧本");assertNull(StudioTargetDuration.resolve(source));
        source.put("scriptDraft",source.get("script"));source.put("scriptBrief",Map.of("durationSeconds",12));assertNull(StudioTargetDuration.resolve(source));
    }
    @Test void explicitTargetWinsOnlyForItsBoundScriptAndUnboundExplicitSettingsRemainCompatible() {
        var source=source();
        source.put("settings",Map.of("targetDurationSeconds",20,"targetDurationSourceScript",source.get("script"),"durationSeconds",15));
        assertEquals(20.0,StudioTargetDuration.resolve(source));
        source.put("settings",Map.of("targetDurationSeconds",24));assertEquals(24.0,StudioTargetDuration.resolve(source));
        source.put("settings",Map.of("targetDurationSeconds",20,"targetDurationSourceScript","旧剧本"));assertEquals(12.0,StudioTargetDuration.resolve(source));
        source.put("scriptDraft","旧剧本");assertNull(StudioTargetDuration.resolve(source));
        source.put("settings",Map.of("targetDurationSeconds",20,"targetDurationSourceScript",42));assertThrows(BusinessException.class,()->StudioTargetDuration.resolve(source));
    }
    @Test void invalidActiveExplicitTargetFailsRatherThanFallingBackToAnUnrelatedPreference() {
        for(Object target:List.of(0,-1,3601,"12",true,Double.NaN,Double.POSITIVE_INFINITY)) {
            var source=source();source.put("settings",Map.of("targetDurationSeconds",target));
            assertThrows(BusinessException.class,()->StudioTargetDuration.resolve(source),String.valueOf(target));
        }
    }
    @Test void targetMismatchNeverChangesDurationsOrSourceAndOnlyAllowsPointOneSecondTolerance() {
        var source=source();var shots=List.<Map<String,Object>>of(new LinkedHashMap<>(Map.of("durationSeconds",46)));
        var error=assertThrows(BusinessException.class,()->StudioTargetDuration.validate("STORYBOARD_REGENERATE",source,shots));
        assertTrue(error.getMessage().contains("46秒"));assertTrue(error.getMessage().contains("12秒"));assertEquals(46,shots.getFirst().get("durationSeconds"));
        assertEquals("甲拿起信。",source.get("script"));
        assertDoesNotThrow(()->StudioTargetDuration.validate("STORYBOARD",source,List.of(Map.of("durationSeconds",12.1))));
        assertThrows(BusinessException.class,()->StudioTargetDuration.validate("STORYBOARD",source,List.of(Map.of("durationSeconds",12.101))));
        source.remove("scriptDraft");assertDoesNotThrow(()->StudioTargetDuration.validate("STORYBOARD",source,shots));
    }
    @Test void selectedRefinementPreservesItsFrozenScopeInsteadOfExpandingToTheWholeFilmTarget() {
        var source=source();source.put("targetShots",List.of(Map.of("id","selected","durationSeconds",4)));
        assertEquals(4.0,StudioTargetDuration.scope("STORYBOARD_REFINE",source));
        for(String operation:List.of("STORYBOARD_DETAIL","STORYBOARD_REFINE")) {
            assertDoesNotThrow(()->StudioTargetDuration.validate(operation,source,List.of(Map.of("durationSeconds",4))));
            assertThrows(BusinessException.class,()->StudioTargetDuration.validate(operation,source,List.of(Map.of("durationSeconds",12))));
            var frozen=new LinkedHashMap<String,Object>();StudioTargetDuration.freeze(operation,source,frozen);
            assertEquals(12.0,frozen.get("targetDurationSeconds"));assertEquals(4.0,frozen.get("scopeDurationSeconds"));
        }
    }
}
