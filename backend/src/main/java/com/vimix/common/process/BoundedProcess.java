package com.vimix.common.process;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 本机媒体命令的统一边界：限时、限长输出，并在失败或中断时回收子进程。 */
public final class BoundedProcess {
    public record Result(int exitCode, String output) {}

    private BoundedProcess() {}

    public static Result run(List<String> command, int timeoutSeconds, int maxOutputBytes, boolean mergeError)
            throws IOException, InterruptedException, TimeoutException {
        if (timeoutSeconds <= 0 || maxOutputBytes <= 0 || maxOutputBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("进程时限和输出上限必须是有效正数");
        }
        Path output = Files.createTempFile("vimix-process-", ".log");
        Process process = null;
        Throwable failure = null;
        try {
            var builder = new ProcessBuilder(command).redirectOutput(output.toFile());
            if (mergeError) builder.redirectErrorStream(true);
            else builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            process.getOutputStream().close();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (Files.size(output) > maxOutputBytes) throw new IOException("媒体进程输出超过上限");
                if (System.nanoTime() >= deadline) throw new TimeoutException("媒体处理超时");
            }
            try (var input = Files.newInputStream(output)) {
                byte[] bytes = input.readNBytes(maxOutputBytes + 1);
                if (bytes.length > maxOutputBytes) throw new IOException("媒体进程输出超过上限");
                return new Result(process.exitValue(), new String(bytes, StandardCharsets.UTF_8));
            }
        } catch (IOException | InterruptedException | TimeoutException | RuntimeException ex) {
            failure = ex;
            throw ex;
        } finally {
            boolean interrupted = Thread.interrupted();
            try {
                cleanup(process, output);
            } catch (IOException cleanup) {
                if (failure != null) failure.addSuppressed(cleanup);
                else throw cleanup;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private static void cleanup(Process process, Path output) throws IOException {
        IOException failure = null;
        try { if (process != null) stop(process); }
        catch (IOException ex) { failure = ex; }
        try { deleteOutput(output); }
        catch (IOException ex) {
            if (failure == null) failure = ex;
            else failure.addSuppressed(ex);
        }
        if (failure != null) throw failure;
    }

    private static void stop(Process process) throws IOException {
        if (process.isAlive()) {
            var handles = new ArrayList<>(process.descendants().toList());
            handles.add(process.toHandle());
            for (var handle : handles) if (handle.isAlive()) handle.destroyForcibly();
            try {
                CompletableFuture.allOf(handles.stream().map(ProcessHandle::onExit).toArray(CompletableFuture[]::new))
                        .get(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("媒体进程清理被中断", ex);
            } catch (ExecutionException | TimeoutException ex) {
                throw new IOException("媒体进程未能在限定时间结束", ex);
            }
        }
        process.getInputStream().close();
        process.getErrorStream().close();
        process.getOutputStream().close();
    }

    /** Windows 的退出通知可能早于重定向文件句柄释放。 */
    private static void deleteOutput(Path output) throws IOException {
        IOException failure = null;
        for (int attempt = 0; attempt < 10; attempt++) {
            try { Files.deleteIfExists(output); return; }
            catch (IOException ex) { failure = ex; }
            try { Thread.sleep(50); }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("媒体临时文件清理被中断", ex);
            }
        }
        throw failure;
    }
}
