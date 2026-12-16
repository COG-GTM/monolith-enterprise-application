package com.mycompany.entapp.snowman.infrastructure.rest;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.googleapis.auth.oauth2.GooglePublicKeysManager;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonParser;
import com.google.api.client.json.JsonToken;
import com.google.api.client.json.gson.GsonFactory;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

public final class SnowmanAccessFilter implements Filter {

    private static final Logger LOGGER = Logger.getLogger(SnowmanAccessFilter.class.getName());
    private static final String SUBJECT_PATTERN = "[0-9]{1,32}";
    private static final int MAX_AUTH_HEADER_LENGTH = 8192;
    private static final int MAX_TOKEN_JSON_DEPTH = 32;

    private TokenVerifier verifier;
    private Set<String> operators;
    private Set<String> administrators;

    public SnowmanAccessFilter() {
    }

    SnowmanAccessFilter(TokenVerifier verifier, Set<String> operators, Set<String> administrators) {
        this.verifier = verifier;
        this.operators = operators;
        this.administrators = administrators;
    }

    @Override
    public void init(FilterConfig config) throws ServletException {
        if (verifier != null) {
            return;
        }
        operators = subjects(System.getenv("SNOWMAN_OPERATOR_SUBJECTS"));
        administrators = subjects(System.getenv("SNOWMAN_ADMIN_SUBJECTS"));
        if (!Collections.disjoint(operators, administrators)) {
            throw new ServletException("Snowman access roles must have distinct subjects");
        }
        String audience = System.getenv("SNOWMAN_TOKEN_AUDIENCE");
        if (audience == null || audience.trim().isEmpty()) {
            LOGGER.warning("event=snowman_auth_config outcome=missing_audience");
            verifier = token -> null;
        } else {
            verifier = googleVerifier(audience);
        }
    }

    private static Set<String> subjects(String value) throws ServletException {
        if (value == null || value.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new HashSet<>();
        for (String subject : value.split(",", -1)) {
            if (!subject.matches(SUBJECT_PATTERN)) {
                throw new ServletException("Invalid Snowman access role configuration");
            }
            result.add(subject);
        }
        return result;
    }

    static TokenVerifier googleVerifier(String audience) {
        return googleVerifier(audience, new GooglePublicKeysManager(new NetHttpTransport(),
            GsonFactory.getDefaultInstance()));
    }

    static TokenVerifier googleVerifier(String audience, GooglePublicKeysManager publicKeys) {
        GsonFactory json = GsonFactory.getDefaultInstance();
        GoogleIdTokenVerifier google = new GoogleIdTokenVerifier.Builder(publicKeys)
            .setIssuers(Arrays.asList("https://accounts.google.com", "accounts.google.com"))
            .setAudience(Collections.singletonList(audience))
            .setAcceptableTimeSkewSeconds(30)
            .build();
        return bearer -> {
            GoogleIdToken token;
            try {
                if (bearer.length() > MAX_AUTH_HEADER_LENGTH) {
                    return null;
                }
                String[] segments = bearer.split("\\.", 4);
                if (segments.length != 3 || !hasBoundedJsonNesting(segments[0])
                    || !hasBoundedJsonNesting(segments[1])) {
                    return null;
                }
                token = GoogleIdToken.parse(json, bearer);
            } catch (IOException | IllegalArgumentException | IllegalStateException | StackOverflowError ex) {
                return null;
            }
            GoogleIdToken.Payload payload = token.getPayload();
            if (!"RS256".equals(token.getHeader().getAlgorithm()) || !audience.equals(payload.getAudience())
                || payload.getIssuedAtTimeSeconds() == null || payload.getExpirationTimeSeconds() == null
                || payload.getSubject() == null || !payload.getSubject().matches(SUBJECT_PATTERN)) {
                return null;
            }
            return google.verify(token) ? payload.getSubject() : null;
        };
    }

    static boolean hasBoundedJsonNesting(String segment) throws IOException {
        int depth = 1;
        byte[] bytes = Base64.getUrlDecoder().decode(segment);
        try (JsonParser parser = GsonFactory.getDefaultInstance().createJsonParser(new ByteArrayInputStream(bytes))) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return false;
            }
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                    if (++depth > MAX_TOKEN_JSON_DEPTH) {
                        return false;
                    }
                } else if ((token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) && --depth == 0) {
                    return parser.nextToken() == null;
                }
            }
            return false;
        }
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException {
        HttpServletRequest http = (HttpServletRequest) request;
        HttpServletResponse reply = (HttpServletResponse) response;
        reply.setHeader("Cache-Control", "no-store");
        reply.setHeader("X-Content-Type-Options", "nosniff");

        String path = http.getRequestURI();
        String method = http.getMethod();
        boolean actuatorProbe = isActuatorProbe(method, path);
        if (!actuatorProbe && (isActuatorPath(path) || isActuatorPath(http.getServletPath()))) {
            reply.sendError(404);
            return;
        }

        String action = actuatorProbe ? "read_status" : action(method, path);
        boolean privileged = !"read_status".equals(action);
        String subject = null;
        String outcome = "denied";
        try {
            String token = bearer(http);
            if (token != null) {
                subject = verifier.verify(token);
            }
            if (subject == null) {
                reply.setHeader("WWW-Authenticate", "Bearer");
                reply.sendError(401);
            } else if (!administrators.contains(subject) && (privileged || !operators.contains(subject))) {
                reply.sendError(403);
            } else {
                try {
                    chain.doFilter(request, response);
                    outcome = reply.getStatus() < 400 ? "completed" : "failed";
                } catch (ServletException | RuntimeException | IOException ex) {
                    outcome = "failed";
                    LOGGER.warning("event=snowman_request outcome=failed action=" + action);
                    if (!reply.isCommitted()) {
                        reply.resetBuffer();
                        reply.sendError(500);
                    }
                }
            }
        } catch (GeneralSecurityException | IOException ex) {
            outcome = "unavailable";
            LOGGER.warning("event=snowman_auth outcome=unavailable");
            if (!reply.isCommitted()) {
                reply.sendError(503);
            }
        } finally {
            if (privileged || !"completed".equals(outcome)) {
                LOGGER.info("event=snowman_access action=" + action + " subject="
                    + (subject == null ? "unverified" : subject) + " outcome=" + outcome
                    + " status=" + reply.getStatus());
            }
        }
    }

    private static String bearer(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders("Authorization");
        if (!headers.hasMoreElements()) {
            return null;
        }
        String header = headers.nextElement();
        if (headers.hasMoreElements() || header.length() > MAX_AUTH_HEADER_LENGTH
            || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = header.substring(7);
        return token.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+") ? token : null;
    }

    private static boolean isActuatorProbe(String method, String path) {
        return "GET".equals(method) && ("/actuator/health".equals(path) || "/actuator/health/liveness".equals(path)
            || "/actuator/health/readiness".equals(path));
    }

    private static boolean isActuatorPath(String path) {
        return path != null && ("/actuator".equals(path) || path.startsWith("/actuator/")
            || path.startsWith("/actuator;"));
    }

    private static String action(String method, String path) {
        if ("GET".equals(method) && ("/health".equals(path) || "/app/info".equals(path))) {
            return "read_status";
        }
        if ("/v3/api-docs".equals(path) || "/v3/api-docs.yaml".equals(path)) {
            return "read_api_docs";
        }
        if (path.startsWith("/user/") || "/user".equals(path)) {
            return "user_admin";
        }
        if (path.startsWith("/cache/") || "/cache".equals(path)) {
            return "cache_admin";
        }
        return "application_admin";
    }

    @Override
    public void destroy() {
    }

    interface TokenVerifier {
        String verify(String token) throws IOException, GeneralSecurityException;
    }
}
