package com.vimix.workbench.service;

import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;

/** 图片只编排起始画面，视频编排动作、边界状态和真实台词；配音/后期不再停留在方案说明里。 */
final class VideoPromptCompiler {
    private static final String ACTUAL_FRAME_POLICY = "【实际末帧优先】输入图是已经交付的真实0秒状态。若它与方案起始姿势不同，"
            + "必须从图中真实站位、肢体姿态、持物关系和运动阶段平滑接入本镜动作，不先倒回方案姿势，不重演已经完成的动作。"
            + "这不允许省略本镜要求的行进路径、关键动作或结果，也不能改写本镜目标。";
    private VideoPromptCompiler() { }
    static String continuationPrompt(String prompt) {
        String value=prompt==null ? "" : prompt;
        return value.contains(ACTUAL_FRAME_POLICY) ? value : value+"\n\n"+ACTUAL_FRAME_POLICY;
    }
    /** Narrative place keys may stay stable while the user replaces the actual room. */
    static String sceneReplacement(String prompt,VideoExecution execution,java.util.List<Long> sceneAssets) {
        if(sceneAssets.isEmpty())return prompt;
        String target="本镜已绑定的场景参考图（素材"+sceneAssets.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining("、"))+"）";
        String value=prompt==null?"":prompt;
        if(execution!=null && execution.scene()!=null && !execution.scene().isBlank()
                && java.util.Objects.equals(execution.startScene(),execution.endScene())) {
            // Same-place movement also uses the replaced room. Only exact place labels are projected; routes,
            // endpoints, timings, physical actions and acceptance points are retained.
            value=value.replace(execution.scene(),target);
            if(execution.startScene()!=null&&!execution.startScene().isBlank())value=value.replace(execution.startScene(),target);
        }
        return "【用户已替换本镜场景】"+target+"决定实际空间、门窗位置、背景布局、固有家具、装饰与光线。"
                +"人物参考只锁定人物及其服饰，不把人物设定图背景混入场景。除本镜另有明确绑定或要求保留的独立商品道具外，不自行添加场景参考中没有的家具或装饰。"
                +"叙事地点名称仅用于镜头衔接，不能把旧地点的类型或旧布景重新生成；保留以下动作、移动路径与时间要求。\n\n"+value;
    }
    static String image(ShotRow shot, boolean hasReferences, boolean fromPrevious) {
        VideoExecution execution = VideoExecution.read(shot.executionJson());
        StringBuilder text = new StringBuilder("生成本镜开始时的一张静态首帧，不是动作结束帧，不制作拼图、字幕或文字标签。\n");
        if (hasReferences) text.append("使用全部输入参考素材锁定各自人物/商品，不把不同角色合并，不复制参考图的文字。\n");
        if (fromPrevious) {
            boolean cut=execution!=null && execution.continuity()!=null && "CUT".equals(execution.continuity().type());
            if(cut) {
                text.append("第一张输入为前段最后实际画面，用于保留人物身份与已经发生的事件；其他输入为本镜明确引用的素材。\n");
                append(text,"明确切镜依据",execution.continuity().cutReason());
                text.append("仅按上述明确的时间跳跃或蒙太奇依据切换场景和姿态；若依据是抵达后换机位，则保持已经抵达的地点、站位与持物手。不能借切镜省略用户要求的实际行进，也不能提前画成本镜结束动作。\n");
            } else text.append("第一张输入为前段最后实际画面，保留已经发生的动作结果、实际地点、相对站位和持物手；其他输入为本镜明确引用的素材。切机位只改变观察角度，不能重置动作或把人物提前移到尚未抵达的地点，也不能提前画成本镜的结束动作。\n");
        }
        if (execution != null) {
            if(execution.motionRequired())text.append("【动态安全构图】本镜的景别与取景目标保持有效。若要求头部或双手完整入画，机位、主体比例与周围留白必须按后续动作的最大高度和宽度设计，"
                    +"不能只让当前俯身、低头的起始姿态刚好入画，导致抬身或伸臂时出界。保留后退所需的可见空间；有意拍手臂等局部特写时只保障该局部，不强行把画外头部拉入。"
                    +"这仅用于安排构图空间：当前仍只画0秒起始姿态，不提前画提袖、持物或移动已经完成的结果。\n");
            append(text,"首帧所在场景",execution.startScene()); append(text,"景别",execution.shotSize());
            append(text,"机位",execution.cameraPosition()); append(text,"机位与运镜",execution.camera());
            if (execution.continuity()!=null && execution.continuity().travel())
                text.append("这是行进镜头的起点：首帧必须仍在出发处，目的地只能在实际行进后抵达。目的地素材用于路径与环境衔接，不能把人物提前画到终点。\n");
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
            append(text,"场景",execution.scene()); append(text,"景别",execution.shotSize());
            append(text,"机位",execution.cameraPosition()); append(text,"机位与运镜",execution.camera());
            append(text,"0秒起始状态",execution.startState()); append(text,"镜末必须到达的状态",execution.endState());
            if (execution.continuity()!=null) {
                var link=execution.continuity();
                append(text,"叙事衔接",link.type()); append(text,"实际起点",link.fromScene()); append(text,"实际终点",link.toScene());
                append(text,"可见行进路径",link.route()); append(text,"动作起因",link.cause()); append(text,"可见动作结果",link.result());
                append(text,"切镜依据",link.cutReason());
                if(link.travel()) text.append("必须从起点开始，连续拍出沿路径移动、经过连接处并抵达终点；不能用跳切、淡化或人物已在终点的首帧代替路程。保持前镜角色身份、相对站位、持物手和运动方向。\n");
            }
            text.append("人物入场需有可见来路，离场需有实际移动；状态变化和物品位置或归属的改变必须有画面中的起因和动作，不能靠下一镜突然换姿态宣告结果。\n");
            for (var cue:execution.speech()) {
                boolean separate="SYNTHESIZED".equals(cue.source());
                text.append(cue.startMs()/1000.0).append("—").append(cue.endMs()/1000.0).append("秒，")
                    .append(cue.speaker()).append("，");
                if (separate) {
                    text.append(cue.kind().equals("OFFSCREEN_DIALOGUE") ? "画外人物声音" : "画外旁白")
                        .append("由后期独立配音添加，本次只生成匹配动作的环境声和音效；画内人物不说话、不随画外声音张嘴，不生成额外人声或背景人声。\n");
                } else {
                    text.append(cue.kind().equals("DIALOGUE") ? "画内人物对白，由视频同时生成可听见的声音和匹配口型；只有本句说话者开口，听者不跟口型"
                            : "画外声音，画内人物不跟口型")
                        .append("，用原句对应的语言清楚说出：『").append(cue.text()).append("』，中文使用自然普通话。不得改词、漏字或添加别的对白。\n");
                }
            }
            if (!execution.speech().isEmpty() && execution.speech().stream().noneMatch(c->"NATIVE".equals(c.source())))
                text.append("本次视频原声仅包含环境声与动作音效，没有旁白、对白、演唱或可辨识的人声。\n");
            if (!execution.effects().isEmpty()) text.append("本次只生成正常彩色原片，禁止在生成模型内切黑白或渐变回彩；黑白区间由本地后期准确执行，这一要求覆盖前文的颜色时点描述。\n");
            for (String check:execution.acceptance()) append(text,"内容验收点",check);
        }
        if (execution==null || execution.speech().isEmpty()) {
            if (shot.copyText()!=null && !shot.copyText().isBlank()) append(text,"必须真实可听见的原文，不得改写",shot.copyText());
            else text.append("本镜没有人物台词，不新增对白。\n");
        }
        text.append("不生成画面文字，字幕由后期根据用户显式设置处理。单段只推进本镜动作，不能用跳姿态或长时间静止替代动作。");
        return continuous ? continuationPrompt(text.toString()) : text.toString();
    }
    private static void append(StringBuilder text,String name,String value) {
        if (value!=null && !value.isBlank()) text.append(name).append("：").append(value).append('\n');
    }
}
