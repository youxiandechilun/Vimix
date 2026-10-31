package com.vimix.workbench.service;

import java.util.Set;
import java.util.regex.Pattern;

/** 聊天阶段只显示受控文案，不公开 SDK 工具标识或内部响应。 */
public final class ChatProgressText {
    public static final String GENERATING = "正在生成回复…";
    private static final Set<String> MESSAGES = Set.of(GENERATING, "正在连接模型…", "正在读取项目信息…", "正在保存创作方案…",
            "正在读取视频分析…", "正在提取视频证据…", "正在保存视频分析…", "正在保存创作规则…", "正在读取创作规则…",
            "工具执行完成，正在整理结果…", "工具未完成，正在整理结果…", "正在处理任务…",
            "正在思考并组织回复…", "正在准备下一步操作…", "正在编写本批分镜…", "正在保存本批分镜…",
            "完整方案已保存，正在整理结果…", "正在保存总体方案…");
    private static final Pattern RECOVERING = Pattern.compile("模型连接暂时中断，正在自动重连（第 ([1-9]|1[0-9]|20)/([1-9]|1[0-9]|20) 次）");
    private static final Pattern RECOVERED = Pattern.compile("模型连接已恢复，继续执行（已自动重连 ([1-9]|1[0-9]|20) 次）");
    private static final Pattern PLAN_BATCH = Pattern.compile("已保存 ([1-9][0-9]{0,2}) 个分镜 · ([1-9][0-9]{0,3}(?:\\.[0-9]{1,3})?)(?: / ([1-9][0-9]{0,3}(?:\\.[0-9]{1,3})?))? 秒，正在继续…");

    private ChatProgressText() { }

    public static String safe(String text) {
        if (text == null || text.isBlank()) return null;
        if (MESSAGES.contains(text) || RECOVERED.matcher(text).matches()) return text;
        var batch = PLAN_BATCH.matcher(text);
        if (batch.matches()) {
            int shots = Integer.parseInt(batch.group(1));
            double duration = Double.parseDouble(batch.group(2));
            double target = batch.group(3) == null ? duration : Double.parseDouble(batch.group(3));
            if (shots <= 120 && duration <= target && target <= 7200) return text;
        }
        var matcher = RECOVERING.matcher(text);
        return matcher.matches() && Integer.parseInt(matcher.group(1)) <= Integer.parseInt(matcher.group(2))
                ? text : GENERATING;
    }
}
