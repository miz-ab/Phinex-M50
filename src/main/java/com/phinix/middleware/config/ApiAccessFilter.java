package com.phinix.middleware.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Loopback by default. Require an API key whenever the listener is exposed to the network. */
@Component
public class ApiAccessFilter extends OncePerRequestFilter {
    private static final int MAX_BODY = 1_048_576;
    private final byte[] key;
    public ApiAccessFilter(MiddlewareProperties properties, Environment environment) {
        String configured = properties.apiKey() == null ? "" : properties.apiKey();
        key = configured.getBytes(StandardCharsets.UTF_8);
        String bind = environment.getProperty("server.address", "127.0.0.1");
        if (key.length == 0 && !bind.equals("127.0.0.1") && !bind.equals("::1") && !bind.equals("localhost"))
            throw new IllegalArgumentException("MIDDLEWARE_API_KEY is required when HTTP_BIND_ADDRESS exposes the API to the network");
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        if (key.length > 0) {
            String supplied = request.getHeader("X-API-Key");
            if (supplied == null || !MessageDigest.isEqual(key, supplied.getBytes(StandardCharsets.UTF_8))) {
                response.sendError(401); return;
            }
        }
        if (request.getMethod().equals("POST") || request.getMethod().equals("PUT") || request.getMethod().equals("PATCH")) {
            if (request.getContentLengthLong() > MAX_BODY) { response.sendError(413); return; }
            byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) { response.sendError(413); return; }
            HttpServletRequest wrapped = new HttpServletRequestWrapper(request) {
                @Override public ServletInputStream getInputStream() {
                    var input = new ByteArrayInputStream(body);
                    return new ServletInputStream() {
                        public int read() { return input.read(); }
                        public boolean isFinished() { return input.available() == 0; }
                        public boolean isReady() { return true; }
                        public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous API"); }
                    };
                }
                @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8)); }
            };
            chain.doFilter(wrapped, response);
        } else chain.doFilter(request, response);
    }
}
