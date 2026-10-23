package com.vimix.transcription.service;

import com.vimix.common.config.VimixProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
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
        Path output = Files.createTempFile("vimix-asr-output-", ".json");
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
                    .redirectOutput(output.toFile()).start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                return null;
            }
            if (Files.size(output) > 1024 * 1024) return null;
            String text = Files.readString(output, StandardCharsets.UTF_8);
            return process.exitValue() == 0 || process.exitValue() == 3 && text.contains("\"error\"") ? text : null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            boolean interrupted = Thread.interrupted();
            try {
                if (process != null) {
                    stop(process);
                    process.getInputStream().close();
                    process.getErrorStream().close();
                    process.getOutputStream().close();
                }
                deleteOutput(output);
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private static void stop(Process process) throws IOException {
        if (!process.isAlive()) return;
        var handles = new ArrayList<>(process.descendants().toList());
        handles.add(process.toHandle());
        for (var handle : handles) if (handle.isAlive()) handle.destroyForcibly();
        try {
            CompletableFuture.allOf(handles.stream().map(ProcessHandle::onExit).toArray(CompletableFuture[]::new))
                    .get(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("转写进程清理被中断", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IOException("转写进程未能在限定时间结束", ex);
        }
    }

    /** Windows 退出通知可能早于重定向文件句柄完全释放；仅在进程已结束后做短暂删除重试。 */
    private static void deleteOutput(Path output) throws IOException {
        IOException failure = null;
        for (int attempt = 0; attempt < 10; attempt++) {
            try { Files.deleteIfExists(output); return; }
            catch (IOException ex) { failure = ex; }
            try { Thread.sleep(50); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException("转写临时文件清理被中断", ex); }
        }
        throw failure;
    }
}
