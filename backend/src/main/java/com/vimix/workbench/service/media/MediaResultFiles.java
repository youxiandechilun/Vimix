package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.workbench.service.media.MediaAdapter.Poll;
import com.vimix.workbench.service.media.MediaAdapter.Submission;
import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import tools.jackson.databind.JsonNode;

/** 供应商已返回的媒体只重试结果读取；解析、格式或本地保存失败不当作未生成。 */
final class MediaResultFiles {
    private MediaResultFiles() { }

    static Submission image(MediaHttp http, JsonNode result, Path file) {
        String taskId = MediaResponses.taskId(result);
        JsonNode first = result.path("data").path(0);
        try {
            if (!text(first, "b64_json").isBlank()) Files.write(file, Base64.getDecoder().decode(text(first, "b64_json")));
            else if (!text(first, "url").isBlank()) http.downloadImage(text(first, "url"), file);
            else throw new UnknownResultException("供应商未返回可识别图片结果，需核实原请求，不能重新提交", taskId);
            byte[] head = header(file);
            boolean png = head.length >= 8 && (head[0] & 255) == 137 && ascii(head, 1, 3).equals("PNG");
            boolean jpeg = head.length >= 3 && (head[0] & 255) == 255 && (head[1] & 255) == 216 && (head[2] & 255) == 255;
            boolean webp = head.length >= 12 && ascii(head, 0, 4).equals("RIFF") && ascii(head, 8, 4).equals("WEBP");
            if (!png && !jpeg && !webp) throw new InvalidMediaException("供应商返回的内容不是有效图片");
            return new Submission(taskId, file);
        } catch (IOException | IllegalArgumentException ex) {
            throw new UnknownResultException("图片结果未能保存或格式异常，需核实原请求，不能重新提交", taskId);
        }
    }

    static void validateVideo(Path file) throws IOException {
        byte[] head = header(file);
        if (head.length < 12 || !ascii(head, 4, 4).equals("ftyp")) {
            Files.deleteIfExists(file);
            throw new InvalidMediaException("供应商返回的内容不是有效视频");
        }
    }

    static Poll downloadFailure(IOException failure) {
        if (failure instanceof InvalidMediaException || failure instanceof MediaDownload.InvalidDownloadException
                || failure instanceof InterruptedIOException || Thread.currentThread().isInterrupted()) {
            return new Poll("UNKNOWN", null, "视频已生成，结果内容异常或读取被中断，保留原任务待核实");
        }
        if (failure instanceof MediaHttp.DownloadException http && !MediaResponses.transientStatus(http.statusCode())) {
            return new Poll("UNKNOWN", null, "视频已生成，结果下载返回 HTTP " + http.statusCode() + "，保留原任务待核实");
        }
        return new Poll("RUNNING", null, "视频结果暂未下载完成，将按原任务自动重试");
    }

    private static byte[] header(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) { return input.readNBytes(16); }
    }

    private static String ascii(byte[] bytes, int offset, int length) { return new String(bytes, offset, length, StandardCharsets.US_ASCII); }

    private static final class InvalidMediaException extends IOException {
        InvalidMediaException(String message) { super(message); }
    }
}
