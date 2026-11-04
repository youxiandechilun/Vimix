package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vimix.workbench.service.ComposeCommand.Clip;
import com.vimix.workbench.service.ComposeCommand.Soundtrack;
import com.vimix.audio.model.AudioModels.Mix;
import com.vimix.audio.model.AudioModels.MixTrack;
import com.vimix.audio.model.AudioModels.Cue;
import com.vimix.workbench.service.media.VideoFramePreparation;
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
        assertEquals(null, ComposeCommand.subtitleText("", "先看这个细节"));
        assertEquals(null, ComposeCommand.subtitleText(null, "台词不应擅自烧成字幕"));
        assertEquals("字幕不是重点，手感才是", ComposeCommand.subtitleText("字幕不是重点，手感才是", null));
    }

    @Test
    void scheduledSfxAndTrimmedLoopMusicAreActuallyMixedAtTheirPositions() throws Exception {
        Path video=ffmpeg("silent.mp4","-f","lavfi","-i","color=c=white:s=360x640:d=4","-c:v","libx264","-pix_fmt","yuv420p");
        Path source=ffmpeg("effect.wav","-f","lavfi","-i","sine=frequency=700:duration=2","-c:a","pcm_s16le");
        var mix=new Mix(0,List.of(new MixTrack(source,"SFX",500,1000,1000,1500,1,false,50,50),
                new MixTrack(source,"MUSIC",1000,1500,2000,3500,.5,true,100,100)),List.of());
        Path out=dir.resolve("scheduled.mp4");
        run(ComposeCommand.build("ffmpeg",List.of(new Clip(video,4,false,null)),mix,out));
        Path pcm=dir.resolve("decoded.pcm");
        run(List.of("ffmpeg","-v","error","-y","-i",out.toString(),"-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString()));
        byte[] samples=Files.readAllBytes(pcm);
        assertTrue(rms(samples,.1,.7)<.002,"音效前应静音");
        assertTrue(rms(samples,1.1,1.4)>.01,"SFX必须实际混入");
        assertTrue(rms(samples,1.6,1.9)<.002,"不能在裁切段结束后继续播放");
        assertTrue(rms(samples,2.7,3.2)>.005,"裁切后的音乐应循环");
        assertTrue(rms(samples,3.7,3.9)<.002,"音乐项目结束后应静音");
    }

    @Test void subtitlesFollowUploadedVoiceSegmentPositionsRatherThanWholeShot() {
        var ass=ComposeCommand.ass(List.of(new Clip(dir,5,false,"整镜字幕")),List.of(new Cue(1200,2400,"实际录音字幕")));
        assertTrue(ass.contains("0:00:01.20,0:00:02.40,Default,实际录音字幕"));
        assertFalse(ass.contains("整镜字幕"));
    }

    @Test void replacementVoiceSuppressesOnlyOverlappingOldCaptionsAndNeverFallsBackToThem() {
        var clips=List.of(new Clip(dir,6,false,"原方案字幕"));
        var voice=new MixTrack(dir,"VOICE",0,2000,2000,4000,1,false,0,0);
        var mix=new Mix(1,List.of(voice),List.of(new Cue(2000,4000,"新口播字幕")),true);
        String ass=ComposeCommand.ass(clips,mix);
        assertTrue(ass.contains("0:00:00.00,0:00:02.00,Default,原方案字幕"));
        assertTrue(ass.contains("0:00:02.00,0:00:04.00,Default,新口播字幕"));
        assertTrue(ass.contains("0:00:04.00,0:00:06.00,Default,原方案字幕"));
        var silentCaptions=new Mix(1,List.of(new MixTrack(dir,"VOICE",0,6000,0,6000,1,false,0,0)),List.of(),true);
        assertFalse(ComposeCommand.ass(clips,silentCaptions).contains("Dialogue:"),"关闭新口播字幕不能重新套用旧文案");
    }

    @Test
    void landscapeAssUsesWideCanvasAndDoesNotWrapAtPortraitWidth() {
        String caption = "横".repeat(20);
        var clips = List.of(new Clip(dir, 2, false, caption));
        var mix = new Mix(1, List.of(), List.of());
        String landscape = ComposeCommand.ass(clips, mix, "16:9");
        String portrait = ComposeCommand.ass(clips, mix);
        assertTrue(landscape.contains("PlayResX: 1280"), landscape);
        assertTrue(landscape.contains("PlayResY: 720"), landscape);
        assertTrue(landscape.contains("Style: Default,Microsoft YaHei,40,"), landscape);
        assertTrue(landscape.contains(",2,60,60,54"), "横屏底部留白不能沿用竖屏190像素边距");
        assertTrue(landscape.contains("Dialogue: 0,0:00:00.00,0:00:02.00,Default," + caption), landscape);
        assertFalse(landscape.contains("\\N"), "20字横屏字幕应一行显示，不能沿用竖屏换行宽度");
        assertTrue(portrait.contains("PlayResX: 720"));
        assertTrue(portrait.contains("PlayResY: 1280"));
        String portraitText = portrait.lines().filter(line -> line.startsWith("Dialogue:"))
                .map(line -> line.split(",Default,", 2)[1]).findFirst().orElseThrow();
        assertTrue(portraitText.contains("\\N"), "旧签名保持较窄的竖屏字幕布局");
        assertEquals(caption, portraitText.replace("\\N", ""), "换行不能删减字幕内容");
    }

    @Test
    void landscapeReplacementVoiceCaptionsUseLandscapeWrappingAndOriginalTiming() {
        String caption = "声".repeat(24) + "，" + "声".repeat(6);
        var clips = List.of(new Clip(dir, 5, false, "不应回退的旧字幕"));
        var voice = new MixTrack(dir, "VOICE", 0, 5000, 0, 5000, 1, false, 0, 0);
        var mix = new Mix(1, List.of(voice), List.of(new Cue(1200, 2400, caption)), true);
        String ass = ComposeCommand.ass(clips, mix, "16:9");
        assertTrue(ass.contains("PlayResX: 1280"));
        assertTrue(ass.contains("PlayResY: 720"));
        assertTrue(ass.contains("Dialogue: 0,0:00:01.20,0:00:02.40,Default," + "声".repeat(24) + "，\\N" + "声".repeat(6)),
                "横屏应在24字后的标点换行，并保留字幕文字、标点与时间轴：\n" + ass);
        assertFalse(ass.contains("不应回退的旧字幕"));
    }

    @Test
    void actuallyComposesLandscape720pThirtyFpsWithLandscapeSubtitles() throws Exception {
        Path portrait = ffmpeg("portrait-source.mp4", "-f", "lavfi", "-i", "color=c=green:s=180x320:r=12:d=1",
                "-c:v", "libx264", "-pix_fmt", "yuv420p");
        Path landscape = ffmpeg("landscape-source.mp4", "-f", "lavfi", "-i", "color=c=blue:s=640x360:r=24:d=0.5",
                "-c:v", "libx264", "-pix_fmt", "yuv420p");
        var clips = List.of(new Clip(portrait, 1, false, "横屏成片按宽画幅显示字幕"), new Clip(landscape, .5, false, null));
        var mix = new Mix(1, List.of(), List.of());
        Files.writeString(dir.resolve(ComposeCommand.SUBTITLE_FILE), ComposeCommand.ass(clips, mix, "16:9"), StandardCharsets.UTF_8);
        Path output = dir.resolve("landscape-output.mp4");
        run(ComposeCommand.build("ffmpeg", clips, mix, output, "16:9"));
        String video = probe(output, "-select_streams", "v:0", "-show_entries", "stream=codec_name,width,height,avg_frame_rate");
        assertTrue(video.contains("h264"), video);
        assertTrue(video.contains("1280,720"), video);
        assertTrue(video.contains("30/1"), video);
        assertTrue(probe(output, "-show_entries", "stream=codec_type").contains("audio"), "无声镜头合成仍应补静音轨");
        assertEquals(1.5, Double.parseDouble(probe(output, "-show_entries", "format=duration").trim()), .15);
    }

    private double rms(byte[] bytes,double start,double end) {
        int from=(int)(start*8000),to=Math.min(bytes.length/2,(int)(end*8000)); double sum=0;
        for (int i=from;i<to;i++) { short value=(short)((bytes[i*2]&255)|(bytes[i*2+1]<<8)); double n=value/32768.0; sum+=n*n; }
        return Math.sqrt(sum/(to-from));
    }

    @Test void exactMonochromeWindowAndDubMuteAreAppliedToRealFramesAndAudio() throws Exception {
        Path source=ffmpeg("execution-source.mp4","-f","lavfi","-i","color=c=red:s=320x180:r=30:d=2",
                "-f","lavfi","-i","sine=frequency=440:duration=2","-shortest","-c:v","libx264","-pix_fmt","yuv420p","-c:a","aac");
        Path dub=ffmpeg("silent-dub.wav","-f","lavfi","-i","anullsrc=r=48000:cl=stereo","-t","0.5","-c:a","pcm_s16le");
        var clip=new Clip(source,2,true,ComposeCommand.subtitleText("","不要烧入的口播"),
                List.of(new com.vimix.workbench.model.VideoExecution.Effect("MONOCHROME",500,1000)));
        var mix=new Mix(1,List.of(new MixTrack(dub,"DUB",0,500,500,1000,1,false,0,0)),List.of());
        Path out=dir.resolve("execution-output.mp4");
        var command=ComposeCommand.build("ffmpeg",List.of(clip),mix,out,"16:9");
        assertFalse(String.join(" ",command).contains("subtitles="));
        run(command);
        for (double at:List.of(.3,.7,1.0,1.3)) {
            Path frame=dir.resolve("color-"+at+".png");
            run(List.of("ffmpeg","-v","error","-y","-ss",Double.toString(at),"-i",out.toString(),"-frames:v","1",frame.toString()));
            var image=javax.imageio.ImageIO.read(frame.toFile()); int rgb=image.getRGB(640,360);
            int delta=Math.abs((rgb>>16&255)-(rgb>>8&255));
            if (at==.7) assertTrue(delta<5,"仅确认区间应是黑白");
            else assertTrue(delta>100,"在黑白起点之前及1.0秒结束点必须恢复彩色，时刻="+at);
        }
        Path pcm=dir.resolve("execution-audio.pcm");
        run(List.of("ffmpeg","-v","error","-y","-i",out.toString(),"-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString()));
        byte[] samples=Files.readAllBytes(pcm);
        assertTrue(rms(samples,.1,.3)>.02,"配音窗口前保留原声");
        assertTrue(rms(samples,.65,.85)<.003,"配音窗口必须静音原台词，不能把两套声音叠起来");
        assertTrue(rms(samples,1.2,1.6)>.02,"配音窗口结束后恢复原声");
    }

    @Test void narrationDucksAmbienceWithoutDeletingItAndRestoresItAfterSpeech() throws Exception {
        Path source=ffmpeg("ambience.mp4","-f","lavfi","-i","color=c=blue:s=320x180:r=30:d=2",
                "-f","lavfi","-i","sine=frequency=440:duration=2","-shortest","-c:v","libx264","-pix_fmt","yuv420p","-c:a","aac");
        Path speech=ffmpeg("quiet-narration.wav","-f","lavfi","-i","anullsrc=r=48000:cl=stereo","-t","1","-c:a","pcm_s16le");
        var track=new MixTrack(speech,"NARRATION_DUB",0,1000,500,1500,1,false,0,0);
        var mix=new Mix(1,List.of(track),List.of());
        Path out=dir.resolve("ambience-narration.mp4");
        run(ComposeCommand.build("ffmpeg",List.of(new Clip(source,2,true,null)),mix,out,"16:9"));
        Path pcm=dir.resolve("ambience-output.pcm");
        run(List.of("ffmpeg","-v","error","-y","-i",out.toString(),"-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString()));
        byte[] samples=Files.readAllBytes(pcm);
        double before=rms(samples,.15,.35),during=rms(samples,.75,1.2),after=rms(samples,1.65,1.85);
        assertTrue(before>.02); assertEquals(.25,during/before,.06,"旁白期间保留约四分之一的原音效，而非静音");
        assertEquals(1,after/before,.07,"旁白后恢复环境音，不持续压低后续人物原声");
    }
    @Test void generatedSpeechSubtitlesFollowTheActualDeliveredAudioLengthAndOriginalWords() {
        var voice=new com.vimix.workbench.model.VideoExecution.Speech("旁白","alloy","确认原文。",500,2500,"SYNTHESIZED","NARRATION");
        var nativeCue=new com.vimix.workbench.model.VideoExecution.Speech("人物","","你好。",2500,3500,"NATIVE","DIALOGUE");
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","场景A","中景","站立","站立","点头",false,List.of(voice,nativeCue),List.of(),List.of());
        var mix=new Mix(1,List.of(new MixTrack(dir.resolve("voice.mp3"),"NARRATION_DUB",0,800,1500,2300,1,false,0,0)),List.of());
        var cues=ComposeCommand.speechCues(execution,1000,mix);
        assertEquals(List.of(new Cue(1500,2300,"确认原文。"),new Cue(3500,4500,"你好。")),cues);
    }
    @Test void nativeDialogueSubtitlesUseMatchingActualSpeechTimingWithoutCopyingAsrMistakes() {
        var speech=new com.vimix.workbench.model.VideoExecution.Speech("人物","","你好，欢迎。",0,3000,"NATIVE","DIALOGUE");
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","场景A","近景","站立","站立","点头",false,List.of(speech),List.of(),List.of());
        var mix=new Mix(1,List.of(),List.of());
        assertEquals(List.of(new Cue(1400,2800,"你好，欢迎。")),ComposeCommand.speechCues(execution,1000,mix,List.of(new Cue(400,1800,"你好欢迎"))));
        assertEquals(List.of(new Cue(1000,4000,"你好，欢迎。")),ComposeCommand.speechCues(execution,1000,mix,List.of(new Cue(400,1800,"再见"))),"识别不匹配时不把字幕改成另一句");
    }
    private Path ffmpeg(String name, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-y"));
        cmd.addAll(List.of(args));
        cmd.add(dir.resolve(name).toString());
        run(cmd);
        return dir.resolve(name);
    }

    @Test void studioCompositionKeepsTheDecodedRgbPixelsOfBothSidesOfASeam() throws Exception {
        Path seam=ffmpeg("seam.png","-f","lavfi","-i","testsrc=size=720x1280:rate=30","-frames:v","1");
        Path previous=lockedFixture("previous.mp4","red",seam,"gte(t,0.46)");
        Path next=lockedFixture("next.mp4","blue",seam,"lt(t,0.016)");
        var clips=List.of(new Clip(previous,.5,false,null),new Clip(next,.5,false,null));
        var mix=new Mix(1,List.of(),List.of());
        Path film=dir.resolve("studio-film.mp4");
        run(ComposeCommand.build("ffmpeg",clips,mix,film,"9:16",true));

        String shared=rgbHash(previous,14);
        assertEquals(shared,rgbHash(next,0));
        assertEquals(shared,rgbHash(film,14));
        assertEquals(shared,rgbHash(film,15));
        assertNotEquals(shared,rgbHash(film,13));
        assertNotEquals(shared,rgbHash(film,16));
    }

    private Path lockedFixture(String name,String color,Path seam,String enabled) throws Exception {
        var args=new ArrayList<>(List.of("-f","lavfi","-i","color="+color+":s=720x1280:r=30:d=0.5",
                "-i",seam.toString(),"-filter_complex",
                "[0:v]format=rgb24[body];[1:v]format=rgb24[still];[body][still]overlay=enable='"+enabled+"':format=rgb[out]",
                "-map","[out]"));
        args.addAll(VideoFramePreparation.losslessRgb());
        return ffmpeg(name,args.toArray(String[]::new));
    }

    private String rgbHash(Path file,int frame) throws Exception {
        Process process=new ProcessBuilder("ffmpeg","-v","error","-i",file.toString(),"-map","0:v:0",
                "-vf","select=eq(n\\,"+frame+"),format=rgb24","-frames:v","1","-f","hash","-")
                .redirectErrorStream(true).start();
        String hash=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();
        assertEquals(0,process.waitFor(),hash);
        assertTrue(hash.matches("SHA256=[0-9a-f]{64}"),hash);
        return hash;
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
