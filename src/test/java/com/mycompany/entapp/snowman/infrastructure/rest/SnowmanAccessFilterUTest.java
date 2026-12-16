package com.mycompany.entapp.snowman.infrastructure.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.googleapis.auth.oauth2.GooglePublicKeysManager;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.UserResource;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.Scanner;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class SnowmanAccessFilterUTest {

    private static final String CANARY = "synthetic-private-canary";

    @Test
    public void verifierAcceptsOnlyTokensSignedByTrustedKeysForTheConfiguredAudienceAndIssuer() throws Exception {
        String alias = "snowman-test";
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair trusted = rsa.generateKeyPair();
        Instant now = Instant.now();
        X500Name name = new X500Name("CN=Snowman Test");
        byte[] certificate = new JcaX509v3CertificateBuilder(name, BigInteger.ONE,
            Date.from(now.minusSeconds(60)), Date.from(now.plusSeconds(300)), name, trusted.getPublic())
            .build(new JcaContentSignerBuilder("SHA256withRSA").build(trusted.getPrivate()))
            .getEncoded();
        String pem = "-----BEGIN CERTIFICATE-----\n"
            + Base64.getMimeEncoder().encodeToString(certificate)
            + "\n-----END CERTIFICATE-----";
        GsonFactory json = GsonFactory.getDefaultInstance();
        MockLowLevelHttpResponse certificates = new MockLowLevelHttpResponse()
            .setContentType("application/json").addHeader("Cache-Control", "max-age=3600")
            .setContent(json.toString(Collections.singletonMap(alias, pem)));
        GooglePublicKeysManager publicKeys = new GooglePublicKeysManager(
            new MockHttpTransport.Builder().setLowLevelHttpResponse(certificates).build(), json);

        String audience = "https://app.invalid";
        String issuer = "https://accounts.google.com";
        SnowmanAccessFilter.TokenVerifier verifier = SnowmanAccessFilter.googleVerifier(audience, publicKeys);

        assertEquals("1001", verifier.verify(signToken(trusted.getPrivate(), audience, issuer)));
        assertNull(verifier.verify(signToken(trusted.getPrivate(), "https://wrong.invalid", issuer)));
        assertNull(verifier.verify(signToken(trusted.getPrivate(), audience, "https://wrong.invalid")));
        assertNull(verifier.verify(signToken(rsa.generateKeyPair().getPrivate(), audience, issuer)));
    }

    @Test
    public void verifierRejectsUnsignedAndWrongAudienceTokensBeforeFetchingKeys() throws Exception {
        SnowmanAccessFilter.TokenVerifier verifier = SnowmanAccessFilter.googleVerifier("https://app.invalid");
        String payload = encode("{\"aud\":\"https://app.invalid\",\"sub\":\"1001\",\"iat\":1,\"exp\":2}");
        assertNull(verifier.verify(encode("{\"alg\":\"none\"}") + "." + payload + ".eA"));
        assertNull(verifier.verify(encode("{\"alg\":\"RS256\"}") + "." +
            encode("{\"aud\":\"https://wrong.invalid\",\"sub\":\"1001\",\"iat\":1,\"exp\":2}") + ".eA"));
        assertNull(verifier.verify("invalid"));
    }

    @Test
    public void rejectsExcessiveJsonNestingInEitherJwtSegment() throws Exception {
        SnowmanAccessFilter.TokenVerifier verifier = SnowmanAccessFilter.googleVerifier("https://app.invalid");
        String openings = String.join("", Collections.nCopies(32, "["));
        String closings = String.join("", Collections.nCopies(32, "]"));
        String tooDeep = encode("{\"nested\":" + openings + "0" + closings + "}");
        assertFalse(SnowmanAccessFilter.hasBoundedJsonNesting(tooDeep));
        assertTrue(SnowmanAccessFilter.hasBoundedJsonNesting(
            encode("{\"quoted\":\"" + openings + "\\\"{\"}")));
        String header = encode("{\"alg\":\"RS256\"}");
        String payload = encode("{\"aud\":\"https://app.invalid\",\"sub\":\"1001\",\"iat\":1,\"exp\":2}");
        assertNull(verifier.verify(tooDeep + "." + payload + ".eA"));
        assertNull(verifier.verify(header + "." + tooDeep + ".eA"));
    }

    @ParameterizedTest
    @CsvSource({
        "GET, /actuator/health, , 200",
        "GET, /actuator/health/liveness, , 200",
        "GET, /actuator/health/readiness, , 200",
        "POST, /actuator/health, , 404",
        "HEAD, /actuator/health, , 404",
        "OPTIONS, /actuator/health/readiness, , 404",
        "TRACE, /actuator/env, , 404",
        "GET, /actuator/health/liveness/, , 404",
        "GET, /actuator/health/snowmanDatabase, , 404",
        "GET, /actuator/env, , 404",
        "GET, /%61ctuator/health, /actuator/health, 404",
        "GET, /actuator;param/health, /actuator/health, 404",
        "GET, /v3/api-docs, , 403",
        "GET, /v3/api-docs.yaml, , 403"
    })
    void restrictsActuatorToExactGetProbesForOperators(String method, String path, String servletPath, int status)
        throws Exception {
        var verifier = mock(SnowmanAccessFilter.TokenVerifier.class);
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var chain = mock(FilterChain.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getRequestURI()).thenReturn(path);
        when(request.getServletPath()).thenReturn(servletPath);
        when(request.getHeaders("Authorization"))
            .thenReturn(Collections.enumeration(Collections.singleton("Bearer operator.test.token")));
        when(verifier.verify("operator.test.token")).thenReturn("1001");

        new SnowmanAccessFilter(verifier, Collections.singleton("1001"), Collections.emptySet())
            .doFilter(request, response, chain);

        if (status == 404) {
            verifyNoInteractions(verifier);
        } else {
            verify(verifier).verify("operator.test.token");
        }
        if (status == 200) {
            verify(chain).doFilter(request, response);
        } else {
            verify(response).sendError(status);
            verifyNoInteractions(chain);
        }
    }

    @Test
    public void protectsRoutesAndAuditsWithoutLeakingRequestOrExceptionData() throws Exception {
        Logger logger = Logger.getLogger(SnowmanAccessFilter.class.getName());
        StringBuilder audit = new StringBuilder();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) {
                assertNull(record.getThrown());
                audit.append(record.getMessage()).append('\n');
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(capture);
        Server server = new Server(0);
        try {
            ServletContextHandler app = new ServletContextHandler();
            app.setContextPath("/");
            app.setErrorHandler(new SnowmanErrorHandler());
            app.addFilter(new FilterHolder(new SnowmanAccessFilter(token -> {
                switch (token) {
                    case "operator.test.token": return "1001";
                    case "admin.test.token": return "1002";
                    case "unknown.test.token": return "1003";
                    case "unavailable.test.token": throw new IOException(CANARY);
                    default: return null;
                }
            }, Collections.singleton("1001"), Collections.singleton("1002"))), "/*",
                EnumSet.of(DispatcherType.REQUEST));
            app.addServlet(new ServletHolder(new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    if (request.getRequestURI().equals("/user/1")) {
                        UserResource user = new UserResource();
                        user.setUserId(1);
                        user.setUsername("demo");
                        user.setPassword(CANARY);
                        user.setEmail(CANARY);
                        new ObjectMapper().writeValue(response.getWriter(), user);
                    } else if (request.getRequestURI().equals("/user/error")) {
                        throw new IllegalStateException(CANARY);
                    } else if (!request.getRequestURI().equals("/health")) {
                        response.sendError(400, CANARY);
                    }
                }
            }), "/*");
            server.setHandler(app);
            server.start();
            int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
            assertResponse(port, "/health", null, 401);
            assertResponse(port, "/health", "unavailable.test.token", 503);
            assertResponse(port, "/health", "unknown.test.token", 403);
            assertResponse(port, "/health", "operator.test.token", 200);
            assertResponse(port, "/user/1", "operator.test.token", 403);
            assertResponse(port, "/cache/example/clear", "operator.test.token", 403);
            assertResponse(port, "/project/1/delete", "operator.test.token", 403);
            assertResponse(port, "/user/1", "admin.test.token", 200);
            assertResponse(port, "/user/error", "admin.test.token", 500);
            assertResponse(port, "/not-a-route/" + CANARY, "admin.test.token", 400);
            assertResponse(port, "/not-a-route/" + CANARY, "admin.test.token", 400,
                "application/json", "{\"status\":400,\"message\":\"Request failed\"}");
            assertResponse(port, "/not-a-route/" + CANARY, "admin.test.token", 400,
                "text/plain", "Request failed (HTTP 400).");
        } finally {
            server.stop();
            logger.removeHandler(capture);
        }
        String logs = audit.toString();
        assertTrue(logs.contains("action=user_admin subject=1001 outcome=denied status=403"));
        assertTrue(logs.contains("action=user_admin subject=1002 outcome=completed status=200"));
        assertTrue(logs.contains("action=user_admin subject=1002 outcome=failed status=500"));
        assertFalse(logs.contains(CANARY));
        assertFalse(logs.contains(".test.token"));
    }

    private static void assertResponse(int port, String path, String token, int status) throws Exception {
        assertResponse(port, path, token, status, null, null);
    }

    private static void assertResponse(int port, String path, String token, int status, String accept,
                                       String expectedBody) throws Exception {
        HttpURLConnection request = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        request.setConnectTimeout(5000);
        request.setReadTimeout(5000);
        if (accept != null) {
            request.setRequestProperty("Accept", accept);
        }
        if (token != null) {
            request.setRequestProperty("Authorization", "Bearer " + token);
        }
        try {
            assertEquals(status, request.getResponseCode());
            assertTrue(request.getHeaderField("Cache-Control").contains("no-store"));
            try (Scanner stream = new Scanner(status >= 400 ? request.getErrorStream() : request.getInputStream(), "UTF-8")) {
                String body = stream.useDelimiter("\\A").hasNext() ? stream.next() : "";
                assertFalse(body.contains(CANARY));
                if (expectedBody != null) {
                    assertTrue(request.getContentType().startsWith(accept));
                    assertEquals(expectedBody, body);
                }
                if (status == 200 && "/user/1".equals(path)) {
                    assertEquals(new ObjectMapper().readTree("{\"username\":\"demo\",\"userId\":1}"),
                        new ObjectMapper().readTree(body));
                }
            }
        } finally {
            request.disconnect();
        }
    }

    private static String signToken(PrivateKey key, String audience, String issuer) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String payload = "{\"iss\":\"" + issuer + "\",\"aud\":\"" + audience + "\",\"sub\":\"1001\",\"iat\":"
            + now + ",\"exp\":" + (now + 300) + "}";
        String input = encode("{\"alg\":\"RS256\"}") + "." + encode(payload);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    private static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
