package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vimix.workbench.service.ComposeCommand.Clip;
import com.vimix.workbench.service.ComposeCommand.Soundtrack;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 用本机 FFmpeg 真实合成：有声与无声镜头混排、叠加口播与背景音乐、烧录字幕，检查成片有音轨且时长正确。 */
class ComposeCommandTest {

    @TempDir
    Path dir;

    @Test
    void mixesClipAudioVoiceAndMusicWithSubtitles() throws Exception {
        Path a = ffmpeg("a.mp4", "-f", "lavfi", "-i", "color=c=green:s=360x640:d=2", "-f", "lavfi", "-i",
                "sine=frequency=440:duration=2", "-shortest", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac");
        Path b = ffmpeg("b.mp4", "-f", "lavfi", "-i", "color=c=blue:s=720x1280:d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p");
        Path voice = ffmpeg("voice.m4a", "-f", "lavfi", "-i", "sine=frequency=220:duration=6", "-c:a", "aac");
        Path music = ffmpeg("music.m4a", "-f", "lavfi", "-i", "sine=frequency=660:duration=1", "-c:a", "aac");
        List<Clip> clips = List.of(new Clip(a, 2, true, "姐妹们，冬天手干到裂口的看过来，这一支真的好用"), new Clip(b, 3, false, null));
        Files.writeString(dir.resolve(ComposeCommand.SUBTITLE_FILE), ComposeCommand.ass(clips), StandardCharsets.UTF_8);
        Path out = dir.resolve("out.mp4");
        run(ComposeCommand.build("ffmpeg", clips, new Soundtrack(voice, music, 0.25), out));
        String streams = probe(out, "-show_entries", "stream=codec_type");
        assertTrue(streams.contains("video") && streams.contains("audio"), streams);
        double duration = Double.parseDouble(probe(out, "-show_entries", "format=duration").trim());
        assertEquals(5.0, duration, 0.2);
    }

    @Test
    void clipsWithoutAnySoundStillGetSilentTrack() throws Exception {
        Path b = ffmpeg("b.mp4", "-f", "lavfi", "-i", "color=c=blue:s=720x1280:d=2", "-c:v", "libx264", "-pix_fmt", "yuv420p");
        List<Clip> clips = List.of(new Clip(b, 2, false, null));
        List<String> cmd = ComposeCommand.build("ffmpeg", clips, new Soundtrack(null, null, 1.0), dir.resolve("o.mp4"));
        assertFalse(String.join(" ", cmd).contains("subtitles="), "无字幕时不加字幕滤镜");
        run(cmd);
        assertTrue(probe(dir.resolve("o.mp4"), "-show_entries", "stream=codec_type").contains("audio"));
    }

    @Test
    void subtitleTextCannotInjectAssOverrides() {
        assertEquals("红色 字", ComposeCommand.clean("{\\c&H0000FF&}红色\n字"));
        String ass = ComposeCommand.ass(List.of(new Clip(dir, 1.5, false, "第一句"), new Clip(dir, 2, false, "第二句")));
        assertTrue(ass.contains("Dialogue: 0,0:00:00.00,0:00:01.50,Default,第一句"), ass);
        assertTrue(ass.contains("Dialogue: 0,0:00:01.50,0:00:03.50,Default,第二句"), ass);
    }

    @Test
    void instructionsInSubtitleFieldAreNotBurned() {
        assertEquals(null, ComposeCommand.subtitleText("不添加画内字幕。", "口播"));
        assertEquals(null, ComposeCommand.subtitleText("无字幕", null));
        assertEquals("先看这个细节", ComposeCommand.subtitleText("", "先看这个细节"));
        assertEquals("字幕不是重点，手感才是", ComposeCommand.subtitleText("字幕不是重点，手感才是", null));
    }

    private Path ffmpeg(String name, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-y"));
        cmd.addAll(List.of(args));
        cmd.add(dir.resolve(name).toString());
        run(cmd);
        return dir.resolve(name);
    }

    private void run(List<String> cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }

    private String probe(Path file, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("ffprobe", "-v", "error"));
        cmd.addAll(List.of(args));
        cmd.addAll(List.of("-of", "csv=p=0", file.toString()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        return out;
    }
}
