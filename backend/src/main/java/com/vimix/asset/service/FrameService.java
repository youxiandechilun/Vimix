package com.vimix.asset.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

/**
 * 视频预览帧：按 (对象, 毫秒) 用 FFmpeg 抽取 320 宽 JPEG，缓存在 data\temporary\frames，供片段与证据缩略图使用。
 * 缓存可随时清理，丢失后按需重建；不进入素材容量。
 */
@Service
public class FrameService {

    private final StorageService storage;
    private final VimixProperties properties;

    public FrameService(StorageService storage, VimixProperties properties) {
        this.storage = storage;
        this.properties = properties;
    }

    public Path frame(long objectId, long atMs) {
        ObjectRow row = storage.object(objectId);
        if (row.mimeType() == null || !row.mimeType().startsWith("video/") || !storage.exists(row)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "视频文件已不可用");
        }
        long ms = Math.max(0, atMs);
        Path dir = properties.dataPath().resolve("temporary").resolve("frames").resolve(String.valueOf(objectId));
        Path target = dir.resolve(ms + ".jpg");
        if (Files.isRegularFile(target)) {
            return target;
        }
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "f", ".jpg");
            List<String> cmd = List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y",
                    "-ss", String.format(Locale.ROOT, "%.3f", ms / 1000.0), "-i", storage.path(row).toString(),
                    "-frames:v", "1", "-vf", "scale=320:-2", "-q:v", "4", tmp.toString());
            Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0 || Files.size(tmp) == 0) {
                process.destroyForcibly();
                Files.deleteIfExists(tmp);
                throw new BusinessException(ErrorCode.NOT_FOUND, "该时刻无法取帧");
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "取帧失败");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.NOT_FOUND, "取帧被中断");
        }
    }
}
