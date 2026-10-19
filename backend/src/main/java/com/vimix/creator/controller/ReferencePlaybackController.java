package com.vimix.creator.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.creator.service.ReferencePlaybackService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.bind.annotation.*;

@RestController
public class ReferencePlaybackController {
    private final ReferencePlaybackService playback;
    public ReferencePlaybackController(ReferencePlaybackService playback) { this.playback=playback; }

    @PostMapping("/api/v1/references/{id}/playback")
    public ApiResponse<ReferencePlaybackService.Playback> prepare(CurrentUser user,@PathVariable long id,
            @RequestParam(defaultValue="false") boolean refresh) {
        return ApiResponse.ok(playback.prepare(user.userId(),id,refresh));
    }

    @RequestMapping(path="/api/v1/public/reference-playback/{token}",method={RequestMethod.GET,RequestMethod.HEAD})
    public void stream(@PathVariable String token,@RequestHeader(value="Range",required=false) String range,
            jakarta.servlet.http.HttpServletRequest request,HttpServletResponse response) throws IOException {
        boolean head="HEAD".equals(request.getMethod());
        try(var stream=playback.open(token,range,head)) {
            var upstream=stream.response();
            response.setStatus(upstream.statusCode());
            response.setContentType(upstream.headers().firstValue("Content-Type").orElse("video/mp4"));
            for(String header:java.util.List.of("Content-Length","Content-Range","Accept-Ranges"))
                upstream.headers().firstValue(header).ifPresent(value -> response.setHeader(header,value));
            response.setHeader("Cache-Control","private, max-age=300");
            response.setHeader("X-Content-Type-Options","nosniff");
            if(head) return;
            byte[] buffer=new byte[64*1024];
            int count;
            try {
                while((count=upstream.body().read(buffer))!=-1) {
                    response.getOutputStream().write(buffer,0,count);
                    response.flushBuffer();
                }
            } catch(IOException ex) {
                // 进度跳转、暂停和离开页面会主动关闭 Range 请求，随即关闭上游流。
                if(!response.isCommitted()) throw ex;
            }
        }
    }
}
