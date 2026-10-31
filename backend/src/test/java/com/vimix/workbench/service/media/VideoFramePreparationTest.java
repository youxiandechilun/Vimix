package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;
import com.vimix.common.config.VimixProperties;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 仅运行本机 FFmpeg；彩色末帧证明续接不是取最后一秒的第一帧。 */
class VideoFramePreparationTest {
    @TempDir Path dir;

    @Test void normalizesPortraitFrameAndKeepsStandaloneDesignDimensions() throws Exception {
        var frames=helper();
        var source=new BufferedImage(320,180,BufferedImage.TYPE_INT_RGB);
        var graphics=source.createGraphics(); graphics.setColor(Color.RED); graphics.fillRect(0,0,320,180); graphics.dispose();
        Path file=dir.resolve("landscape.png"); ImageIO.write(source,"png",file.toFile());
        var portrait=ImageIO.read(frames.image(file,dir,"portrait",true).toFile());
        assertEquals(720,portrait.getWidth()); assertEquals(1280,portrait.getHeight());
        assertTrue(new Color(portrait.getRGB(360,640)).getRed()>240);
        assertEquals(Color.BLACK.getRGB(),portrait.getRGB(0,0));
        var design=ImageIO.read(frames.image(file,dir,"design",false).toFile());
        assertEquals(320,design.getWidth()); assertEquals(180,design.getHeight());
    }

    @Test void usesActualFinalFrameAndConvertsVideoTo720PortraitThirtyFpsH264() throws Exception {
        var frames=helper(); Path source=dir.resolve("source.mp4");
        run("ffmpeg",List.of("-hide_banner","-loglevel","error","-y","-f","lavfi","-i","color=c=red:s=320x240:r=12:d=1",
                "-f","lavfi","-i","color=c=blue:s=320x240:r=12:d=0.1","-filter_complex","[0:v][1:v]concat=n=2:v=1:a=0",
                "-c:v","libx264","-pix_fmt","yuv420p",source.toString()));
        var frame=ImageIO.read(frames.lastFrame(source,dir,"last").toFile());
        assertEquals(720,frame.getWidth()); assertEquals(1280,frame.getHeight());
        Color finalPixel=new Color(frame.getRGB(360,640));
        assertTrue(finalPixel.getBlue()>200 && finalPixel.getRed()<30,"末帧应为蓝色，不能取前面的红色帧");
        Path normalized=frames.video(source,dir,"normalized");
        String probe=run("ffprobe",List.of("-v","error","-select_streams","v:0","-show_entries",
                "stream=codec_name,width,height,avg_frame_rate","-of","default=noprint_wrappers=1",normalized.toString()));
        assertTrue(probe.contains("codec_name=h264")); assertTrue(probe.contains("width=720"));
        assertTrue(probe.contains("height=1280")); assertTrue(probe.contains("avg_frame_rate=30/1"));
    }

    @ParameterizedTest
    @CsvSource({"16:9,1280,720", "9:16,720,1280"})
    void explicitAspectRatioControlsFirstFrameLastFrameAndNormalizedVideo(String ratio, int width, int height) throws Exception {
        var frames = helper();
        BufferedImage image = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(Color.GREEN); graphics.fillRect(0, 0, image.getWidth(), image.getHeight()); }
        finally { graphics.dispose(); }
        Path firstImage = dir.resolve("first-source.png");
        ImageIO.write(image, "png", firstImage.toFile());
        byte[] originalImage = Files.readAllBytes(firstImage);
        BufferedImage first = ImageIO.read(frames.image(firstImage, dir, "first-normalized", ratio).toFile());
        assertEquals(width, first.getWidth());
        assertEquals(height, first.getHeight());
        assertTrue(new Color(first.getRGB(width / 2, height / 2)).getGreen() > 240);
        assertEquals(Color.BLACK.getRGB(), first.getRGB(0, 0), "4:3来源需留边保留完整画面，不能裁切成目标比例");
        assertArrayEquals(originalImage, Files.readAllBytes(firstImage), "规范首帧不能覆盖原图");

        Path source = dir.resolve("ratio-source.mp4");
        run("ffmpeg", List.of("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                "color=c=red:s=320x240:r=12:d=1", "-f", "lavfi", "-i", "color=c=blue:s=320x240:r=12:d=0.1",
                "-filter_complex", "[0:v][1:v]concat=n=2:v=1:a=0", "-c:v", "libx264", "-pix_fmt", "yuv420p", source.toString()));
        byte[] originalVideo = Files.readAllBytes(source);
        BufferedImage last = ImageIO.read(frames.lastFrame(source, dir, "last-normalized", ratio).toFile());
        assertEquals(width, last.getWidth());
        assertEquals(height, last.getHeight());
        Color finalPixel = new Color(last.getRGB(width / 2, height / 2));
        assertTrue(finalPixel.getBlue() > 200 && finalPixel.getRed() < 30,
                "显式画幅仍需取最后实际蓝色帧，不能退回最后一秒开头的红色帧");
        assertEquals(Color.BLACK.getRGB(), last.getRGB(0, 0));
        Path video = frames.video(source, dir, "video-normalized", ratio);
        String probe = run("ffprobe", List.of("-v", "error", "-select_streams", "v:0", "-show_entries",
                "stream=codec_name,width,height,avg_frame_rate", "-of", "default=noprint_wrappers=1", video.toString()));
        assertTrue(probe.contains("codec_name=h264"), probe);
        assertTrue(probe.contains("width=" + width), probe);
        assertTrue(probe.contains("height=" + height), probe);
        assertTrue(probe.contains("avg_frame_rate=30/1"), probe);
        assertArrayEquals(originalVideo, Files.readAllBytes(source), "提取末帧与统一规格不能覆盖原视频");
    }

    @Test void continuationUsesTheLastVisibleFrameAtTheFrozenWindowRatherThanUnseenProviderEof()throws Exception {
        var frames=helper();Path source=dir.resolve("long-provider.mp4");
        run("ffmpeg",List.of("-hide_banner","-loglevel","error","-y","-f","lavfi","-i","color=c=red:s=320x240:r=25:d=2",
                "-f","lavfi","-i","color=c=blue:s=320x240:r=25:d=2","-filter_complex","[0:v][1:v]concat=n=2:v=1:a=0",
                "-c:v","libx264","-pix_fmt","yuv420p",source.toString()));
        byte[] original=Files.readAllBytes(source);
        var planned=ImageIO.read(frames.lastFrame(source,dir,"visible-tail","9:16",2000).toFile());
        var eof=ImageIO.read(frames.lastFrame(source,dir,"physical-tail","9:16").toFile());
        Color visible=new Color(planned.getRGB(360,640)),physical=new Color(eof.getRGB(360,640));
        assertTrue(visible.getRed()>200&&visible.getBlue()<30,"下一镜必须从2秒可见范围内的红色终态续接");
        assertTrue(physical.getBlue()>200&&physical.getRed()<30,"对照必须证明供应商文件尾部是尚未展示的蓝色状态");
        assertArrayEquals(original,Files.readAllBytes(source));
        assertEquals(2000,VideoFramePreparation.visibleEnd(2000,4000L));
        assertEquals(1500,VideoFramePreparation.visibleEnd(2000,1500L));
        assertThrows(IllegalArgumentException.class,()->VideoFramePreparation.visibleEnd(0,4000L));
    }

    private VideoFramePreparation helper() throws Exception {
        try { run("ffmpeg",List.of("-version")); }
        catch (java.io.IOException unavailable) { assumeTrue(false,"设置 VIMIX_FFMPEG_DIR 或把 FFmpeg 放入 PATH"); }
        VimixProperties properties=mock(VimixProperties.class);
        when(properties.ffmpegTool("ffmpeg")).thenReturn(binary("ffmpeg"));
        return new VideoFramePreparation(properties);
    }

    private String run(String tool,List<String> args) throws Exception {
        List<String> command=new ArrayList<>(); command.add(binary(tool)); command.addAll(args);
        Path output=dir.resolve(tool+"-test.log");
        Process process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try { assertTrue(process.waitFor(60,TimeUnit.SECONDS)); assertEquals(0,process.exitValue(),Files.readString(output)); }
        finally { if (process.isAlive()) process.destroyForcibly(); }
        return Files.readString(output);
    }

    private static String binary(String name) {
        String home=System.getenv("VIMIX_FFMPEG_DIR");
        return home==null || home.isBlank() ? name : Path.of(home,name).toString();
    }
}
