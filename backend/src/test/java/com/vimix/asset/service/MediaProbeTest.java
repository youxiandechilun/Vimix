package com.vimix.asset.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vimix.asset.model.StorageRows.MediaKind;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 文件头识别：不信任扩展名或客户端 MIME。 */
class MediaProbeTest {

    private static MediaKind kind(byte[] head) {
        return MediaProbe.sniff(java.util.Arrays.copyOf(head, 32), head.length).kind();
    }

    @Test
    void recognizesSupportedFormats() {
        assertEquals(MediaKind.IMAGE, kind(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00}));
        assertEquals(MediaKind.IMAGE, kind(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}));
        assertEquals(MediaKind.VIDEO, kind("\0\0\0\u0018ftypisom".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals("video/quicktime", MediaProbe.sniff(java.util.Arrays.copyOf(
                "\0\0\0\u0014ftypqt  ".getBytes(StandardCharsets.ISO_8859_1), 32), 12).mimeType());
        assertEquals(MediaKind.AUDIO, kind("ID3\u0004".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    void rejectsDisguisedExecutable() {
        assertEquals(MediaKind.UNKNOWN, kind("MZ\u0090\0".getBytes(StandardCharsets.ISO_8859_1)));
    }
}
