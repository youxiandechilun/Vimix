package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ChatProgressTextTest {
    @Test
    void acceptsOnlyBoundedFactsFromSavedPlanBatches() {
        for (String text : new String[]{"已保存 12 个分镜 · 63.123 / 378.58 秒，正在继续…",
                "已保存 120 个分镜 · 7200 秒，正在继续…", "正在保存本批分镜…", "完整方案已保存，正在整理结果…"}) {
            assertEquals(text, ChatProgressText.safe(text));
        }
    }

    @Test
    void rejectsInventedPercentagesInvalidCountersAndArbitraryResultText() {
        for (String text : new String[]{"已保存 121 个分镜 · 63 / 378.58 秒，正在继续…",
                "已保存 0 个分镜 · 63 秒，正在继续…", "已保存 12 个分镜 · 380 / 378.58 秒，正在继续…",
                "已保存 12 个分镜 · 7201 秒，正在继续…", "已保存 12 个分镜 · NaN 秒，正在继续…",
                "已保存 12 个分镜 · 63 秒，正在继续… private-result", "已完成 50%", "private-result"}) {
            assertEquals(ChatProgressText.GENERATING, ChatProgressText.safe(text));
        }
    }
}
