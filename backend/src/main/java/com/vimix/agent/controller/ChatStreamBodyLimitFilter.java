package com.vimix.agent.controller;

import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 只限制临时预览回调的 JSON 请求，包含未知 Content-Length 的分块上传。 */
@Component
public class ChatStreamBodyLimitFilter extends OncePerRequestFilter {
    private static final int MAX_BYTES = 2_000_000;
    private static final Pattern PATH = Pattern.compile("/internal/agent/units/[^/]+/chat-stream");
    private final JsonMapper json;

    public ChatStreamBodyLimitFilter(JsonMapper json) { this.json = json; }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !PATH.matcher(request.getRequestURI()).matches();
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getContentLengthLong() > MAX_BYTES) {
            response.setStatus(400); response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
            response.getOutputStream().write(json.writeValueAsBytes(ApiResponse.error(ErrorCode.BAD_REQUEST,
                    "聊天预览请求超过允许大小", null)));
            return;
        }
        var limited = new LimitedInput(request.getInputStream());
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() { return limited; }
            @Override public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(limited, StandardCharsets.UTF_8));
            }
        }, response);
    }

    private static final class LimitedInput extends ServletInputStream {
        private final ServletInputStream source;
        private int bytes;

        LimitedInput(ServletInputStream source) { this.source = source; }
        @Override public int read() throws IOException {
            int value = source.read();
            if (value >= 0) checked(1);
            return value;
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (bytes > MAX_BYTES) throw new IOException("聊天预览请求超过允许大小");
            int count = source.read(buffer, offset, Math.min(length, MAX_BYTES - bytes + 1));
            if (count > 0) checked(count);
            return count;
        }
        private void checked(int count) throws IOException {
            bytes += count;
            if (bytes > MAX_BYTES) throw new IOException("聊天预览请求超过允许大小");
        }
        @Override public boolean isFinished() { return source.isFinished(); }
        @Override public boolean isReady() { return source.isReady(); }
        @Override public void setReadListener(ReadListener listener) { source.setReadListener(listener); }
    }
}
