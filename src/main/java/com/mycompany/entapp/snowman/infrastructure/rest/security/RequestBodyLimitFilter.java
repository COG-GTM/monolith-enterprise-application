package com.mycompany.entapp.snowman.infrastructure.rest.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.servlet.ServletApiRequest;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.FormFields;
import org.eclipse.jetty.server.Request;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;
import org.springframework.web.util.WebUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class RequestBodyLimitFilter extends OncePerRequestFilter {

    private static final String MAX_BYTES_ENV = "REQUEST_BODY_MAX_BYTES";
    private static final String READ_TIMEOUT_ENV = "REQUEST_BODY_READ_TIMEOUT_MS";
    private static final int DEFAULT_MAX_BYTES = 64 * 1024;
    private static final int DEFAULT_READ_TIMEOUT_MS = 10_000;
    private final int maxBytes;
    private final int readTimeoutMs;

    public RequestBodyLimitFilter() {
        this(configuredMaxBytes(), configuredInt(READ_TIMEOUT_ENV, DEFAULT_READ_TIMEOUT_MS));
    }

    public static int configuredMaxBytes() {
        return configuredInt(MAX_BYTES_ENV, DEFAULT_MAX_BYTES);
    }

    public RequestBodyLimitFilter(int maxBytes) {
        this(maxBytes, DEFAULT_READ_TIMEOUT_MS);
    }

    public RequestBodyLimitFilter(int maxBytes, int readTimeoutMs) {
        if (maxBytes <= 0 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException(MAX_BYTES_ENV + " must be between 1 and " + (Integer.MAX_VALUE - 1));
        }
        this.maxBytes = maxBytes;
        if (readTimeoutMs <= 0) {
            throw new IllegalArgumentException(READ_TIMEOUT_ENV + " must be positive");
        }
        this.readTimeoutMs = readTimeoutMs;
    }

    private static int configuredInt(String name, int defaultValue) {
        String value = System.getenv(name);
        try {
            return value == null ? defaultValue : Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (request.getContentLengthLong() == 0 || "/health".equals(path) || "/health/".equals(path)) {
            chain.doFilter(request, response);
            return;
        }
        chain.doFilter(new LimitedRequest(request, maxBytes, readTimeoutMs), response);
    }

    private static MediaType parseContentType(String contentType) {
        try {
            return contentType == null ? null : MediaType.parseMediaType(contentType);
        } catch (InvalidMediaTypeException ignored) {
            return null;
        }
    }

    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface ConsumesForm {
    }

    public static class RejectUnexpectedBody implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            var limited = WebUtils.getNativeRequest(request, LimitedRequest.class);
            if (limited != null && !consumesBody(handler) && declaresBody(limited)) {
                closeConnection(request, response);
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                return false;
            }
            return true;
        }
    }

    public static class Enforce implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
                throws IOException {
            var limited = WebUtils.getNativeRequest(request, LimitedRequest.class);
            return limited == null || !consumesBody(handler) || enforce(limited, response);
        }
    }

    private static boolean consumesBody(Object handler) {
        if (handler instanceof HandlerMethod method) {
            if (method.hasMethodAnnotation(ConsumesForm.class)) {
                return true;
            }
            for (var parameter : method.getMethodParameters()) {
                if (parameter.hasParameterAnnotation(RequestBody.class)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean declaresBody(HttpServletRequest request) {
        if (request.getContentLengthLong() > 0) {
            return true;
        }
        var encodings = request.getHeaders("Transfer-Encoding");
        while (encodings.hasMoreElements()) {
            for (String coding : encodings.nextElement().split(",")) {
                if ("chunked".equalsIgnoreCase(coding.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void closeConnection(HttpServletRequest request, HttpServletResponse response) {
        if (request.getProtocol().startsWith("HTTP/1.")) {
            response.setHeader("Connection", "close");
        }
    }

    private static boolean enforce(LimitedRequest request, HttpServletResponse response) throws IOException {
        try {
            request.validateBody();
            return true;
        } catch (TimeoutException expired) {
            closeConnection(request, response);
            response.setStatus(HttpServletResponse.SC_REQUEST_TIMEOUT);
        } catch (ResponseStatusException rejected) {
            response.setStatus(rejected.getStatusCode().value());
        }
        return false;
    }

    private static final class LimitedRequest extends HttpServletRequestWrapper {
        private final int maxBytes;
        private final int readTimeoutMs;
        private ServletInputStream buffered;
        private BufferedReader reader;

        private LimitedRequest(HttpServletRequest request, int maxBytes, int readTimeoutMs) {
            super(request);
            this.maxBytes = maxBytes;
            this.readTimeoutMs = readTimeoutMs;
        }

        private void validateBody() throws IOException, TimeoutException {
            if (buffered != null) {
                return;
            }
            if (getContentLengthLong() > maxBytes) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            }
            var servlet = WebUtils.getNativeRequest(this, ServletApiRequest.class);
            var jetty = servlet == null ? null : ServletContextRequest.getServletContextRequest(servlet);
            byte[] bytes = jetty == null ? super.getInputStream().readNBytes(maxBytes + 1) : readJettyBody(jetty);
            if (bytes.length > maxBytes) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            }
            if (jetty != null && bytes.length > 0) {
                cacheFormFields(jetty, bytes);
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

        private void cacheFormFields(ServletContextRequest request, byte[] bytes) {
            if (!MediaType.APPLICATION_FORM_URLENCODED.includes(parseContentType(getContentType()))
                    || !request.getConnectionMetaData().getHttpConfiguration().isFormEncodedMethod(getMethod())) {
                return;
            }
            var replay = new Request.Wrapper(request) {
                private Content.Chunk remaining = Content.Chunk.from(ByteBuffer.wrap(bytes), true);

                @Override
                public Content.Chunk read() {
                    var chunk = remaining;
                    remaining = Content.Chunk.EOF;
                    return chunk;
                }
            };
            var context = request.getServletContextHandler();
            try {
                FormFields.from(replay, context.getMaxFormKeys(), context.getMaxFormContentSize()).join();
            } catch (CompletionException invalidForm) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }

        private byte[] readJettyBody(Content.Source source) throws IOException, TimeoutException {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readTimeoutMs);
            var body = new ByteArrayOutputStream();
            var buffer = new byte[Math.min(maxBytes, 8192)];
            while (deadline - System.nanoTime() > 0) {
                var chunk = source.read();
                if (chunk == null) {
                    var available = new CountDownLatch(1);
                    source.demand(available::countDown);
                    try {
                        if (!available.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                            break;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                    continue;
                }
                try {
                    if (Content.Chunk.isFailure(chunk)) {
                        throw new IOException(chunk.getFailure());
                    }
                    if (chunk.remaining() > maxBytes - body.size()) {
                        throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
                    }
                    while (chunk.hasRemaining()) {
                        int count = chunk.get(buffer, 0, Math.min(buffer.length, chunk.remaining()));
                        body.write(buffer, 0, count);
                    }
                    if (chunk.isLast() && deadline - System.nanoTime() > 0) {
                        return body.toByteArray();
                    }
                } finally {
                    chunk.release();
                }
            }
            throw new TimeoutException();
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
