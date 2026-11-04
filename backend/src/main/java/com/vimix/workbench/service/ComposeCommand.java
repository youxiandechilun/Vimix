package com.vimix.workbench.service;

import java.nio.file.Path;
import com.vimix.audio.model.AudioModels.Mix;
import com.vimix.audio.model.AudioModels.MixTrack;
import com.vimix.audio.model.AudioModels.Cue;
import com.vimix.workbench.service.media.VideoFramePreparation;
import com.vimix.workbench.service.media.VideoFrameSize;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 成片的 FFmpeg 命令与字幕文件（纯函数，便于测试）：
 * 按确认方案统一为 720x1280 或 1280x720、30fps 后按镜头顺序拼接；音轨为各镜原声（没有音轨的镜头补静音）按 clipVolume 混入，
 * 再叠加用户口播与背景音乐（循环到成片长度）；字幕按每镜时长生成 ASS 后烧录。命令须在字幕文件所在目录执行。
 */
final class ComposeCommand {

    /** subtitle 为空表示该镜无字幕。 */
    record Clip(Path file, double durationSec, boolean hasAudio, String subtitle,
            List<com.vimix.workbench.model.VideoExecution.Effect> effects) {
        Clip(Path file,double durationSec,boolean hasAudio,String subtitle) { this(file,durationSec,hasAudio,subtitle,List.of()); }
        Clip { effects=effects==null ? List.of() : List.copyOf(effects); }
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
        return build(ffmpeg,clips,sound,out,"9:16");
    }

    static List<String> build(String ffmpeg,List<Clip> clips,Soundtrack sound,Path out,String aspectRatio) {
        long total=Math.round(clips.stream().mapToDouble(Clip::durationSec).sum()*1000);
        List<MixTrack> tracks=new ArrayList<>();
        if (sound.voice()!=null) tracks.add(new MixTrack(sound.voice(),"VOICE",0,total,0,total,1,false,0,0));
        if (sound.music()!=null) tracks.add(new MixTrack(sound.music(),"MUSIC",0,total,0,total,sound.voice()!=null ? .25 : .6,true,0,0));
        return build(ffmpeg,clips,new Mix(sound.clipVolume(),tracks,List.of()),out,aspectRatio);
    }

    static List<String> build(String ffmpeg, List<Clip> clips, Mix sound, Path out) {
        return build(ffmpeg,clips,sound,out,"9:16");
    }

    static List<String> build(String ffmpeg,List<Clip> clips,Mix sound,Path out,String aspectRatio) {
        return build(ffmpeg,clips,sound,out,aspectRatio,false);
    }

    static List<String> build(String ffmpeg,List<Clip> clips,Mix sound,Path out,String aspectRatio,boolean studioLossless) {
        VideoFrameSize size=VideoFrameSize.of(aspectRatio);
        List<String> cmd = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-y"));
        StringBuilder f = new StringBuilder();
        double total = 0;
        for (int i = 0; i < clips.size(); i++) {
            Clip c = clips.get(i);
            cmd.addAll(List.of("-i", c.file().toString()));
            String d = num(c.durationSec());
            f.append('[').append(i).append(":v]").append(size.fit())
                    .append(",fps=30,format=").append(studioLossless ? "rgb24" : "yuv420p")
                    .append(",tpad=stop_mode=clone:stop_duration=")
                    .append(d).append(",trim=duration=").append(d)
                    .append(",setpts=PTS-STARTPTS");
            for (var effect:c.effects()) if ("MONOCHROME".equals(effect.type()))
                f.append(",hue=s=0:enable='gte(t,").append(num(effect.startMs()/1000.0)).append(")*lt(t,")
                        .append(num(effect.endMs()/1000.0)).append(")'");
            f.append("[v").append(i).append("];");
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
        if (hasSubtitles(clips) || !sound.subtitles().isEmpty()) {
            f.append("[vcat]subtitles=").append(SUBTITLE_FILE).append("[vsub];");
            video = "[vsub]";
        }
        List<String> mix = new ArrayList<>();
        f.append("[acat]volume=").append(num(sound.originalVolume()));
        String duck=null;
        double duckGain=sound.originalVolume()>0 ? Math.min(1,.25/sound.originalVolume()) : 1;
        for (var track:sound.tracks()) if (List.of("NARRATION_DUB","VOICE").contains(track.kind()) && duckGain<1) {
            String start=num(track.projectStartMs()/1000.0),end=num(track.projectEndMs()/1000.0),gain=num(duckGain);
            String window="if(between(t,"+start+","+end+"),"+gain+"+(1-"+gain+")*max(max(0,1-(t-"+start+")/0.04),max(0,1-("+end+"-t)/0.08)),1)";
            duck=duck==null ? window : "min("+duck+","+window+")";
        }
        if (duck!=null) f.append(",volume='").append(duck).append("':eval=frame");
        for (var track:sound.tracks()) if ("DUB".equals(track.kind()))
            f.append(",volume=0:enable='gte(t,").append(num(track.projectStartMs()/1000.0)).append(")*lt(t,")
                    .append(num(track.projectEndMs()/1000.0)).append(")'");
        f.append("[clip];");
        mix.add("[clip]");
        int next = clips.size();
        for (var track:sound.tracks()) {
            if (track.projectStartMs()>=Math.round(total*1000)) continue;
            cmd.addAll(List.of("-i",track.file().toString()));
            String label="track"+next;
            double length=(track.projectEndMs()-track.projectStartMs())/1000.0;
            f.append('[').append(next++).append(":a]aresample=48000,aformat=channel_layouts=stereo,")
                    .append("atrim=start=").append(num(track.sourceStartMs()/1000.0)).append(":end=")
                    .append(num(track.sourceEndMs()/1000.0)).append(",asetpts=PTS-STARTPTS");
            if (track.loop()) {
                long samples=(track.sourceEndMs()-track.sourceStartMs())*48;
                f.append(",aloop=loop=-1:size=").append(samples);
            }
            f.append(",apad,atrim=duration=").append(num(length)).append(",volume=").append(num(track.volume()));
            if (track.fadeInMs()>0) f.append(",afade=t=in:st=0:d=").append(num(track.fadeInMs()/1000.0));
            if (track.fadeOutMs()>0) f.append(",afade=t=out:st=").append(num(length-track.fadeOutMs()/1000.0))
                    .append(":d=").append(num(track.fadeOutMs()/1000.0));
            f.append(",adelay=").append(track.projectStartMs()).append(":all=1[").append(label).append("];");
            mix.add("["+label+"]");
        }
        f.append(String.join("", mix)).append("amix=inputs=").append(mix.size())
                .append(":duration=first:normalize=0,alimiter=limit=0.95[aout]");
        cmd.addAll(List.of("-filter_complex", f.toString(), "-map", video, "-map", "[aout]"));
        cmd.addAll(studioLossless ? VideoFramePreparation.losslessRgb() : List.of("-c:v", "libx264", "-pix_fmt", "yuv420p"));
        cmd.addAll(List.of("-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", out.toString()));
        return cmd;
    }

    static List<Cue> speechCues(com.vimix.workbench.model.VideoExecution execution,long at,Mix mix) {
        return speechCues(execution,at,mix,List.of());
    }
    static List<Cue> speechCues(com.vimix.workbench.model.VideoExecution execution,long at,Mix mix,List<Cue> nativeTiming) {
        List<Cue> cues=new ArrayList<>();
        for (var cue:execution.speech()) {
            long plannedStart=at+cue.startMs();
            long start=plannedStart,end=at+cue.endMs();
            if ("SYNTHESIZED".equals(cue.source())) {
                var delivered=mix.tracks().stream().filter(t->List.of("NARRATION_DUB","DUB").contains(t.kind())
                        && t.projectStartMs()==plannedStart).findFirst();
                if (delivered.isPresent()) end=Math.min(end,start+delivered.get().sourceEndMs()-delivered.get().sourceStartMs());
            } else {
                String confirmed=com.vimix.workbench.model.VideoExecution.normalized(cue.text());
                var matching=nativeTiming.stream().filter(t->com.vimix.workbench.model.VideoExecution.normalized(t.text()).equals(confirmed)).toList();
                if (matching.size()==1) { start=at+matching.getFirst().startMs(); end=at+matching.getFirst().endMs(); }
                else if (execution.speech().size()==1 && !nativeTiming.isEmpty()
                        && com.vimix.workbench.model.VideoExecution.normalized(String.join("",nativeTiming.stream().map(Cue::text).toList()))
                            .equals(confirmed)) {
                    start=at+nativeTiming.getFirst().startMs(); end=at+nativeTiming.getLast().endMs();
                }
            }
            if (end>start) cues.add(new Cue(start,end,cue.text()));
        }
        return List.copyOf(cues);
    }

    /** 字幕画布与方案画幅一致：微软雅黑、白字黑边；超过一行自动折行。 */
    static String ass(List<Clip> clips) { return ass(clips,List.of()); }

    static String ass(List<Clip> clips,List<Cue> voiceCues) {
        return ass(clips,voiceCues,"9:16");
    }

    static String ass(List<Clip> clips,List<Cue> voiceCues,String aspectRatio) {
        return ass(clips,voiceCues,!voiceCues.isEmpty(),aspectRatio);
    }

    /** 新口播只替换其实际播放区间的旧字幕，其他镜头字幕继续保留。 */
    static String ass(List<Clip> clips,Mix sound) {
        return ass(clips,sound,"9:16");
    }

    static String ass(List<Clip> clips,Mix sound,String aspectRatio) {
        if (!sound.replacePlanSubtitles()) {
            if (sound.subtitles().isEmpty()) return ass(clips,List.of(),false,aspectRatio);
            List<Cue> all=new ArrayList<>(sound.subtitles()); long at=0;
            for (var clip:clips) {
                long end=at+Math.round(clip.durationSec()*1000);
                if (clip.subtitle()!=null && !clip.subtitle().isBlank()) all.add(new Cue(at,end,clip.subtitle()));
                at=end;
            }
            all.sort(java.util.Comparator.comparingLong(Cue::startMs));
            return ass(clips,all,true,aspectRatio);
        }
        List<Cue> combined=new ArrayList<>(); long at=0;
        var windows=sound.tracks().stream().filter(t -> "VOICE".equals(t.kind()))
                .sorted(java.util.Comparator.comparingLong(MixTrack::projectStartMs)).toList();
        for (Clip clip:clips) {
            long end=at+Math.round(clip.durationSec()*1000);
            if (clip.subtitle()!=null && !clip.subtitle().isBlank()) {
                long cursor=at;
                for (var window:windows) {
                    if (window.projectEndMs()<=cursor || window.projectStartMs()>=end) continue;
                    if (window.projectStartMs()>cursor) combined.add(new Cue(cursor,Math.min(end,window.projectStartMs()),clip.subtitle()));
                    cursor=Math.min(end,Math.max(cursor,window.projectEndMs()));
                }
                if (cursor<end) combined.add(new Cue(cursor,end,clip.subtitle()));
            }
            at=end;
        }
        combined.addAll(sound.subtitles());
        combined.sort(java.util.Comparator.comparingLong(Cue::startMs));
        return ass(clips,combined,true,aspectRatio);
    }

    private static String ass(List<Clip> clips,List<Cue> voiceCues,boolean authoritative,String aspectRatio) {
        VideoFrameSize size=VideoFrameSize.of(aspectRatio);
        int lineChars=size.landscape() ? 24 : LINE_CHARS;
        StringBuilder s = new StringBuilder("""
                [Script Info]
                ScriptType: v4.00+
                PlayResX: %d
                PlayResY: %d
                WrapStyle: 0

                [V4+ Styles]
                Format: Name, Fontname, Fontsize, PrimaryColour, OutlineColour, BackColour, Bold, Italic, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV
                Style: Default,Microsoft YaHei,%d,&H00FFFFFF,&H00000000,&H64000000,1,0,1,3,1,2,60,60,%d

                [Events]
                Format: Layer, Start, End, Style, Text
                """.formatted(size.width(),size.height(),size.landscape() ? 40 : 46,size.landscape() ? 54 : 190));
        if (authoritative) {
            double total=clips.stream().mapToDouble(Clip::durationSec).sum();
            for (var cue:voiceCues) {
                double start=Math.max(0,cue.startMs()/1000.0),end=Math.min(total,cue.endMs()/1000.0);
                if (end>start) s.append("Dialogue: 0,").append(time(start)).append(',').append(time(end))
                        .append(",Default,").append(wrap(clean(cue.text()),lineChars)).append('\n');
            }
            return s.toString();
        }
        double at = 0;
        for (Clip c : clips) {
            if (c.subtitle() != null && !c.subtitle().isBlank()) {
                s.append("Dialogue: 0,").append(time(at)).append(',').append(time(at + c.durationSec())).append(",Default,")
                        .append(wrap(clean(c.subtitle()),lineChars)).append('\n');
            }
            at += c.durationSec();
        }
        return s.toString();
    }

    /** “无字幕／不添加字幕”这类写进字幕栏的说明，不是字幕内容。 */
    private static final java.util.regex.Pattern NO_SUBTITLE = java.util.regex.Pattern.compile(
            "^[（(]?(无|不(需要|添加|加|要|使用|出现)|没有|暂无|省略)[^，。]{0,8}字幕.{0,12}$");

    /** 空白就是不添加字幕；口播原文不能替代用户明确的字幕选择。 */
    static String subtitleText(String subtitle, String copy) {
        String s = subtitle == null ? "" : subtitle.strip();
        if (!s.isEmpty() && NO_SUBTITLE.matcher(s).matches()) {
            return null;
        }
        if (!s.isEmpty()) {
            return s;
        }
        return null;
    }

    /** 去掉 ASS 控制字符（花括号覆盖标签、反斜杠、换行），防止字幕内容改变样式。 */
    static String clean(String text) {
        return text.replaceAll("\\{[^}]*}", "").replaceAll("[{}\\\\]", "").replaceAll("[\\r\\n]+", " ").strip();
    }

    private static String wrap(String text,int lineChars) {
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (count >= lineChars && (ch == '，' || ch == '。' || ch == ' ' || count >= lineChars + 4)) {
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
