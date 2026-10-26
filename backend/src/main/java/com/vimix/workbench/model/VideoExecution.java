package com.vimix.workbench.model;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/** 可编辑且随方案版本保存的执行要求；镜内时码全部从0开始，文字说明不能替代这些执行数据。 */
public record VideoExecution(String transition, String scene, String camera, String firstFramePrompt,
        String startState, String endState, boolean motionRequired, List<Speech> speech,
        List<Effect> effects, List<String> acceptance) {
    public record Speech(String speaker, String voice, String text, int startMs, int endMs, String source, String kind, double speed) {
        public Speech { if (speed==0) speed=1; }
        public Speech(String speaker,String voice,String text,int startMs,int endMs,String source,String kind) {
            this(speaker,voice,text,startMs,endMs,source,kind,1);
        }
    }
    public record Effect(String type, int startMs, int endMs) { }
    private static final JsonMapper JSON = JsonMapper.builder().build();
    public VideoExecution {
        transition = transition == null || transition.isBlank() ? "REBUILD" : transition;
        speech = speech == null ? List.of() : List.copyOf(speech);
        effects = effects == null ? List.of() : List.copyOf(effects);
        acceptance = acceptance == null ? List.of() : List.copyOf(acceptance);
    }
    public static VideoExecution read(String value) {
        if (value == null || value.isBlank()) return null;
        try { return JSON.readValue(value, VideoExecution.class); }
        catch (RuntimeException invalid) { throw bad("镜头执行数据无效，请重新保存方案"); }
    }
    public String json() { return JSON.writeValueAsString(this); }
    public VideoExecution validate(int durationMs, String copy) {
        if (!Set.of("REBUILD", "CONTINUE").contains(transition)) throw bad("镜头衔接请选择重建首帧或末帧续接");
        length(scene, 160); length(camera, 160); length(firstFramePrompt, 2000);
        length(startState, 600); length(endState, 600);
        if (speech.size() > 8 || effects.size() > 16 || acceptance.size() > 12) throw bad("单镜执行条目过多");
        int end = 0;
        for (Speech cue : speech) {
            if (cue == null || cue.text() == null || cue.text().isBlank() || cue.text().length() > 1000
                    || cue.speaker() == null || cue.speaker().isBlank() || cue.speaker().length() > 80
                    || cue.startMs() < end || cue.endMs() <= cue.startMs() || cue.endMs() > durationMs
                    || !Set.of("NATIVE", "SYNTHESIZED").contains(cue.source() == null ? "" : cue.source())
                    || !Set.of("NARRATION", "DIALOGUE", "OFFSCREEN_DIALOGUE").contains(cue.kind() == null ? "" : cue.kind())
                    || !Double.isFinite(cue.speed()) || cue.speed()<.25 || cue.speed()>4
                    || "SYNTHESIZED".equals(cue.source()) && (cue.voice() == null || !cue.voice().matches("[A-Za-z0-9_.-]{1,80}")))
                throw bad("配音需填写说话人、原文、声音来源及不重叠的镜内起止时间，合成配音还需音色");
            end = cue.endMs();
        }
        if (!speech.isEmpty() && !normalized(copy).equals(normalized(String.join("", speech.stream().map(Speech::text).toList()))))
            throw bad("执行对白必须与本段口播原文一致，请同步修改文案和配音条目");
        for (Effect effect : effects) if (effect == null || !"MONOCHROME".equals(effect.type())
                || effect.startMs() < 0 || effect.endMs() <= effect.startMs() || effect.endMs() > durationMs)
            throw bad("黑白效果需使用有效的镜内毫秒区间");
        for (String check : acceptance) { if (check == null || check.isBlank()) throw bad("验收要求不能为空"); length(check, 300); }
        return this;
    }
    public static String normalized(String text) { return text == null ? "" : text.replaceAll("[\\p{P}\\p{Z}\\s]", ""); }
    private static void length(String text, int max) { if (text != null && text.length() > max) throw bad("镜头执行说明超过长度上限"); }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
