package com.vimix.workbench.service.media;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import javax.imageio.*;
import javax.imageio.stream.ImageOutputStream;

/** 大型不透明PNG参考图仅转换传输编码；原图、像素尺寸及完整构图均保留。 */
final class MediaUploadImage {
    static Path compact(Path source)throws IOException {
        return compact(source,1024*1024);
    }
    static Path compact(Path source,long threshold)throws IOException {
        if(!source.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".png") || Files.size(source)<=threshold) return source;
        BufferedImage image=ImageIO.read(source.toFile());
        if(image==null || image.getColorModel().hasAlpha() && image.getTransparency()!=java.awt.Transparency.OPAQUE) return source;
        Path target=Files.createTempFile("vimix-reference-", ".jpg");var writers=ImageIO.getImageWritersByFormatName("jpeg");
        if(!writers.hasNext()){Files.deleteIfExists(target);return source;}
        var writer=writers.next();
        try(ImageOutputStream output=ImageIO.createImageOutputStream(target.toFile())) {
            var options=writer.getDefaultWriteParam();options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);options.setCompressionQuality(.85f);
            writer.setOutput(output);writer.write(null,new IIOImage(image,null,null),options);
        } catch(IOException|RuntimeException failure){Files.deleteIfExists(target);throw failure;}
        finally{writer.dispose();image.flush();}
        if(Files.size(target)>=Files.size(source)){Files.deleteIfExists(target);return source;}return target;
    }
}
