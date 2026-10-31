package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.analysis.service.AnalysisEvidence;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/** 实际 JSON 列和并行回调顺序：失败不能覆盖成功证据，其他用户不能改本单元。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentTranscriptMysqlTest extends SdkBillingMysqlFixture {
    @Test
    void confirmedEvidenceSurvivesLateUnknownAndRemainsOwnerScoped() {
        var unit = unit(500);
        String unknown = "{\"available\":false,\"note\":\"结果待核\",\"segments\":[]}";
        String success = "{\"available\":true,\"note\":\"没有音轨\",\"segments\":[]}";
        assertEquals(0, transcripts.save(unit.unitId(), unit.userId() + 1, success));
        assertNull(transcripts.find(unit.unitId(), unit.userId()));
        assertEquals(1, transcripts.save(unit.unitId(), unit.userId(), unknown));
        assertEquals(1, transcripts.save(unit.unitId(), unit.userId(), success));
        assertEquals(0, transcripts.save(unit.unitId(), unit.userId(), unknown));
        var json = JsonMapper.builder().build();
        assertEquals(json.readTree(success), json.readTree(transcripts.find(unit.unitId(), unit.userId())));
        assertNull(transcripts.find(unit.unitId(), unit.userId() + 1));
    }

    @Test
    void parallelVisualPagesMergeWithoutLosingFramesAndTranscriptUpgradePreservesThem() throws Exception {
        var unit = unit(500);
        String unknown = "{\"available\":false,\"note\":\"待取得转写\",\"segments\":[]}";
        String success = "{\"available\":true,\"note\":\"真实转写\",\"segments\":[{\"text\":\"原始台词\",\"source\":\"ASR\"}]}";
        String first = "{\"durationSec\":8,\"shots\":[{\"startSec\":0,\"endSec\":4},{\"startSec\":4,\"endSec\":8}],"
                + "\"frames\":{\"frame-1\":{\"label\":\"frame-1\",\"shotIndex\":1,\"atSec\":2}}}";
        String second = first.replace("frame-1", "frame-2").replace("\"shotIndex\":1", "\"shotIndex\":2").replace("\"atSec\":2", "\"atSec\":6");
        assertEquals(1, transcripts.save(unit.unitId(), unit.userId(), unknown));
        assertEquals(0, transcripts.mergeVisual(unit.unitId(), unit.userId() + 1, first));
        var go = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> { go.await(); return transcripts.mergeVisual(unit.unitId(), unit.userId(), first); });
            var b = pool.submit(() -> { go.await(); return transcripts.mergeVisual(unit.unitId(), unit.userId(), second); });
            go.countDown();
            assertEquals(1, a.get(10, TimeUnit.SECONDS));
            assertEquals(1, b.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, transcripts.save(unit.unitId(), unit.userId(), success));
        assertEquals(0, transcripts.save(unit.unitId(), unit.userId(), unknown));
        var json = JsonMapper.builder().build();
        String stored = transcripts.find(unit.unitId(), unit.userId());
        var root = json.readTree(stored);
        assertEquals(2, root.path("visualEvidence").path("frames").size());
        assertEquals(2, root.path("visualEvidence").path("frames").path("frame-1").path("atSec").asInt());
        assertEquals(6, root.path("visualEvidence").path("frames").path("frame-2").path("atSec").asInt());
        assertTrue(AnalysisEvidence.transcript(json, stored).available());
        assertEquals("原始台词", AnalysisEvidence.transcript(json, stored).segments().getFirst().text());
    }
}
