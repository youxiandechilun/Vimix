package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import com.vimix.asset.service.MediaProbe;
import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 仅本机开发模拟媒体：确认横屏首帧进入zoompan后仍保持横屏，方形设计不受视频默认值影响。 */
class DevMediaAspectRatioTest {
    @TempDir Path dir;

    @Test void landscapeFirstFrameContinuesIntoLandscapeVideo() throws Exception {
        var properties=properties(); var adapter=new DevMediaAdapter(properties); var model=mock(ModelRow.class);
        var image=adapter.submit(new MediaAdapter.Input(model,MediaAdapter.Kind.IMAGE,"横屏图",1000,null,null,"16:9",dir));
        var pixels=ImageIO.read(image.resultFile().toFile());
        assertEquals(1280,pixels.getWidth()); assertEquals(720,pixels.getHeight());
        var video=adapter.submit(new MediaAdapter.Input(model,MediaAdapter.Kind.VIDEO,"横屏视频",1000,image.resultFile(),null,"16:9",dir));
        var probe=new MediaProbe(properties).probe(video.resultFile());
        assertEquals(1280,probe.width()); assertEquals(720,probe.height());
        assertTrue(probe.durationMs()>=950 && probe.durationMs()<=1100);
    }

    @Test void squareDesignKeepsSquareOutputWithSourceReference() throws Exception {
        var properties=properties(); var adapter=new DevMediaAdapter(properties);
        var source=new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);
        var g=source.createGraphics(); g.setColor(Color.BLUE); g.fillRect(0,0,100,100); g.dispose();
        Path file=dir.resolve("square-source.png"); ImageIO.write(source,"png",file.toFile());
        var image=adapter.submit(new MediaAdapter.Input(mock(ModelRow.class),MediaAdapter.Kind.IMAGE,"方形图",1000,file,null,"1:1",dir));
        var pixels=ImageIO.read(image.resultFile().toFile());
        assertEquals(1024,pixels.getWidth()); assertEquals(1024,pixels.getHeight());
    }

    private VimixProperties properties() throws Exception {
        try {
            Process available=new ProcessBuilder(binary("ffmpeg"),"-version").redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try { assumeTrue(available.waitFor(10,TimeUnit.SECONDS) && available.exitValue()==0); }
            finally { if (available.isAlive()) available.destroyForcibly(); }
        } catch (java.io.IOException missing) { assumeTrue(false,"需要本机FFmpeg"); }
        var properties=mock(VimixProperties.class);
        when(properties.ffmpegTool(anyString())).thenAnswer(call -> binary(call.getArgument(0)));
        return properties;
    }

    private static String binary(String name) {
        String home=System.getenv("VIMIX_FFMPEG_DIR");
        return home==null || home.isBlank() ? name : Path.of(home,name).toString();
    }
}
