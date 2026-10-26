package com.vimix.workbench.service.media;

import com.vimix.common.config.VimixProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** 本机处理已交付文件；按确认画幅统一规格并保留完整画面，续接使用最后一个实际解码帧。 */
@Component
public class VideoFramePreparation {
    private final VimixProperties properties;

    public VideoFramePreparation(VimixProperties properties) { this.properties=properties; }

    public Path image(Path input, Path workDir, String name, boolean portrait) {
        return image(input,workDir,name,portrait,"9:16");
    }

    public Path image(Path input,Path workDir,String name,String aspectRatio) {
        return image(input,workDir,name,true,aspectRatio);
    }

    public Path image(Path input,Path workDir,String name,boolean normalize,String aspectRatio) {
        List<String> args=new ArrayList<>(List.of("-i",input.toString(),"-map","0:v:0"));
        if (normalize) args.addAll(List.of("-vf",VideoFrameSize.of(aspectRatio).fit()));
        args.addAll(List.of("-frames:v","1","-c:v","png","-update","1"));
        return run(input,workDir,name+".png",args);
    }

    public Path lastFrame(Path input, Path workDir, String name) {
        return lastFrame(input,workDir,name,"9:16");
    }

    public Path lastFrame(Path input,Path workDir,String name,String aspectRatio) {
        // reverse仅缓存末尾一秒；第一输出帧就是最后实际帧，而不是末尾一秒的起始帧。
        return run(input,workDir,name+".png",List.of("-sseof","-1","-i",input.toString(),"-map","0:v:0",
                "-vf","reverse,"+VideoFrameSize.of(aspectRatio).fit(),"-frames:v","1","-c:v","png","-update","1"));
    }

    public Path video(Path input, Path workDir, String name) {
        return video(input,workDir,name,"9:16");
    }

    public Path video(Path input,Path workDir,String name,String aspectRatio) {
        return run(input,workDir,name+".mp4",List.of("-i",input.toString(),"-map","0:v:0","-map","0:a?",
                "-vf",VideoFrameSize.of(aspectRatio).fit()+",fps=30","-c:v","libx264","-preset","fast","-crf","20","-pix_fmt","yuv420p",
                "-c:a","aac","-ar","48000","-ac","2","-movflags","+faststart"));
    }

    private Path run(Path input, Path workDir, String name, List<String> args) {
        if (!name.matches("[A-Za-z0-9._-]+") || !Files.isRegularFile(input)) {
            throw new IllegalStateException("用于生成的媒体文件不可用");
        }
        Path output=workDir.resolve(name).toAbsolutePath().normalize();
        if (output.equals(input.toAbsolutePath().normalize())) throw new IllegalArgumentException("媒体处理不能覆盖来源");
        Path log=workDir.resolve(name+".ffmpeg.log");
        Process process=null;
        try {
            Files.createDirectories(workDir);
            List<String> command=new ArrayList<>(List.of(properties.ffmpegTool("ffmpeg"),"-hide_banner","-loglevel","error","-y"));
            command.addAll(args); command.add(output.toString());
            process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            if (!process.waitFor(180,TimeUnit.SECONDS)) throw new IllegalStateException("媒体规格整理超时");
            if (process.exitValue()!=0 || !Files.isRegularFile(output) || Files.size(output)==0) {
                throw new IllegalStateException("媒体规格整理失败，原生成结果将继续核实");
            }
            return output;
        } catch (IOException ex) {
            throw new IllegalStateException("媒体处理工具或文件不可用",ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("媒体处理已中断",ex);
        } finally {
            if (process!=null && process.isAlive()) process.destroyForcibly();
            try { Files.deleteIfExists(log); } catch (IOException ignored) { }
        }
    }
}
