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
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;

/**
 * 视频预览帧：按 (对象, 毫秒) 用 FFmpeg 抽取 320 宽 JPEG，缓存在 data\temporary\frames，供片段与证据缩略图使用。
 * 缓存可随时清理，丢失后按需重建；不进入素材容量。
 */
@Service
public class FrameService {

    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final int LOCK_STRIPES = 64;

    private final StorageService storage;
    private final VimixProperties properties;
    private final Semaphore extractionSlots = new Semaphore(2, true);
    private final ReentrantLock[] frameLocks = new ReentrantLock[LOCK_STRIPES];

    public FrameService(StorageService storage, VimixProperties properties) {
        this.storage = storage;
        this.properties = properties;
        for (int i = 0; i < frameLocks.length; i++) {
            frameLocks[i] = new ReentrantLock();
        }
    }

    public Path frame(long objectId, long atMs) {
        ObjectRow row = storage.object(objectId);
        if (row.mimeType() == null || !row.mimeType().startsWith("video/") || !storage.exists(row)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "视频文件已不可用");
        }
        long ms = Math.max(0, atMs);
        Path dir = properties.dataPath().resolve("temporary").resolve("frames").resolve(String.valueOf(objectId));
        Path target = dir.resolve(ms + ".jpg");
        if (cached(target)) {
            return target;
        }
        // 固定数量的锁条带避免同一帧重复抽取，同时不为每个视频时刻永久保存锁对象。
        ReentrantLock lock = frameLocks[Math.floorMod(31 * Long.hashCode(objectId) + Long.hashCode(ms), LOCK_STRIPES)];
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        boolean locked = false;
        boolean slot = false;
        Path tmp = null;
        Process process = null;
        try {
            locked = lock.tryLock(remaining(deadline), TimeUnit.NANOSECONDS);
            if (!locked) {
                throw unavailable();
            }
            if (cached(target)) {
                return target;
            }
            slot = extractionSlots.tryAcquire(remaining(deadline), TimeUnit.NANOSECONDS);
            if (!slot) {
                throw unavailable();
            }
            Files.createDirectories(dir);
            tmp = Files.createTempFile(dir, "f", ".jpg");
            // 小于 200ms 的尾片段可能将预览时刻落到视频外；只调整采样点，缓存键与签名仍用请求时刻。
            long sampleMs = row.durationMs() != null && row.durationMs() > 0
                    ? Math.min(ms, Math.max(0, row.durationMs() - 200)) : ms;
            List<String> cmd = List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
                    "-ss", String.format(Locale.ROOT, "%.3f", sampleMs / 1000.0), "-threads", "1", "-i",
                    storage.path(row).toString(), "-frames:v", "1", "-vf", "scale=320:-2", "-threads", "1",
                    "-q:v", "4", tmp.toString());
            process = startProcess(cmd);
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS) || process.exitValue() != 0
                    || Files.size(tmp) == 0) {
                throw unavailable();
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "取帧失败");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.NOT_FOUND, "取帧被中断");
        } finally {
            try {
                if (process != null && process.isAlive() && !terminate(process)) {
                    Path pending = tmp;
                    boolean heldSlot = slot;
                    // 强制终止不保证立即退出。直到真实退出才清理文件、归还进程槽，不另开轮询线程。
                    process.onExit().thenRun(() -> cleanup(pending, heldSlot));
                } else {
                    cleanup(tmp, slot);
                }
            } finally {
                if (locked) {
                    lock.unlock();
                }
            }
        }
    }

    Process startProcess(List<String> command) throws IOException {
        // 不在 waitFor 前读取管道；FFmpeg 卡住时仍能执行有限等待并终止进程。
        return new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static boolean cached(Path target) {
        try {
            return Files.isRegularFile(target) && Files.size(target) > 0;
        } catch (IOException ex) {
            return false;
        }
    }

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    private static boolean terminate(Process process) {
        process.destroyForcibly();
        // Windows 上等文件句柄释放后再清理临时帧；保留调用方原有中断状态。
        boolean interrupted = Thread.interrupted();
        try {
            return process.waitFor(1, TimeUnit.SECONDS) || !process.isAlive();
        } catch (InterruptedException ex) {
            interrupted = true;
            return !process.isAlive();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void cleanup(Path temporary, boolean heldSlot) {
        try {
            if (temporary != null) {
                storage.discard(temporary);
            }
        } finally {
            if (heldSlot) {
                extractionSlots.release();
            }
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCode.NOT_FOUND, "预览帧暂时不可用，请重试");
    }
}
