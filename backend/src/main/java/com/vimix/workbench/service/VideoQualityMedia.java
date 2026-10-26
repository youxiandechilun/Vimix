package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.common.config.VimixProperties;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.IIOImage;
import javax.imageio.ImageWriteParam;
import org.springframework.stereotype.Component;

/** 有界的本机取帧；仅处理经过StorageService校验的本地文件，不执行模型返回的命令。 */
@Component
public class VideoQualityMedia {
    private final VimixProperties properties;
    public VideoQualityMedia(VimixProperties properties) { this.properties=properties; }
    public Path frame(Path media,Path folder,String name,double at,boolean portrait) {
        Path output=folder.resolve(name+".png");
        List<String> args=new ArrayList<>(List.of(properties.ffmpegTool("ffmpeg"),"-hide_banner","-loglevel","error","-y"));
        if (at>=0) args.addAll(List.of("-ss",String.format(Locale.ROOT,"%.4f",at)));
        args.addAll(List.of("-i",media.toString(),"-map","0:v:0","-frames:v","1","-vf",
                portrait ? "scale=360:640:force_original_aspect_ratio=decrease,pad=360:640:(ow-iw)/2:(oh-ih)/2"
                        : "scale=640:360:force_original_aspect_ratio=decrease,pad=640:360:(ow-iw)/2:(oh-ih)/2",
                "-update","1",output.toString()));
        Process process=null;
        try {
            Files.createDirectories(folder);
            process=new ProcessBuilder(args).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(folder.resolve(name+".log").toFile()).start();
            if (!process.waitFor(45,TimeUnit.SECONDS) || process.exitValue()!=0 || !Files.isRegularFile(output) || Files.size(output)>2*1024*1024)
                throw new IllegalStateException("验收取帧未完成");
            return output;
        } catch (IOException failed) { throw new IllegalStateException("验收取帧失败",failed); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("验收取帧被中断",interrupted); }
        finally { if (process!=null && process.isAlive()) process.destroyForcibly(); }
    }
    public UnitImage image(Path file,String name) {
        try {
            byte[] original=Files.readAllBytes(file);
            var image=ImageIO.read(file.toFile());
            if (image==null) throw new IOException("验收图像无效");
            try {
                if (!image.getColorModel().hasAlpha()) {
                    var writer=ImageIO.getImageWritersByFormatName("jpeg").next();
                    var bytes=new ByteArrayOutputStream();
                    try (var output=ImageIO.createImageOutputStream(bytes)) {
                        var options=writer.getDefaultWriteParam();
                        options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);options.setCompressionQuality(.80f);
                        writer.setOutput(output);writer.write(null,new IIOImage(image,null,null),options);
                    } finally { writer.dispose(); }
                    if (bytes.size()<original.length)
                        return new UnitImage(name,"image/jpeg",Base64.getEncoder().encodeToString(bytes.toByteArray()));
                }
                return new UnitImage(name,"image/png",Base64.getEncoder().encodeToString(original));
            } finally { image.flush(); }
        }
        catch (IOException failed) { throw new IllegalStateException("验收图片读取失败",failed); }
    }
    public Path motionSheet(Path video,Path folder,int durationMs,boolean portrait) {
        Path output=folder.resolve("motion-sheet.png");
        String size=portrait ? "108:192" : "192:108";
        String filter=String.format(Locale.ROOT,"fps=%.6f,scale=%s:force_original_aspect_ratio=decrease,pad=%s:(ow-iw)/2:(oh-ih)/2,tile=4x4",
                16000.0/durationMs,size,size);
        Process process=null;
        try {
            Files.createDirectories(folder);
            process=new ProcessBuilder(properties.ffmpegTool("ffmpeg"),"-hide_banner","-loglevel","error","-y","-i",video.toString(),
                    "-map","0:v:0","-vf",filter,"-frames:v","1","-update","1",output.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(folder.resolve("motion-sheet.log").toFile()).start();
            if (!process.waitFor(45,TimeUnit.SECONDS) || process.exitValue()!=0 || !Files.isRegularFile(output) || Files.size(output)>2*1024*1024)
                throw new IllegalStateException("连续动作证据取帧未完成");
            return output;
        } catch (IOException failed) { throw new IllegalStateException("连续动作证据读取失败",failed); }
        catch (InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException("连续动作证据被中断",interrupted);}
        finally {if(process!=null && process.isAlive())process.destroyForcibly();}
    }
    public boolean hasAudio(Path file) {
        Process process=null;
        try {
            process=new ProcessBuilder(properties.ffmpegTool("ffprobe"),"-v","error","-select_streams","a:0",
                    "-show_entries","stream=index","-of","csv=p=0",file.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(20,TimeUnit.SECONDS) || process.exitValue()!=0) throw new IllegalStateException("音轨检查未完成");
            return !new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).isBlank();
        } catch (IOException failed) { throw new IllegalStateException("音轨检查失败",failed); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("音轨检查被中断",interrupted); }
        finally { if (process!=null && process.isAlive()) process.destroyForcibly(); }
    }
    static double difference(Path first,Path second) {
        try {
            var a=ImageIO.read(first.toFile()); var b=ImageIO.read(second.toFile());
            if (a==null || b==null || a.getWidth()!=b.getWidth() || a.getHeight()!=b.getHeight()) return Double.NaN;
            double sum=0; int count=0;
            for (int y=0;y<a.getHeight();y+=3) for (int x=0;x<a.getWidth();x+=3) {
                int aa=a.getRGB(x,y),bb=b.getRGB(x,y);
                sum+=(Math.abs((aa>>16&255)-(bb>>16&255))+Math.abs((aa>>8&255)-(bb>>8&255))+Math.abs((aa&255)-(bb&255)))/3.0; count++;
            }
            return sum/count;
        } catch (IOException failed) { return Double.NaN; }
    }
}
