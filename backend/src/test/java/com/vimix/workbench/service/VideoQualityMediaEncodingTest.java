package com.vimix.workbench.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class VideoQualityMediaEncodingTest {
    @TempDir Path root;
    @Test void photographicEvidenceKeepsDimensionsAndOriginalWhileReducingUpload() throws Exception {
        var image=new BufferedImage(640,360,BufferedImage.TYPE_INT_RGB);
        var random=new java.util.Random(1234);
        for (int y=0;y<360;y++) for(int x=0;x<640;x++) image.setRGB(x,y,random.nextInt(0x1000000));
        Path source=root.resolve("evidence.png");ImageIO.write(image,"png",source.toFile());
        byte[] original=Files.readAllBytes(source);
        var result=new VideoQualityMedia(null).image(source,"真实生成帧");
        byte[] transferred=Base64.getDecoder().decode(result.base64());
        assertEquals("image/jpeg",result.mimeType());assertTrue(transferred.length<original.length/2);
        var decoded=ImageIO.read(new ByteArrayInputStream(transferred));
        assertEquals(640,decoded.getWidth());assertEquals(360,decoded.getHeight());assertArrayEquals(original,Files.readAllBytes(source));
    }
    @Test void transparentEvidenceIsNotFlattened() throws Exception {
        var image=new BufferedImage(64,64,BufferedImage.TYPE_INT_ARGB);image.setRGB(10,10,0x8050a0ff);
        Path source=root.resolve("transparent.png");ImageIO.write(image,"png",source.toFile());
        var result=new VideoQualityMedia(null).image(source,"透明参考");
        assertEquals("image/png",result.mimeType());assertArrayEquals(Files.readAllBytes(source),Base64.getDecoder().decode(result.base64()));
    }
}
