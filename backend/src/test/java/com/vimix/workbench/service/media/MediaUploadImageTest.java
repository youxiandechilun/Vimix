package com.vimix.workbench.service.media;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class MediaUploadImageTest {
 @TempDir Path dir;
 @Test void reducesOpaquePngWithoutCroppingOrChangingOriginal()throws Exception {
  var image=new BufferedImage(1000,600,BufferedImage.TYPE_INT_RGB);var random=new Random(7);
  for(int y=0;y<600;y++)for(int x=0;x<1000;x++)image.setRGB(x,y,random.nextInt(0xffffff));
  Path source=dir.resolve("original.png");ImageIO.write(image,"png",source.toFile());byte[] before=Files.readAllBytes(source);
  Path upload=MediaUploadImage.compact(source);
  try {var decoded=ImageIO.read(upload.toFile());assertEquals(1000,decoded.getWidth());assertEquals(600,decoded.getHeight());assertTrue(Files.size(upload)<before.length);assertArrayEquals(before,Files.readAllBytes(source));}
  finally {if(!upload.equals(source))Files.deleteIfExists(upload);}
 }
 @Test void preservesTransparentReference()throws Exception {
  var image=new BufferedImage(1000,600,BufferedImage.TYPE_INT_ARGB);var random=new Random(7);
  for(int y=0;y<600;y++)for(int x=0;x<1000;x++)image.setRGB(x,y,random.nextInt());
  Path source=dir.resolve("alpha.png");ImageIO.write(image,"png",source.toFile());assertEquals(source,MediaUploadImage.compact(source));
 }
 @Test void dataUriCompactsVideoInputWithoutChangingFrameSize()throws Exception {
  var image=new BufferedImage(1280,720,BufferedImage.TYPE_INT_RGB);var random=new Random(11);
  for(int y=0;y<720;y++)for(int x=0;x<1280;x++)image.setRGB(x,y,random.nextInt(0xffffff));
  Path source=dir.resolve("video-first-frame.png");ImageIO.write(image,"png",source.toFile());byte[] original=Files.readAllBytes(source);
  String uri=MediaHttp.dataUri(source);assertTrue(uri.startsWith("data:image/jpeg;base64,"));
  byte[] bytes=java.util.Base64.getDecoder().decode(uri.substring(uri.indexOf(',')+1));var decoded=ImageIO.read(new java.io.ByteArrayInputStream(bytes));
  assertEquals(1280,decoded.getWidth());assertEquals(720,decoded.getHeight());assertTrue(bytes.length<original.length);assertArrayEquals(original,Files.readAllBytes(source));
 }
}
