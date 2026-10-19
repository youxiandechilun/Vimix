package com.vimix.asset.controller;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.FrameService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 短期签名地址的文件读取；支持 Range（视频播放）。签发前已校验业务权限。 */
@RestController
public class FileController {

    private final StorageService storage;
    private final FrameService frames;

    public FileController(StorageService storage, FrameService frames) {
        this.storage = storage;
        this.frames = frames;
    }

    /** 易支付 return_url：支付后浏览器回跳的提示页（到账以服务端确认为准）。 */
    @GetMapping(value = "/api/v1/public/pay-return", produces = "text/html;charset=UTF-8")
    public String payReturn() {
        return "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><title>Vimix 支付</title>"
                + "<body style=\"font-family:system-ui;background:#f4f8f5;display:grid;place-items:center;height:100vh;margin:0\">"
                + "<div style=\"text-align:center\"><h2 style=\"color:#1f6b45\">支付已提交</h2>"
                + "<p>请回到 Vimix 客户端，到账结果以客户端显示为准。可以关闭此页面。</p></div></body></html>";
    }

    @GetMapping("/api/v1/public/frames/{id}/{ms}")
    public ResponseEntity<FileSystemResource> frame(@PathVariable long id, @PathVariable long ms, @RequestParam long exp,
            @RequestParam String sig) {
        if (!storage.verifyFrame(id, ms, exp, sig)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "访问地址已失效");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_JPEG);
        headers.setCacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePrivate());
        headers.set("X-Content-Type-Options", "nosniff");
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(frames.frame(id, ms)));
    }

    @GetMapping("/api/v1/public/files/{id}")
    public ResponseEntity<FileSystemResource> file(@PathVariable long id, @RequestParam long exp,
            @RequestParam String sig, @RequestParam(required = false) String download) {
        if (!storage.verify(id, exp, sig)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "访问地址已失效");
        }
        ObjectRow row = storage.object(id);
        if (!storage.exists(row)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "文件已不可用");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(row.mimeType()));
        // 签名地址即访问凭证且有固定过期：允许客户端私有缓存到过期为止，避免重复下载与界面闪烁
        long ttl = Math.max(0, Math.min(exp - java.time.Instant.now().getEpochSecond(), 7200));
        headers.setCacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(ttl)).cachePrivate());
        headers.set("X-Content-Type-Options", "nosniff");
        if (download != null && !download.isBlank()) {
            headers.setContentDisposition(ContentDisposition.attachment().filename(download, java.nio.charset.StandardCharsets.UTF_8).build());
        }
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(storage.path(row)));
    }
}
