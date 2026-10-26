package com.vimix.workbench.service;

import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;

/** 图片只编排起始画面，视频编排动作、边界状态和真实台词；配音/后期不再停留在方案说明里。 */
final class VideoPromptCompiler {
    private VideoPromptCompiler() { }
    static String image(ShotRow shot, boolean hasReferences, boolean fromPrevious) {
        VideoExecution execution = VideoExecution.read(shot.executionJson());
        StringBuilder text = new StringBuilder("生成本镜开始时的一张静态首帧，不是动作结束帧，不制作拼图、字幕或文字标签。\n");
        if (hasReferences) text.append("使用全部输入参考素材锁定各自人物/商品，不把不同角色合并，不复制参考图的文字。\n");
        if (fromPrevious) text.append("第一张输入为前段最后实际画面，用于保持人物外观与空间方向；其他输入为本镜明确引用的素材。按本镜场景和机位重新构建起始画面，不照搬上一段的结束动作。\n");
        if (execution != null) {
            append(text,"场景",execution.scene()); append(text,"机位",execution.camera());
            append(text,"起始状态",execution.startState());
            append(text,"首帧画面",execution.firstFramePrompt()==null || execution.firstFramePrompt().isBlank() ? shot.visual() : execution.firstFramePrompt());
            if (!execution.effects().isEmpty()) text.append("首帧保持正常彩色；黑白参考仅作为构图与材质参考，精确黑白时段由后期处理。\n");
        } else {
            append(text,"本镜画面",shot.visual()); append(text,"原方案画面参考（仅取开始状态）",shot.prompt());
        }
        return text.toString();
    }
    static String video(ShotRow shot, boolean continuous) {
        VideoExecution execution = VideoExecution.read(shot.executionJson());
        StringBuilder text = new StringBuilder(shot.prompt() == null ? "" : shot.prompt());
        text.append("\n\n【本镜执行要求】\n本段时长 ").append(shot.durationMs()/1000.0).append(" 秒，以下时码从本段0秒起算。\n");
        append(text,"画面与动作",shot.visual()); append(text,"声音安排",shot.audioNote());
        if (continuous) text.append("从输入末帧的姿态与运动阶段立即继续，不倒回上一阶段；保持动作轨迹、人物站位和镜头轴线。\n");
        if (execution != null) {
            append(text,"场景",execution.scene()); append(text,"机位",execution.camera());
            append(text,"0秒起始状态",execution.startState()); append(text,"镜末必须到达的状态",execution.endState());
            for (var cue:execution.speech()) {
                text.append(cue.startMs()/1000.0).append("—").append(cue.endMs()/1000.0).append("秒，")
                    .append(cue.speaker()).append("，").append(cue.kind().equals("NARRATION") ? "独立旁白，画内人物不跟口型" : "角色对白，说话者自然连续唇颌联动，听者不跟口型")
                    .append("，原句必须是：『").append(cue.text()).append("』。不得改词或添加别的对白。\n");
                if ("SYNTHESIZED".equals(cue.source())) text.append("本句使用独立配音轨，不另编原声台词。\n");
            }
            if (!execution.effects().isEmpty()) text.append("本次只生成正常彩色原片，禁止在生成模型内切黑白或渐变回彩；黑白区间由本地后期准确执行，这一要求覆盖前文的颜色时点描述。\n");
            for (String check:execution.acceptance()) append(text,"内容验收点",check);
        }
        if (execution==null || execution.speech().isEmpty()) {
            if (shot.copyText()!=null && !shot.copyText().isBlank()) append(text,"必须真实可听见的原文，不得改写",shot.copyText());
            else text.append("本镜没有人物台词，不新增对白。\n");
        }
        text.append("不生成画面文字，字幕由后期根据用户显式设置处理。单段只推进本镜动作，不能用跳姿态或长时间静止替代动作。");
        return text.toString();
    }
    private static void append(StringBuilder text,String name,String value) {
        if (value!=null && !value.isBlank()) text.append(name).append("：").append(value).append('\n');
    }
}
