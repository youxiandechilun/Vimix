package com.vimix.workbench.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 成片的 FFmpeg 命令与字幕文件（纯函数，便于测试）：
 * 画面统一为 720x1280、30fps 后按镜头顺序拼接；音轨为各镜原声（没有音轨的镜头补静音）按 clipVolume 混入，
 * 再叠加用户口播与背景音乐（循环到成片长度）；字幕按每镜时长生成 ASS 后烧录。命令须在字幕文件所在目录执行。
 */
final class ComposeCommand {

    /** subtitle 为空表示该镜无字幕。 */
    record Clip(Path file, double durationSec, boolean hasAudio, String subtitle) {
    }

    /** voice／music 为用户音频素材；clipVolume 为各镜原声音量（0—1）。 */
    record Soundtrack(Path voice, Path music, double clipVolume) {
    }

    static final String SUBTITLE_FILE = "subtitles.ass";
    private static final int LINE_CHARS = 14;

    private ComposeCommand() {
    }

    static boolean hasSubtitles(List<Clip> clips) {
        return clips.stream().anyMatch(c -> c.subtitle() != null && !c.subtitle().isBlank());
    }

    static List<String> build(String ffmpeg, List<Clip> clips, Soundtrack sound, Path out) {
        List<String> cmd = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-y"));
        StringBuilder f = new StringBuilder();
        double total = 0;
        for (int i = 0; i < clips.size(); i++) {
            Clip c = clips.get(i);
            cmd.addAll(List.of("-i", c.file().toString()));
            String d = num(c.durationSec());
            f.append('[').append(i).append(":v]scale=720:1280:force_original_aspect_ratio=decrease,")
                    .append("pad=720:1280:(ow-iw)/2:(oh-ih)/2,fps=30,format=yuv420p,setsar=1,trim=duration=").append(d)
                    .append(",setpts=PTS-STARTPTS[v").append(i).append("];");
            if (c.hasAudio()) {
                f.append('[').append(i).append(":a]aresample=48000,aformat=channel_layouts=stereo,apad,atrim=duration=")
                        .append(d).append(",asetpts=PTS-STARTPTS[a").append(i).append("];");
            } else {
                f.append("aevalsrc=0:c=stereo:s=48000:d=").append(d).append("[a").append(i).append("];");
            }
            total += c.durationSec();
        }
        for (int i = 0; i < clips.size(); i++) {
            f.append("[v").append(i).append("][a").append(i).append(']');
        }
        f.append("concat=n=").append(clips.size()).append(":v=1:a=1[vcat][acat];");
        String video = "[vcat]";
        if (hasSubtitles(clips)) {
            f.append("[vcat]subtitles=").append(SUBTITLE_FILE).append("[vsub];");
            video = "[vsub]";
        }
        List<String> mix = new ArrayList<>();
        f.append("[acat]volume=").append(num(sound.clipVolume())).append("[clip];");
        mix.add("[clip]");
        int next = clips.size();
        if (sound.voice() != null) {
            cmd.addAll(List.of("-i", sound.voice().toString()));
            f.append('[').append(next++).append(":a]aresample=48000,aformat=channel_layouts=stereo,atrim=duration=")
                    .append(num(total)).append("[voice];");
            mix.add("[voice]");
        }
        if (sound.music() != null) {
            cmd.addAll(List.of("-stream_loop", "-1", "-i", sound.music().toString()));
            // 有口播时背景音乐压低，避免盖过人声
            f.append('[').append(next).append(":a]aresample=48000,aformat=channel_layouts=stereo,atrim=duration=")
                    .append(num(total)).append(",volume=").append(sound.voice() != null ? "0.25" : "0.6").append("[music];");
            mix.add("[music]");
        }
        f.append(String.join("", mix)).append("amix=inputs=").append(mix.size())
                .append(":duration=first:normalize=0,alimiter=limit=0.95[aout]");
        cmd.addAll(List.of("-filter_complex", f.toString(), "-map", video, "-map", "[aout]", "-c:v", "libx264", "-pix_fmt",
                "yuv420p", "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", out.toString()));
        return cmd;
    }

    /** 竖屏底部字幕：微软雅黑、白字黑边；超过一行自动折行。 */
    static String ass(List<Clip> clips) {
        StringBuilder s = new StringBuilder("""
                [Script Info]
                ScriptType: v4.00+
                PlayResX: 720
                PlayResY: 1280
                WrapStyle: 0

                [V4+ Styles]
                Format: Name, Fontname, Fontsize, PrimaryColour, OutlineColour, BackColour, Bold, Italic, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV
                Style: Default,Microsoft YaHei,46,&H00FFFFFF,&H00000000,&H64000000,1,0,1,3,1,2,60,60,190

                [Events]
                Format: Layer, Start, End, Style, Text
                """);
        double at = 0;
        for (Clip c : clips) {
            if (c.subtitle() != null && !c.subtitle().isBlank()) {
                s.append("Dialogue: 0,").append(time(at)).append(',').append(time(at + c.durationSec())).append(",Default,")
                        .append(wrap(clean(c.subtitle()))).append('\n');
            }
            at += c.durationSec();
        }
        return s.toString();
    }

    /** “无字幕／不添加字幕”这类写进字幕栏的说明，不是字幕内容。 */
    private static final java.util.regex.Pattern NO_SUBTITLE = java.util.regex.Pattern.compile(
            "^[（(]?(无|不(需要|添加|加|要|使用|出现)|没有|暂无|省略)[^，。]{0,8}字幕.{0,12}$");

    /** 每镜字幕：优先方案字幕；字幕栏是说明或为空时用口播文案；都没有则不出字幕。 */
    static String subtitleText(String subtitle, String copy) {
        String s = subtitle == null ? "" : subtitle.strip();
        if (!s.isEmpty() && NO_SUBTITLE.matcher(s).matches()) {
            return null;
        }
        if (!s.isEmpty()) {
            return s;
        }
        return copy == null || copy.isBlank() || NO_SUBTITLE.matcher(copy.strip()).matches() ? null : copy.strip();
    }

    /** 去掉 ASS 控制字符（花括号覆盖标签、反斜杠、换行），防止字幕内容改变样式。 */
    static String clean(String text) {
        return text.replaceAll("\\{[^}]*}", "").replaceAll("[{}\\\\]", "").replaceAll("[\\r\\n]+", " ").strip();
    }

    private static String wrap(String text) {
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (count >= LINE_CHARS && (ch == '，' || ch == '。' || ch == ' ' || count >= LINE_CHARS + 4)) {
                if (ch != ' ') {
                    out.append(ch);
                }
                out.append("\\N");
                count = 0;
                continue;
            }
            out.append(ch);
            count++;
        }
        String result = out.toString();
        return result.endsWith("\\N") ? result.substring(0, result.length() - 2) : result;
    }

    private static String time(double sec) {
        int cs = (int) Math.round(sec * 100);
        return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", cs / 360000, cs / 6000 % 60, cs / 100 % 60, cs % 100);
    }

    private static String num(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
