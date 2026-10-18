package com.vimix.asset.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ProbeResult;
import com.vimix.common.config.VimixProperties;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 以文件头识别真实类型（不信任扩展名或客户端 MIME），用 ffprobe 读取尺寸与时长。
 * 支持 PRD 6.9 首版格式：JPEG／PNG／WebP、MP4／MOV、MP3／WAV／M4A。
 */
@Component
public class MediaProbe {

    private static final Logger log = LoggerFactory.getLogger(MediaProbe.class);

    private final VimixProperties properties;

    public MediaProbe(VimixProperties properties) {
        this.properties = properties;
    }

    public ProbeResult probe(Path file) throws IOException {
        byte[] head = new byte[32];
        int read;
        try (InputStream in = Files.newInputStream(file)) {
            read = in.readNBytes(head, 0, head.length);
        }
        ProbeResult sniffed = sniff(head, read);
        if (sniffed.kind() == MediaKind.UNKNOWN) {
            return sniffed;
        }
        return withSpecs(file, sniffed);
    }

    static ProbeResult sniff(byte[] h, int n) {
        if (n >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) {
            return of("image/jpeg", "jpg", MediaKind.IMAGE);
        }
        if (n >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') {
            return of("image/png", "png", MediaKind.IMAGE);
        }
        if (n >= 12 && ascii(h, 0, 4).equals("RIFF") && ascii(h, 8, 4).equals("WEBP")) {
            return of("image/webp", "webp", MediaKind.IMAGE);
        }
        if (n >= 12 && ascii(h, 0, 4).equals("RIFF") && ascii(h, 8, 4).equals("WAVE")) {
            return of("audio/wav", "wav", MediaKind.AUDIO);
        }
        if (n >= 12 && ascii(h, 4, 4).equals("ftyp")) {
            String brand = ascii(h, 8, 4);
            if (brand.startsWith("M4A") || brand.startsWith("M4B")) {
                return of("audio/mp4", "m4a", MediaKind.AUDIO);
            }
            if (brand.startsWith("qt")) {
                return of("video/quicktime", "mov", MediaKind.VIDEO);
            }
            return of("video/mp4", "mp4", MediaKind.VIDEO);
        }
        if (n >= 3 && ascii(h, 0, 3).equals("ID3")) {
            return of("audio/mpeg", "mp3", MediaKind.AUDIO);
        }
        if (n >= 2 && (h[0] & 0xFF) == 0xFF && ((h[1] & 0xE0) == 0xE0)) {
            return of("audio/mpeg", "mp3", MediaKind.AUDIO);
        }
        return of("application/octet-stream", "bin", MediaKind.UNKNOWN);
    }

    private ProbeResult withSpecs(Path file, ProbeResult base) {
        List<String> command = List.of(properties.ffmpegTool("ffprobe"), "-v", "error", "-select_streams",
                base.kind() == MediaKind.AUDIO ? "a:0" : "v:0", "-show_entries",
                "stream=width,height:format=duration", "-of", "default=noprint_wrappers=1", file.toString());
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return base;
            }
            Integer width = null;
            Integer height = null;
            Long duration = null;
            for (String line : output.split("\\R")) {
                String[] kv = line.split("=", 2);
                if (kv.length != 2 || kv[1].equals("N/A")) {
                    continue;
                }
                switch (kv[0]) {
                    case "width" -> width = Integer.valueOf(kv[1].trim());
                    case "height" -> height = Integer.valueOf(kv[1].trim());
                    case "duration" -> duration = Math.round(Double.parseDouble(kv[1].trim()) * 1000);
                    default -> { }
                }
            }
            if (base.kind() == MediaKind.IMAGE) {
                duration = null;
            }
            return new ProbeResult(base.mimeType(), base.extension(), base.kind(), width, height, duration);
        } catch (IOException | NumberFormatException ex) {
            log.warn("ffprobe 读取失败：{}", ex.getMessage());
            return base;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return base;
        }
    }

    private static ProbeResult of(String mime, String ext, MediaKind kind) {
        return new ProbeResult(mime, ext, kind, null, null, null);
    }

    private static String ascii(byte[] h, int offset, int length) {
        return new String(h, offset, length, StandardCharsets.US_ASCII);
    }
}
