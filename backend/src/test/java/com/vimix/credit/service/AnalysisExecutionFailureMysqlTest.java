package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.workbench.service.UserTaskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/** 仅在随机隔离库内建立历史任务，验证只读映射而不重写旧状态、旧诊断或账单。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnalysisExecutionFailureMysqlTest extends SdkBillingMysqlFixture {
    @Test
    void historicalProtocolFailureIsSafelyProjectedWithoutMutatingTheTaskOrAuthorization() {
        var unit = unit(0);
        String detail = "Responses terminal text differs from streamed text";
        sql("UPDATE business_task SET task_type = 'ANALYSIS', status = 'FAILED', error_code = 'NOT_SAVED',"
                + " error_message = '" + detail + "' WHERE id = " + unit.taskId());
        var before = tasks.find(unit.taskId()).orElseThrow();
        var authorization = billing.authorization(before.authorizationId());
        var internal = userTasks.list(unit.userId(), "FAILED", "ANALYSIS", 20, 0).getFirst();
        assertEquals(detail, internal.internalErrorMessage());
        assertFalse(internal.toString().contains(detail));
        var view = new UserTaskService(userTasks).list(unit.userId(), "FAILED", "ANALYSIS", 1, 20).list().getFirst();
        assertEquals("模型服务返回的流式内容与最终结果不一致，分析未完成", view.errorMessage());
        var json = JsonMapper.builder().build();
        String response = json.writeValueAsString(view);
        assertFalse(response.contains(detail));
        assertFalse(json.readTree(response).has("internalErrorMessage"));
        assertEquals(before, tasks.find(unit.taskId()).orElseThrow());
        assertEquals(authorization, billing.authorization(before.authorizationId()));
    }
}
