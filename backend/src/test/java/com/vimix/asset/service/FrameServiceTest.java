package com.vimix.asset.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrameServiceTest {
    @TempDir Path dir;
    private StorageService storage;
    private VimixProperties properties;
    private FrameService frames;

    @BeforeEach
    void prepare() throws Exception {
        storage = mock(StorageService.class);
        properties = mock(VimixProperties.class);
        ObjectRow row = new ObjectRow(143, 7, "REFERENCE", "hash", 10, "video/mp4", "reference/7/test.mp4",
                160, 90, 1000L, Instant.EPOCH);
        when(properties.dataPath()).thenReturn(dir);
        when(properties.ffmpegTool("ffmpeg")).thenReturn("ffmpeg");
        when(storage.object(143)).thenReturn(row);
        when(storage.exists(row)).thenReturn(true);
        when(storage.path(row)).thenReturn(dir.resolve("source.mp4"));
        doAnswer(call -> { Files.deleteIfExists(call.getArgument(0)); return null; }).when(storage).discard(any());
        frames = spy(new FrameService(storage, properties));
    }

    @Test
    void cachedFramesDoNotLaunchAnotherProcess() throws Exception {
        Path cached = dir.resolve("temporary/frames/143/200.jpg");
        Files.createDirectories(cached.getParent());
        Files.write(cached, new byte[] { 1 });
        assertEquals(cached, frames.frame(143, 200));
        verify(frames, never()).startProcess(anyList());
    }

    @Test
    void timedOutProcessIsTerminatedAndItsTemporaryFileRemoved() throws Exception {
        Process process = mock(Process.class);
        when(process.waitFor(anyLong(), eq(TimeUnit.NANOSECONDS))).thenReturn(false);
        when(process.waitFor(1, TimeUnit.SECONDS)).thenReturn(true);
        when(process.isAlive()).thenReturn(true);
        doReturn(process).when(frames).startProcess(anyList());
        assertThrows(BusinessException.class, () -> frames.frame(143, 200));
        verify(process).destroyForcibly();
        verify(process, never()).getInputStream();
        assertNoTemporaryFrames();
        // 超时后信号量和锁均应释放，允许立即重试。
        doAnswer(call -> successful(call.getArgument(0))).when(frames).startProcess(anyList());
        assertTrue(Files.isRegularFile(frames.frame(143, 200)));
        assertNoTemporaryFrames();
    }

    @Test
    void failedProcessStartAndInterruptedWaitCleanTheirTemporaryFiles() throws Exception {
        doThrow(new IOException("process failed")).when(frames).startProcess(anyList());
        assertThrows(BusinessException.class, () -> frames.frame(143, 200));
        assertNoTemporaryFrames();
        Process process = mock(Process.class);
        when(process.waitFor(anyLong(), eq(TimeUnit.NANOSECONDS))).thenThrow(new InterruptedException());
        when(process.waitFor(1, TimeUnit.SECONDS)).thenReturn(true);
        when(process.isAlive()).thenReturn(true);
        doReturn(process).when(frames).startProcess(anyList());
        try {
            assertThrows(BusinessException.class, () -> frames.frame(143, 200));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verify(process).destroyForcibly();
        assertNoTemporaryFrames();
    }

    @Test
    void simultaneousRequestsForTheSameFrameShareOneExtraction() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            Process process = successful(call.getArgument(0));
            when(process.waitFor(anyLong(), eq(TimeUnit.NANOSECONDS))).thenAnswer(wait -> {
                started.countDown();
                return release.await(3, TimeUnit.SECONDS);
            });
            return process;
        }).when(frames).startProcess(anyList());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> frames.frame(143, 200));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var second = pool.submit(() -> frames.frame(143, 200));
            assertThrows(TimeoutException.class, () -> second.get(100, TimeUnit.MILLISECONDS));
            verify(frames, times(1)).startProcess(anyList());
            release.countDown();
            assertEquals(first.get(3, TimeUnit.SECONDS), second.get(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        verify(frames, times(1)).startProcess(anyList());
    }

    @Test
    void manyDifferentFramesLaunchAtMostTwoProcessesTogether() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        AtomicInteger launched = new AtomicInteger();
        doAnswer(call -> {
            Process process = successful(call.getArgument(0));
            launched.incrementAndGet();
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            when(process.waitFor(anyLong(), eq(TimeUnit.NANOSECONDS))).thenAnswer(wait -> {
                started.countDown();
                boolean done = release.await(3, TimeUnit.SECONDS);
                active.decrementAndGet();
                return done;
            });
            return process;
        }).when(frames).startProcess(anyList());
        try (var pool = Executors.newFixedThreadPool(3)) {
            var first = pool.submit(() -> frames.frame(143, 10));
            var second = pool.submit(() -> frames.frame(143, 20));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var third = pool.submit(() -> frames.frame(143, 30));
            assertThrows(TimeoutException.class, () -> third.get(100, TimeUnit.MILLISECONDS));
            assertEquals(2, launched.get());
            release.countDown();
            assertNotNull(first.get(3, TimeUnit.SECONDS));
            assertNotNull(second.get(3, TimeUnit.SECONDS));
            assertNotNull(third.get(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        assertEquals(2, maximum.get());
        assertEquals(3, launched.get());
    }

    @Test
    void slowProcessExitRetainsItsSlotAndTemporaryFileUntilConfirmedExit() throws Exception {
        List<Path> pendingFiles = new ArrayList<>();
        List<Process> pendingProcesses = new ArrayList<>();
        List<AtomicBoolean> alive = new ArrayList<>();
        List<CompletableFuture<Process>> exits = new ArrayList<>();
        AtomicInteger launched = new AtomicInteger();
        doAnswer(call -> {
            List<String> command = call.getArgument(0);
            if (launched.incrementAndGet() > 2) {
                return successful(command);
            }
            Path temporary = Path.of(command.get(command.size() - 1));
            Files.write(temporary, new byte[] { 1 });
            Process process = mock(Process.class);
            AtomicBoolean running = new AtomicBoolean(true);
            CompletableFuture<Process> exit = new CompletableFuture<>();
            when(process.waitFor(anyLong(), any(TimeUnit.class))).thenReturn(false);
            when(process.isAlive()).thenAnswer(check -> running.get());
            when(process.onExit()).thenReturn(exit);
            pendingFiles.add(temporary);
            pendingProcesses.add(process);
            alive.add(running);
            exits.add(exit);
            return process;
        }).when(frames).startProcess(anyList());
        assertThrows(BusinessException.class, () -> frames.frame(143, 200));
        assertThrows(BusinessException.class, () -> frames.frame(143, 300));
        assertTrue(pendingFiles.stream().allMatch(Files::exists));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var third = pool.submit(() -> frames.frame(143, 400));
            assertThrows(TimeoutException.class, () -> third.get(100, TimeUnit.MILLISECONDS));
            assertEquals(2, launched.get(), "存活的两个旧进程仍占用抽帧槽");
            alive.get(0).set(false);
            exits.get(0).complete(pendingProcesses.get(0));
            assertNotNull(third.get(3, TimeUnit.SECONDS));
            assertFalse(Files.exists(pendingFiles.get(0)));
            assertTrue(Files.exists(pendingFiles.get(1)), "另一个未退出进程的文件暂不能删除");
        } finally {
            for (int i = 0; i < exits.size(); i++) {
                alive.get(i).set(false);
                exits.get(i).complete(pendingProcesses.get(i));
            }
        }
        assertEquals(3, launched.get());
        assertTrue(pendingFiles.stream().noneMatch(Files::exists));
        assertNoTemporaryFrames();
    }

    @Test
    void realFfmpegExtractsAnEndFrameUnderTheOriginalRequestedKey() throws Exception {
        Process fixture;
        try {
            fixture = new ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                    "color=c=blue:s=160x90:r=25:d=1", "-c:v", "mpeg4", dir.resolve("source.mp4").toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException ex) {
            org.junit.jupiter.api.Assumptions.abort("本机未安装 FFmpeg，跳过真实抽帧验证");
            return;
        }
        assertTrue(fixture.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, fixture.exitValue());
        Path extracted = frames.frame(143, 1200);
        assertEquals("1200.jpg", extracted.getFileName().toString());
        assertEquals(320, ImageIO.read(extracted.toFile()).getWidth());
        assertEquals(extracted, frames.frame(143, 1200));
        verify(frames, times(1)).startProcess(anyList());
        assertNoTemporaryFrames();
    }

    private Process successful(List<String> command) throws Exception {
        Files.write(Path.of(command.get(command.size() - 1)), new byte[] { 1 });
        Process process = mock(Process.class);
        when(process.waitFor(anyLong(), eq(TimeUnit.NANOSECONDS))).thenReturn(true);
        when(process.exitValue()).thenReturn(0);
        return process;
    }

    private void assertNoTemporaryFrames() throws Exception {
        Path folder = dir.resolve("temporary/frames/143");
        if (Files.exists(folder)) {
            try (var files = Files.list(folder)) {
                assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith("f")));
            }
        }
    }
}
