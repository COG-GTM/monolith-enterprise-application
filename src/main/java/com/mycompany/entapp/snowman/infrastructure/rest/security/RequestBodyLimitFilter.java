package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.UserRestEndpoint;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.WebUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class RequestBodyLimitFilter extends OncePerRequestFilter {

    private static final String MAX_BYTES_ENV = "REQUEST_BODY_MAX_BYTES";
    private static final int DEFAULT_MAX_BYTES = 64 * 1024;
    private final int maxBytes;

    public RequestBodyLimitFilter() {
        this(configuredMaxBytes());
    }

    public RequestBodyLimitFilter(int maxBytes) {
        if (maxBytes <= 0 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException(MAX_BYTES_ENV + " must be between 1 and " + (Integer.MAX_VALUE - 1));
        }
        this.maxBytes = maxBytes;
    }

    private static int configuredMaxBytes() {
        String value = System.getenv(MAX_BYTES_ENV);
        try {
            return value == null ? DEFAULT_MAX_BYTES : Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException(MAX_BYTES_ENV + " must be an integer");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var mediaType = parseContentType(request.getContentType());
        boolean json = mediaType != null && "application".equalsIgnoreCase(mediaType.getType())
            && ("json".equalsIgnoreCase(mediaType.getSubtype())
                || mediaType.getSubtype().toLowerCase(Locale.ROOT).endsWith("+json"));
        if (json || MediaType.APPLICATION_FORM_URLENCODED.includes(mediaType)) {
            request = new LimitedRequest(request, maxBytes, json);
        }
        chain.doFilter(request, response);
    }

    private static MediaType parseContentType(String contentType) {
        try {
            return contentType == null ? null : MediaType.parseMediaType(contentType);
        } catch (InvalidMediaTypeException ignored) {
            return null;
        }
    }

    public static class Enforce implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
                throws IOException {
            var limited = WebUtils.getNativeRequest(request, LimitedRequest.class);
            if (limited != null && (limited.json || ("POST".equals(request.getMethod())
                    && handler instanceof HandlerMethod method
                    && UserRestEndpoint.class.isAssignableFrom(method.getBeanType())))) {
                limited.validateBody();
            }
            return true;
        }
    }

    private static final class LimitedRequest extends HttpServletRequestWrapper {
        private final int maxBytes;
        private final boolean json;
        private ServletInputStream buffered;
        private BufferedReader reader;

        private LimitedRequest(HttpServletRequest request, int maxBytes, boolean json) {
            super(request);
            this.maxBytes = maxBytes;
            this.json = json;
        }

        private void validateBody() throws IOException {
            if (buffered != null) {
                return;
            }
            if (getContentLengthLong() > maxBytes) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            }
            byte[] bytes = super.getInputStream().readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            }
            var body = new ByteArrayInputStream(bytes);
            buffered = new ServletInputStream() {
                @Override
                public int read() {
                    return body.read();
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    return body.read(target, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return body.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException("Async body reads are not supported");
                }
            };
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            return buffered == null ? super.getInputStream() : buffered;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (buffered == null) {
                return super.getReader();
            }
            if (reader == null) {
                String encoding = getCharacterEncoding();
                reader = new BufferedReader(encoding == null
                    ? new InputStreamReader(buffered, StandardCharsets.ISO_8859_1)
                    : new InputStreamReader(buffered, encoding));
            }
            return reader;
        }
    }
}
