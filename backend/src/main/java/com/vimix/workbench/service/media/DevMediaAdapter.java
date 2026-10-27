package com.vimix.workbench.service.media;

import com.vimix.common.config.VimixProperties;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * 本机开发模拟媒体（仅 is_dev 模型、local 环境）：用 FFmpeg 由输入素材或渐变画面按确认画幅合成图片／视频，
 * 结果在界面标注“模拟结果”，不代表真实模型生成，也不叠加任何文字或标识。
 */
@Component
public class DevMediaAdapter implements MediaAdapter {

    private final VimixProperties properties;

    public DevMediaAdapter(VimixProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean supports(ModelRow model) {
        return model.isDev() && properties.isLocal() && List.of("dev-image", "dev-video").contains(model.protocol());
    }

    @Override
    public Submission submit(Input input) {
        String seed = UUID.randomUUID().toString().substring(0, 8);
        Path out = input.workDir().resolve("dev-" + seed + (input.kind() == Kind.IMAGE ? ".png" : ".mp4"));
        int hue = Math.abs(input.prompt().hashCode()) % 360;
        List<String> cmd = new ArrayList<>(List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y"));
        double seconds = Math.max(1, input.durationMs() / 1000.0);
        VideoFrameSize size=dimensions(input);
        String dimensions=size.width()+"x"+size.height();
        String fit="scale="+size.width()+":"+size.height()+":force_original_aspect_ratio=increase,crop="+size.width()+":"+size.height();
        if (input.kind() == Kind.IMAGE) {
            if (input.inputImage() != null) {
                cmd.addAll(List.of("-i", input.inputImage().toString(), "-vf",
                        fit + ",eq=saturation=1.15:contrast=1.04", "-frames:v", "1", out.toString()));
            } else {
                cmd.addAll(List.of("-f", "lavfi", "-i", gradient(hue,1,dimensions), "-frames:v", "1", out.toString()));
            }
        } else if (input.inputVideo() != null) {
            cmd.addAll(List.of("-i", input.inputVideo().toString(), "-t", fmt(seconds), "-vf", fit + ",fps=30",
                    "-an", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+faststart", out.toString()));
        } else if (input.inputImage() != null) {
            int frames = (int) Math.round(seconds * 30);
            cmd.addAll(List.of("-loop", "1", "-i", input.inputImage().toString(), "-vf",
                    "scale="+(size.width()*2)+":"+(size.height()*2)+":force_original_aspect_ratio=increase,crop="
                            +(size.width()*2)+":"+(size.height()*2)+",zoompan=z='min(zoom+0.0012,1.15)':d="
                            +frames+":x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s="+dimensions+":fps=30",
                    "-t", fmt(seconds), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+faststart", out.toString()));
        } else {
            cmd.addAll(List.of("-f", "lavfi", "-i", gradient(hue,seconds,dimensions), "-t", fmt(seconds), "-c:v", "libx264",
                    "-pix_fmt", "yuv420p", "-movflags", "+faststart", out.toString()));
        }
        String error = run(cmd);
        if (error == null && properties.devMediaDelaySeconds() > 0) {
            try {
                TimeUnit.SECONDS.sleep(properties.devMediaDelaySeconds());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        if (error != null) {
            throw new IllegalStateException("开发模拟生成失败：" + error);
        }
        return new Submission("devsim-" + seed, out);
    }

    @Override
    public Poll poll(Input input, String providerTaskId) {
        return new Poll("UNKNOWN", null, "开发模拟任务为同步完成，无需查询");
    }

    private static VideoFrameSize dimensions(Input input) {
        if (input.kind()==Kind.VIDEO) return VideoFrameSize.of(input.aspectRatio());
        return switch (input.aspectRatio()==null ? "9:16" : input.aspectRatio()) {
            case "1:1" -> new VideoFrameSize(1024,1024);
            case "2:1" -> new VideoFrameSize(1440,720);
            case "4:3" -> new VideoFrameSize(1024,768);
            case "3:4" -> new VideoFrameSize(768,1024);
            case "3:2" -> new VideoFrameSize(1080,720);
            case "2:3" -> new VideoFrameSize(720,1080);
            default -> VideoFrameSize.of(input.aspectRatio());
        };
    }

    private static String gradient(int hue,double seconds,String dimensions) {
        String c0 = hsvHex(hue, 0.45, 0.55);
        String c1 = hsvHex((hue + 40) % 360, 0.25, 0.92);
        return "gradients=s="+dimensions+":c0=0x" + c0 + ":c1=0x" + c1 + ":speed=0.015:d=" + fmt(seconds);
    }

    private static String hsvHex(int h, double s, double v) {
        double c = v * s;
        double x = c * (1 - Math.abs((h / 60.0) % 2 - 1));
        double m = v - c;
        double[] rgb = h < 60 ? new double[] {c, x, 0} : h < 120 ? new double[] {x, c, 0} : h < 180 ? new double[] {0, c, x}
                : h < 240 ? new double[] {0, x, c} : h < 300 ? new double[] {x, 0, c} : new double[] {c, 0, x};
        return String.format("%02x%02x%02x", (int) ((rgb[0] + m) * 255), (int) ((rgb[1] + m) * 255), (int) ((rgb[2] + m) * 255));
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String run(List<String> command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(180, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "超时";
            }
            return process.exitValue() == 0 ? null : output.substring(0, Math.min(output.length(), 300));
        } catch (IOException ex) {
            return "未找到 FFmpeg";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "中断";
        }
    }
}
