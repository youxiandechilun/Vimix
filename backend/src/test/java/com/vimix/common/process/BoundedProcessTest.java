package com.vimix.common.process;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BoundedProcessTest {
    @TempDir Path root;

    @Test void returnsExitCodeAndKeepsDiagnosticsSeparateWhenRequested() throws Exception {
        var result = BoundedProcess.run(command("output"), 10, 1024, false);
        assertEquals(3, result.exitCode());
        assertEquals("{\"error\":\"expected\"}", result.output());
        assertTrue(BoundedProcess.run(command("output"), 10, 1024, true).output().contains("diagnostic"));
    }

    @Test void silentProcessTimesOutAndIsReaped() {
        Path pid = root.resolve("timeout.pid");
        assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
            assertThrows(TimeoutException.class, () -> BoundedProcess.run(command("hang", pid.toString()), 1, 1024, true));
            assertFalse(ProcessHandle.of(Long.parseLong(Files.readString(pid))).map(ProcessHandle::isAlive).orElse(false));
        });
    }

    @Test void excessiveOutputFailsWithoutWaitingForProcessTimeout() {
        assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
            IOException error = assertThrows(IOException.class,
                    () -> BoundedProcess.run(command("flood"), 60, 1024, true));
            assertTrue(error.getMessage().contains("输出超过上限"));
        });
    }

    @Test void interruptionReapsTheProcess() throws Exception {
        Path pid = root.resolve("interrupt.pid");
        var failure = new AtomicReference<Throwable>();
        Thread worker = Thread.ofPlatform().start(() -> {
            try { BoundedProcess.run(command("hang", pid.toString()), 60, 1024, true); }
            catch (Throwable ex) { failure.set(ex); }
        });
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
                while (!Files.exists(pid)) Thread.sleep(20);
            });
            worker.interrupt();
            worker.join(8000);
            assertFalse(worker.isAlive());
            assertInstanceOf(InterruptedException.class, failure.get());
            assertFalse(ProcessHandle.of(Long.parseLong(Files.readString(pid))).map(ProcessHandle::isAlive).orElse(false));
        } finally {
            worker.interrupt();
            worker.join(8000);
        }
    }

    @Test void startFailureDoesNotBecomeATimeout() {
        assertThrows(IOException.class, () -> BoundedProcess.run(List.of(root.resolve("missing-command").toString()), 1, 1024, true));
    }

    private static List<String> command(String... args) {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString(),
                "-cp", System.getProperty("java.class.path"), Child.class.getName()));
        command.addAll(List.of(args));
        return command;
    }

    public static class Child {
        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "output" -> {
                    System.out.print("{\"error\":\"expected\"}");
                    System.err.print("diagnostic");
                    System.exit(3);
                }
                case "hang" -> {
                    Files.writeString(Path.of(args[1]), Long.toString(ProcessHandle.current().pid()));
                    Thread.sleep(60_000);
                }
                case "flood" -> {
                    System.out.write(new byte[128 * 1024]);
                    System.out.flush();
                    Thread.sleep(60_000);
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
        }
    }
}
