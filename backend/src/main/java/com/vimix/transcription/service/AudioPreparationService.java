package com.vimix.transcription.service;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.process.BoundedProcess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Service;

/** 转写专用音轨提取及有界进程执行，不将媒体正文或进程输出写入应用日志。 */
@Service
public class AudioPreparationService {
    public static final long MAX_WAV_BYTES = 25L * 1024 * 1024;
    private final VimixProperties properties;

    public AudioPreparationService(VimixProperties properties) { this.properties = properties; }

    public Path extract(Path media) throws IOException {
        Path wav = Files.createTempFile("vimix-asr-", ".wav");
        try {
            if (run(List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i",
                    media.toString(), "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", wav.toString()), 120) == null) {
                throw new IOException("音轨提取失败");
            }
            return wav;
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(wav);
            throw ex;
        }
    }

    /** 输出重定向到受控临时文件，先等进程限时退出，再读取限长正文，避免 readAllBytes 先阻塞而绕过超时。 */
    public static String run(List<String> command, int timeoutSeconds) throws IOException {
        try {
            var result = BoundedProcess.run(command, timeoutSeconds, 1024 * 1024, false);
            String text = result.output();
            return result.exitCode() == 0 || result.exitCode() == 3 && text.contains("\"error\"") ? text : null;
        } catch (TimeoutException ex) {
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
