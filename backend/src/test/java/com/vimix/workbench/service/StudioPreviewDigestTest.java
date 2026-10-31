package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class StudioPreviewDigestTest {
    private final StudioVideoBindingService bindings=new StudioVideoBindingService(mock(StudioCompositionMapper.class),mock(CreationStudioMapper.class),JsonMapper.builder().build(),Clock.systemUTC());

    private Map<String,Object> document() {
        return bindings.read("""
                {"script":"打开盒子再检查细节","storyboardSourceScript":"打开盒子再检查细节","assets":[],
                 "settings":{"aspectRatio":"9:16","visualStyle":"写实","video":{"referenceMode":"all"}},
                 "shots":[{"id":"a","durationSeconds":4,"transition":"rebuild","visual":"打开盒盖","firstFrameAssetId":501},
                          {"id":"b","durationSeconds":4,"transition":"continue","visual":"保持盒盖打开"},
                          {"id":"c","durationSeconds":3,"transition":"rebuild","visual":"独立细节镜头"}]}
                """);
    }

    @Test void previewAssetBindingsAndResignedUrlsDoNotChangeAuthoredShotOrItsContinuationDigest() {
        var doc=document();var first=bindings.fingerprint(doc,"a");var next=bindings.fingerprint(doc,"b");
        var shot=bindings.shot(doc,"a");shot.put("imageAssetId",701);shot.put("videoAssetId",702);
        shot.put("imageUrl","/preview/image?exp=1");shot.put("videoUrl","/preview/video?exp=1");
        assertEquals(first,bindings.fingerprint(doc,"a"));assertEquals(next,bindings.fingerprint(doc,"b"));
        shot.put("imageAssetId",801);shot.put("videoAssetId",802);
        shot.put("imageUrl","/preview/image?exp=999");shot.put("videoUrl","/preview/video?exp=999");
        assertEquals(first,bindings.fingerprint(doc,"a"));assertEquals(next,bindings.fingerprint(doc,"b"));
    }

    @Test void controlledFirstFrameAndRealAuthoredChangesStillInvalidateAffectedChain() {
        var doc=document();var first=bindings.fingerprint(doc,"a");var next=bindings.fingerprint(doc,"b");var cut=bindings.fingerprint(doc,"c");
        bindings.shot(doc,"a").put("firstFrameAssetId",502);
        assertNotEquals(first,bindings.fingerprint(doc,"a"));assertNotEquals(next,bindings.fingerprint(doc,"b"));assertEquals(cut,bindings.fingerprint(doc,"c"));
        doc=document();first=bindings.fingerprint(doc,"a");bindings.shot(doc,"a").put("visual","用户改为关闭盒盖");
        assertNotEquals(first,bindings.fingerprint(doc,"a"));
    }
}
