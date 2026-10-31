package com.vimix.workbench.service;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
class StudioProgressTextTest {
    @Test void exposesOnlyFixedRecoveryStages() {
        String retry="模型连接暂时中断，正在自动重连（第 1/3 次）";
        assertEquals(retry,StudioProgressText.safe(retry));
        String recovered="模型连接已恢复，继续执行（已自动重连 1 次）";
        assertEquals(recovered,StudioProgressText.safe(recovered));
    }
    @Test void exposesExactPublicTransportStatesAndKeepsLegacyStages() {
        for(String stage:new String[]{"正在连接模型", "模型已连接，等待返回创作结果", "正在接收模型响应，等待完整创作结果", "模型响应中断，正在核实原请求",
                "正在连接模型…", "正在生成回复…", "正在处理任务…"}) assertEquals(stage,StudioProgressText.safe(stage));
        assertEquals(StudioProgressText.WAITING,StudioProgressText.safe("正在接收模型响应，等待完整创作结果：secret"));
    }
    @Test void rejectsRawProviderTextAndInvalidRetryCounters() {
        for(String value:new String[]{"internal reasoning: secret https://provider.invalid/key", "模型连接暂时中断，正在自动重连（第 4/3 次）", "模型连接暂时中断，正在自动重连（第 1/300 次）"})
            assertEquals(StudioProgressText.WAITING,StudioProgressText.safe(value));
        assertEquals(StudioProgressText.WAITING,StudioProgressText.safe(null));
    }
}
