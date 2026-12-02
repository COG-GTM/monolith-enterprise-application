/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.EnterpriseApplication.ServerSettings;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class EnterpriseApplicationUTest {

    private static final String RESPONSE_BODY = "snowman";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private String keyStorePassword;
    private File keyStore;
    private Server server;

    @Before
    public void setUp() throws Exception {
        keyStorePassword = UUID.randomUUID().toString();
        keyStore = generateSelfSignedKeyStore();
    }

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void testCreateServer_withoutKeystore_shouldBindPlainHttpToLoopbackOnly() {
        server = EnterpriseApplication.createServer(settings(null, null, 8090, 8443));

        Connector[] connectors = server.getConnectors();
        assertEquals(1, connectors.length);
        ServerConnector connector = (ServerConnector) connectors[0];
        assertEquals(EnterpriseApplication.LOOPBACK_HOST, connector.getHost());
        assertEquals(8090, connector.getPort());
        assertNull(connector.getConnectionFactory(SslConnectionFactory.class));
    }

    @Test
    public void testCreateServer_withKeystore_shouldRestrictToTls12AndAbove() {
        server = EnterpriseApplication.createServer(settings(keyStore.getAbsolutePath(), keyStorePassword, 8090, 8443));

        ServerConnector httpsConnector = (ServerConnector) server.getConnectors()[0];
        assertEquals(8443, httpsConnector.getPort());
        SslConnectionFactory sslConnectionFactory = httpsConnector.getConnectionFactory(SslConnectionFactory.class);
        assertNotNull(sslConnectionFactory);
        SslContextFactory sslContextFactory = sslConnectionFactory.getSslContextFactory();
        assertArrayEquals(EnterpriseApplication.TLS_PROTOCOLS, sslContextFactory.getIncludeProtocols());
        assertTrue(Arrays.asList(sslContextFactory.getExcludeProtocols()).containsAll(
                Arrays.asList("SSLv3", "TLSv1", "TLSv1.1")));

        ServerConnector httpConnector = (ServerConnector) server.getConnectors()[1];
        assertEquals(8090, httpConnector.getPort());
        assertNull(httpConnector.getConnectionFactory(SslConnectionFactory.class));
    }

    @Test
    public void testRunningServer_withKeystore_shouldServeHttpsWithHstsAndRedirectPlainHttp() throws Exception {
        int[] ports = twoFreePorts();
        int httpPort = ports[0];
        int httpsPort = ports[1];
        ServerSettings settings = settings(keyStore.getAbsolutePath(), keyStorePassword, httpPort, httpsPort);
        server = EnterpriseApplication.createServer(settings);
        server.setHandler(EnterpriseApplication.createHandler(settings, new FixedResponseHandler()));
        server.start();

        HttpURLConnection plain = (HttpURLConnection) new URL("http://localhost:" + httpPort + "/health").openConnection();
        plain.setInstanceFollowRedirects(false);
        assertEquals(HttpServletResponse.SC_FOUND, plain.getResponseCode());
        assertEquals("https://localhost:" + httpsPort + "/health", plain.getHeaderField("Location"));
        assertFalse(readBody(plain).contains(RESPONSE_BODY));

        HttpsURLConnection secure = (HttpsURLConnection) new URL("https://localhost:" + httpsPort + "/health").openConnection();
        secure.setSSLSocketFactory(trustingSslContext().getSocketFactory());
        assertEquals(HttpServletResponse.SC_OK, secure.getResponseCode());
        assertEquals(RESPONSE_BODY, readBody(secure));
        String hsts = secure.getHeaderField("Strict-Transport-Security");
        assertNotNull(hsts);
        assertTrue(hsts.contains("max-age=" + EnterpriseApplication.HSTS_MAX_AGE_SECONDS));
        assertTrue(hsts.contains("includeSubDomains"));
    }

    @Test
    public void testRunningServer_withKeystore_shouldRedirectAbsoluteHttpsUriSentOverPlainHttp() throws Exception {
        int[] ports = twoFreePorts();
        int httpPort = ports[0];
        int httpsPort = ports[1];
        startServer(httpPort, httpsPort);

        try (Socket socket = new Socket("localhost", httpPort)) {
            OutputStream out = socket.getOutputStream();
            out.write(("GET https://localhost:" + httpsPort + "/health HTTP/1.1\r\n"
                    + "Host: localhost:" + httpsPort + "\r\n"
                    + "Connection: close\r\n\r\n").getBytes("US-ASCII"));
            out.flush();
            String response = readFully(socket.getInputStream());
            assertTrue(response, response.startsWith("HTTP/1.1 302"));
            assertTrue(response, response.contains("Location: https://localhost:" + httpsPort + "/health"));
            assertFalse(response, response.contains(RESPONSE_BODY));
        }
    }

    @Test
    public void testRunningServer_withKeystore_shouldRejectNonIdempotentPlainHttpRequestsInsteadOfRedirecting()
            throws Exception {
        int[] ports = twoFreePorts();
        int httpPort = ports[0];
        int httpsPort = ports[1];
        startServer(httpPort, httpsPort);

        HttpURLConnection plain = (HttpURLConnection) new URL("http://localhost:" + httpPort + "/user/create")
                .openConnection();
        plain.setInstanceFollowRedirects(false);
        plain.setRequestMethod("POST");
        plain.setDoOutput(true);
        plain.getOutputStream().write("{}".getBytes("UTF-8"));
        assertEquals(HttpServletResponse.SC_FORBIDDEN, plain.getResponseCode());
        assertNull(plain.getHeaderField("Location"));
        assertFalse(readBody(plain).contains(RESPONSE_BODY));
    }

    @Test(expected = IllegalStateException.class)
    public void testServerSettings_withKeystorePathButNoPassword_shouldFailFast() {
        settings(keyStore.getAbsolutePath(), null, 8090, 8443);
    }

    @Test(expected = IllegalStateException.class)
    public void testServerSettings_withPasswordButNoKeystorePath_shouldFailFast() {
        settings(null, keyStorePassword, 8090, 8443);
    }

    @Test
    public void testParsePort_shouldFallBackToDefaultWhenUnsetOrInvalid() {
        assertEquals(8090, ServerSettings.parsePort(null, 8090));
        assertEquals(8090, ServerSettings.parsePort("abc", 8090));
        assertEquals(9000, ServerSettings.parsePort("9000", 8090));
    }

    private void startServer(int httpPort, int httpsPort) throws Exception {
        ServerSettings settings = settings(keyStore.getAbsolutePath(), keyStorePassword, httpPort, httpsPort);
        server = EnterpriseApplication.createServer(settings);
        server.setHandler(EnterpriseApplication.createHandler(settings, new FixedResponseHandler()));
        server.start();
    }

    private static ServerSettings settings(String keyStorePath, String password, int httpPort, int httpsPort) {
        return new ServerSettings(null, httpPort, httpsPort, keyStorePath, password, null, null);
    }

    private File generateSelfSignedKeyStore() throws Exception {
        File file = new File(temporaryFolder.getRoot(), "test-keystore.p12");
        String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
        Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "snowman", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "1", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost",
                "-storetype", "PKCS12", "-keystore", file.getAbsolutePath(),
                "-storepass", keyStorePassword, "-keypass", keyStorePassword)
                .redirectErrorStream(true)
                .redirectOutput(new File(temporaryFolder.getRoot(), "keytool.log"))
                .start();
        assertEquals("keytool failed", 0, waitFor(process, TimeUnit.SECONDS.toMillis(60)));
        return file;
    }

    private static int waitFor(Process process, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (true) {
            try {
                return process.exitValue();
            } catch (IllegalThreadStateException stillRunning) {
                if (System.currentTimeMillis() > deadline) {
                    process.destroy();
                    fail("keytool timed out");
                }
                Thread.sleep(100);
            }
        }
    }

    private SSLContext trustingSslContext() throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keyStore)) {
            trustStore.load(in, keyStorePassword.toCharArray());
        }
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(trustStore);
        SSLContext sslContext = SSLContext.getInstance("TLSv1.2");
        sslContext.init(null, trustManagerFactory.getTrustManagers(), new SecureRandom());
        return sslContext;
    }

    private static int[] twoFreePorts() throws IOException {
        try (ServerSocket first = new ServerSocket(0); ServerSocket second = new ServerSocket(0)) {
            return new int[]{first.getLocalPort(), second.getLocalPort()};
        }
    }

    private static String readBody(HttpURLConnection connection) throws IOException {
        InputStream in = connection.getResponseCode() >= 400 ? connection.getErrorStream() : connection.getInputStream();
        return in == null ? "" : readFully(in);
    }

    private static String readFully(InputStream in) throws IOException {
        try {
            StringBuilder sb = new StringBuilder();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                sb.append(new String(buffer, 0, read, "UTF-8"));
            }
            return sb.toString();
        } finally {
            in.close();
        }
    }

    private static class FixedResponseHandler extends AbstractHandler {
        @Override
        public void handle(String target, Request baseRequest, HttpServletRequest request,
                           HttpServletResponse response) throws IOException {
            response.setStatus(HttpServletResponse.SC_OK);
            response.getWriter().print(RESPONSE_BODY);
            baseRequest.setHandled(true);
        }
    }
}
