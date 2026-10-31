package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.UnitImage;
import java.awt.AlphaComposite;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** In-memory model transport copy. Originals, asset IDs, dimensions and transparent pixels are never changed. */
final class ChatImageEncoder {
    static final int MIN_PNG_BYTES = 256 * 1024;
    static final long MAX_PIXELS = 20_000_000;
    static final int MAX_DIMENSION = 8192;
    private static final byte[] PNG = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    private ChatImageEncoder() { }

    static UnitImage image(String name, String mimeType, byte[] original) {
        Encoded encoded = compact(mimeType, original);
        return new UnitImage(name, encoded.mimeType(), Base64.getEncoder().encodeToString(encoded.bytes()));
    }

    record Encoded(String mimeType, byte[] bytes) { }

    static Encoded compact(String mimeType, byte[] original) {
        var unchanged = new Encoded(mimeType, original);
        if (!"image/png".equalsIgnoreCase(mimeType) || original.length < MIN_PNG_BYTES || !png(original)
                || sensitiveMetadata(original)) return unchanged;
        BufferedImage source = null, rgb = null;
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(original))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return unchanged;
            var reader = readers.next();
            try {
                reader.setInput(input, true, false);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION
                        || (long) width * height > MAX_PIXELS) return unchanged;
                source = reader.read(0);
            } finally { reader.dispose(); }
            if (source == null || translucent(source)) return unchanged;
            var writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) return unchanged;
            var writer = writers.next();
            var bytes = new ByteArrayOutputStream();
            try (var output = new MemoryCacheImageOutputStream(bytes)) {
                // JPEG has no alpha channel. We reach this branch only after verifying every alpha=255.
                rgb = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_3BYTE_BGR);
                var graphics = rgb.createGraphics();
                try { graphics.setComposite(AlphaComposite.Src); graphics.drawImage(source, 0, 0, null); }
                finally { graphics.dispose(); }
                var options = writer.getDefaultWriteParam();
                options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); options.setCompressionQuality(.95f);
                var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(rgb), options);
                var tree = (IIOMetadataNode) metadata.getAsTree("javax_imageio_jpeg_image_1.0");
                var components = tree.getElementsByTagName("componentSpec");
                for (int i = 0; i < components.getLength(); i++) {
                    var component = (IIOMetadataNode) components.item(i);
                    component.setAttribute("HsamplingFactor", "1"); component.setAttribute("VsamplingFactor", "1");
                }
                metadata.setFromTree("javax_imageio_jpeg_image_1.0", tree);
                writer.setOutput(output); writer.write(null, new IIOImage(rgb, null, metadata), options); output.flush();
            } finally { writer.dispose(); }
            byte[] jpeg = bytes.toByteArray();
            // Avoid introducing a lossy copy for a negligible or negative payload benefit.
            return jpeg.length * 100L <= original.length * 85L ? new Encoded("image/jpeg", jpeg) : unchanged;
        } catch (IOException | RuntimeException unsupported) {
            // Encoding is an optional transport optimization; required images retain their existing bytes on failure.
            return unchanged;
        } finally {
            if (rgb != null) rgb.flush(); if (source != null) source.flush();
        }
    }

    private static boolean translucent(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) return false;
        int[] row = new int[image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            image.getRGB(0, y, row.length, 1, row, 0, row.length);
            for (int value : row) if ((value >>> 24) != 255) return true;
        }
        return false;
    }

    private static boolean png(byte[] bytes) {
        if (bytes.length < PNG.length) return false;
        for (int i = 0; i < PNG.length; i++) if (bytes[i] != PNG[i]) return false;
        return true;
    }

    /** Keep APNG animation and PNG EXIF/orientation untouched rather than flattening a first frame. */
    private static boolean sensitiveMetadata(byte[] bytes) {
        int offset = PNG.length;
        while (offset <= bytes.length - 12) {
            long length = ((bytes[offset] & 255L) << 24) | ((bytes[offset + 1] & 255L) << 16)
                    | ((bytes[offset + 2] & 255L) << 8) | (bytes[offset + 3] & 255L);
            if (length > bytes.length - offset - 12L) return true;
            int type = (bytes[offset + 4] << 24) | ((bytes[offset + 5] & 255) << 16)
                    | ((bytes[offset + 6] & 255) << 8) | (bytes[offset + 7] & 255);
            if (type == 0x6163544c || type == 0x65584966 || type == 0x69434350 || type == 0x7a545874
                    || type == 0x69545874) return true; // acTL / eXIf / compressed ICC or text metadata
            offset += (int) length + 12;
        }
        return false;
    }
}
