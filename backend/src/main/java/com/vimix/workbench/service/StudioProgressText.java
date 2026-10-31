package com.vimix.workbench.service;

import java.util.Set;
import java.util.regex.Pattern;

/** Only fixed public task stages may be projected from host progress. Never publish provider text. */
final class StudioProgressText {
    static final String WAITING = "模型任务已启动，等待生成结果…";
    private static final Set<String> STAGES = Set.of("正在连接模型…", "正在生成回复…", "正在处理任务…",
            "正在连接模型", "模型已连接，等待返回创作结果", "正在接收模型响应，等待完整创作结果", "模型响应中断，正在核实原请求");
    private static final Pattern RECOVERING = Pattern.compile("模型连接暂时中断，正在自动重连（第 ([1-9]|1[0-9]|20)/([1-9]|1[0-9]|20) 次）");
    private static final Pattern RECOVERED = Pattern.compile("模型连接已恢复，继续执行（已自动重连 ([1-9]|1[0-9]|20) 次）");
    private StudioProgressText() { }
    static String safe(String text) {
        if (text != null && STAGES.contains(text)) return text;
        if (text != null && RECOVERED.matcher(text).matches()) return text;
        if (text != null) {
            var recovery = RECOVERING.matcher(text);
            if (recovery.matches() && Integer.parseInt(recovery.group(1)) <= Integer.parseInt(recovery.group(2))) return text;
        }
        return WAITING;
    }
}
