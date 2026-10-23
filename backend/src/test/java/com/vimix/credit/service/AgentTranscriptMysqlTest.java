package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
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
}
