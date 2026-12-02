/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class EnterpriseApplicationTlsUTest {

    @ClassRule
    public static final TemporaryFolder TMP = new TemporaryFolder();

    private static String keyStorePath;
    private static String keyStorePassword;

    private Server server;

    @BeforeClass
    public static void createSelfSignedKeyStore() throws Exception {
        keyStorePassword = UUID.randomUUID().toString();
        File keyStore = new File(TMP.getRoot(), "test-keystore.p12");
        String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
        Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "snowman", "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "1", "-dname", "CN=localhost", "-storetype", "PKCS12",
            "-keystore", keyStore.getAbsolutePath(), "-storepass", keyStorePassword, "-keypass", keyStorePassword)
            .redirectErrorStream(true).start();
        assertEquals("keytool failed", 0, process.waitFor());
        keyStorePath = keyStore.getAbsolutePath();
    }

    @After
    public void stopServer() throws Exception {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void withoutKeyStorePlainHttpIsBoundToLoopbackOnly() {
        ServerConnector connector = EnterpriseApplication.configureConnector(new Server(), new Properties(),
            Collections.<String, String>emptyMap());

        assertEquals("127.0.0.1", connector.getHost());
        assertEquals(EnterpriseApplication.DEFAULT_HTTP_PORT, connector.getPort());
        assertNull(connector.getConnectionFactory(SslConnectionFactory.class));
    }

    @Test
    public void withKeyStoreOnlyAnHttpsConnectorIsConfigured() {
        server = new Server();
        ServerConnector connector = EnterpriseApplication.configureConnector(server, keyStoreProps(), passwordEnv());

        assertEquals(1, server.getConnectors().length);
        assertEquals("ssl", connector.getDefaultProtocol().toLowerCase());
        assertNotNull(connector.getConnectionFactory(SslConnectionFactory.class));
        assertEquals(EnterpriseApplication.DEFAULT_HTTPS_PORT, connector.getPort());
    }

    @Test(expected = IllegalStateException.class)
    public void keyStoreWithoutPasswordFailsToStart() {
        EnterpriseApplication.configureConnector(new Server(), keyStoreProps(), Collections.<String, String>emptyMap());
    }

    @Test
    public void httpsServesRequestsWithHstsAndOnlyTls12OrLater() throws Exception {
        ServerConnector connector = startTlsServer();

        String[] selected = connector.getConnectionFactory(SslConnectionFactory.class)
            .getSslContextFactory().getSelectedProtocols();
        assertTrue(selected.length > 0);
        assertTrue("unexpected protocols " + Arrays.toString(selected),
            new HashSet<String>(Arrays.asList("TLSv1.2", "TLSv1.3")).containsAll(Arrays.asList(selected)));

        HttpsURLConnection conn = (HttpsURLConnection) new URL("https://127.0.0.1:" + connector.getLocalPort() + "/health")
            .openConnection();
        SSLContext tls12 = SSLContext.getInstance("TLSv1.2");
        tls12.init(null, new TrustManager[]{new TrustAllManager()}, null);
        conn.setSSLSocketFactory(tls12.getSocketFactory());
        conn.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
            @Override
            public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                return true;
            }
        });

        assertEquals(200, conn.getResponseCode());
        assertEquals("max-age=31536000; includeSubDomains", conn.getHeaderField("Strict-Transport-Security"));
        assertNull(conn.getHeaderField("Server"));
    }

    @Test
    public void plaintextHttpToTheHttpsPortIsNotServed() throws Exception {
        ServerConnector connector = startTlsServer();

        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", connector.getLocalPort()), 2000);
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write("GET /health HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();

            byte[] buf = new byte[64];
            InputStream in = socket.getInputStream();
            int n;
            try {
                n = in.read(buf);
            } catch (java.io.IOException closed) {
                n = -1;
            }
            String reply = n <= 0 ? "" : new String(buf, 0, n, StandardCharsets.US_ASCII);
            assertFalse("plaintext HTTP was served: " + reply, reply.startsWith("HTTP/"));
        } finally {
            socket.close();
        }
    }

    private ServerConnector startTlsServer() throws Exception {
        server = new Server();
        Properties props = keyStoreProps();
        props.setProperty("host", "127.0.0.1");
        props.setProperty("port", "0");
        ServerConnector connector = EnterpriseApplication.configureConnector(server, props, passwordEnv());
        server.setHandler(new AbstractHandler() {
            @Override
            public void handle(String target, Request baseRequest, HttpServletRequest request,
                               HttpServletResponse response) {
                response.setStatus(200);
                baseRequest.setHandled(true);
            }
        });
        server.start();
        if (connector.getLocalPort() <= 0) {
            fail("server did not bind");
        }
        return connector;
    }

    private static Properties keyStoreProps() {
        Properties props = new Properties();
        props.setProperty(EnterpriseApplication.KEYSTORE_PROPERTY, keyStorePath);
        return props;
    }

    private static Map<String, String> passwordEnv() {
        Map<String, String> env = new HashMap<String, String>();
        env.put(EnterpriseApplication.KEYSTORE_PASSWORD_ENV, keyStorePassword);
        return env;
    }

    private static final class TrustAllManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
