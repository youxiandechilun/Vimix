package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OriginalStoryboardStaticFramesTest {
    @Test void unrelatedAndHistoricalContractsNeverChangeTheExactNativeSystem() {
        String system=" \n原版system\t ";
        for(String operation:List.of("ORIGINAL_STORYBOARD","ORIGINAL_ASSETS","ORIGINAL_STORYBOARD_REORDER","ORIGINAL_STORYBOARD_CALIBRATION")) {
            assertEquals(system,OriginalStoryboardStaticFrames.instructions(operation,Map.of("system",system)));
            assertEquals(system,OriginalStoryboardStaticFrames.instructions(operation,Map.of("system",system,
                    "outputContract",Map.of("kind","asset-coverage"))));
        }
    }
    @Test void originalStaticFramesAreNeverAppliedToAssetsRepairsOrNormalStoryboardOperations() {
        var request=Map.<String,Object>of("system","native","outputContract",Map.of("kind","vimix-original-shot-details","version",1));
        for(String operation:List.of("ORIGINAL_ASSETS","ORIGINAL_STORYBOARD_REORDER","ORIGINAL_STORYBOARD_CALIBRATION","STORYBOARD"))
            assertThrows(BusinessException.class,()->OriginalStoryboardStaticFrames.instructions(operation,request),operation);
    }
}
