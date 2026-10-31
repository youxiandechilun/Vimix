package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Random;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import javax.imageio.metadata.IIOMetadataNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatImageEncoderTest {
    @TempDir Path directory;

    @Test void opaquePhotoTransportKeepsDimensionsSmallTextAnd444WhileSourceFileAndHashStayUnchanged() throws Exception {
        byte[] original = fixturePng(false), before = original.clone();
        Path file = directory.resolve("original.png"); Files.write(file, original);
        String sourceHash = hash(original); var modified = Files.getLastModifiedTime(file);
        var encoded = ChatImageEncoder.compact("image/png", original);
        assertEquals("image/jpeg", encoded.mimeType());
        assertTrue(encoded.bytes().length <= original.length * .85);
        var source = ImageIO.read(new ByteArrayInputStream(original));
        var actual = ImageIO.read(new ByteArrayInputStream(encoded.bytes()));
        assertEquals(source.getWidth(), actual.getWidth()); assertEquals(source.getHeight(), actual.getHeight());
        assertFalse(actual.getColorModel().hasAlpha());
        double squareError = 0; long samples = 0;
        for (int y = 0; y < source.getHeight(); y++) for (int x = 0; x < source.getWidth(); x++) {
            int a = source.getRGB(x, y), b = actual.getRGB(x, y);
            for (int shift : new int[]{0, 8, 16}) { int d = ((a >> shift) & 255) - ((b >> shift) & 255); squareError += d * d; samples++; }
        }
        double psnr = 10 * Math.log10(255.0 * 255.0 / (squareError / samples));
        assertTrue(psnr > 35, "Dense-noise photo fixture PSNR=" + psnr);
        // Crisp 14px text remains at the same pixels; verify the foreground mask, not a resized thumbnail.
        for (int y = 30; y < 65; y++) for (int x = 25; x < 470; x++)
            assertEquals((source.getRGB(x, y) & 255) < 128, (actual.getRGB(x, y) & 255) < 128, "text pixel " + x + "," + y);
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(encoded.bytes()))) {
            var reader = ImageIO.getImageReaders(input).next();
            try {
                reader.setInput(input); var tree = (IIOMetadataNode) reader.getImageMetadata(0).getAsTree("javax_imageio_jpeg_image_1.0");
                var components = tree.getElementsByTagName("componentSpec"); assertEquals(3, components.getLength());
                for (int i = 0; i < components.getLength(); i++) {
                    var component = (IIOMetadataNode) components.item(i);
                    assertEquals("1", component.getAttribute("HsamplingFactor")); assertEquals("1", component.getAttribute("VsamplingFactor"));
                }
            } finally { reader.dispose(); }
        }
        assertArrayEquals(before, original); assertEquals(sourceHash, hash(Files.readAllBytes(file)));
        assertEquals(modified, Files.getLastModifiedTime(file));
        var unit = ChatImageEncoder.image("ASSET:8 保留标签", "image/png", original);
        assertEquals("ASSET:8 保留标签", unit.name()); assertEquals("image/jpeg", unit.mimeType());
        assertArrayEquals(encoded.bytes(), Base64.getDecoder().decode(unit.base64()));
        System.out.printf(java.util.Locale.ROOT, "CHAT_IMAGE_FIXTURE beforeBytes=%d afterBytes=%d width=%d height=%d psnr=%.3f sourceHash=%s outputHash=%s sourceUnchanged=true%n",
                original.length, encoded.bytes().length, actual.getWidth(), actual.getHeight(), psnr, sourceHash, hash(encoded.bytes()));
    }

    @Test void anyTransparentPixelKeepsExactPngBytesAndAlphaWithoutCompositingABackground() throws Exception {
        byte[] original = fixturePng(true);
        assertTrue(original.length >= ChatImageEncoder.MIN_PNG_BYTES);
        var encoded = ChatImageEncoder.compact("image/png", original);
        assertEquals("image/png", encoded.mimeType()); assertArrayEquals(original, encoded.bytes());
        var image = ImageIO.read(new ByteArrayInputStream(encoded.bytes()));
        assertTrue(image.getColorModel().hasAlpha()); assertEquals(127, image.getRGB(0, 0) >>> 24);
    }

    @Test void fullyOpaqueAlphaChannelCanCompactWithoutResizingOrInventingABackground() throws Exception {
        var source = ImageIO.read(new ByteArrayInputStream(fixturePng(false)));
        var rgba = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = rgba.createGraphics(); try { graphics.drawImage(source, 0, 0, null); } finally { graphics.dispose(); }
        var bytes = new ByteArrayOutputStream(); ImageIO.write(rgba, "png", bytes);
        assertTrue(rgba.getColorModel().hasAlpha());
        var encoded = ChatImageEncoder.compact("image/png", bytes.toByteArray());
        assertEquals("image/jpeg", encoded.mimeType());
        var result = ImageIO.read(new ByteArrayInputStream(encoded.bytes()));
        assertEquals(rgba.getWidth(), result.getWidth()); assertEquals(rgba.getHeight(), result.getHeight());
    }

    @Test void tinyUnsupportedInvalidAnimationExifAndOversizedPixelInputsKeepOriginalTransportBytes() throws Exception {
        byte[] large = fixturePng(false);
        for (var encoded : java.util.List.of(ChatImageEncoder.compact("image/jpeg", large),
                ChatImageEncoder.compact("image/webp", large))) assertArrayEquals(large, encoded.bytes());
        byte[] tiny = new byte[]{1, 2, 3}; assertArrayEquals(tiny, ChatImageEncoder.compact("image/png", tiny).bytes());
        byte[] invalid = new byte[ChatImageEncoder.MIN_PNG_BYTES]; assertArrayEquals(invalid, ChatImageEncoder.compact("image/png", invalid).bytes());
        for (String type : java.util.List.of("acTL", "eXIf", "iCCP", "zTXt", "iTXt")) {
            byte[] marked = addChunk(large, type);
            assertArrayEquals(marked, ChatImageEncoder.compact("image/png", marked).bytes());
        }
        byte[] huge = large.clone(); ByteBuffer.wrap(huge, 16, 8).putInt(50_000).putInt(50_000);
        var crc = new CRC32(); crc.update(huge, 12, 17); ByteBuffer.wrap(huge, 29, 4).putInt((int) crc.getValue());
        assertArrayEquals(huge, ChatImageEncoder.compact("image/png", huge).bytes());
    }

    static byte[] fixturePng(boolean transparent) throws Exception {
        var image = new BufferedImage(1024, 768, transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var random = new Random(825901);
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            int r = Math.min(255, x * 180 / image.getWidth() + random.nextInt(48));
            int g = Math.min(255, y * 180 / image.getHeight() + random.nextInt(48));
            int b = 60 + random.nextInt(64);
            image.setRGB(x, y, 0xff000000 | r << 16 | g << 8 | b);
        }
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE); graphics.fillRect(20, 20, 500, 90);
            graphics.setColor(Color.BLACK); graphics.setFont(new Font("Dialog", Font.PLAIN, 14));
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
            graphics.drawString("Small text 1234 / ABC xyz", 30, 55);
        } finally { graphics.dispose(); }
        if (transparent) image.setRGB(0, 0, (image.getRGB(0, 0) & 0xffffff) | 0x7f000000);
        var bytes = new ByteArrayOutputStream(); ImageIO.write(image, "png", bytes); image.flush(); return bytes.toByteArray();
    }

    private static byte[] addChunk(byte[] source, String type) throws Exception {
        var extra = new ByteArrayOutputStream(); var payload = new byte[8]; var name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        extra.write(ByteBuffer.allocate(4).putInt(payload.length).array()); extra.write(name); extra.write(payload);
        var crc = new CRC32(); crc.update(name); crc.update(payload); extra.write(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
        var result = new ByteArrayOutputStream(); result.write(source, 0, 33); result.write(extra.toByteArray()); result.write(source, 33, source.length - 33);
        return result.toByteArray();
    }

    private static String hash(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
}
