package com.vimix.transcription.service;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class AudioPreparationServiceTest {
    @Test void silentChildCannotBlockBeforeTimeout() {
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows")
                ? "java.exe" : "java").toString();
        assertTimeoutPreemptively(Duration.ofSeconds(8), () -> assertNull(AudioPreparationService.run(
                List.of(java, "-cp", System.getProperty("java.class.path"), HangingProcess.class.getName()), 1)));
    }

    public static class HangingProcess {
        public static void main(String[] args) throws InterruptedException { Thread.sleep(60_000); }
    }
}
