package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ClientRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ProjectRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ClientResource;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.Test;
import org.springframework.web.method.HandlerMethod;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RequestBodyLimitFilterUTest {

    @Test
    public void jettyRejectsSlowDripsButDoesNotWaitForHealthBodies() throws Exception {
        int timeoutMs = 800;
        var context = new ServletContextHandler("/");
        context.addFilter(new FilterHolder(new RequestBodyLimitFilter(64, timeoutMs)), "/*",
            EnumSet.of(DispatcherType.REQUEST));
        var projectUpdate = new HandlerMethod(new ProjectRestEndpoint(), "updateProject", ProjectResource.class);
        var clientCreate = new HandlerMethod(new ClientRestEndpoint(), "createClientInfo", ClientResource.class);
        context.addServlet(new ServletHolder(new HttpServlet() {
            private final RequestBodyLimitFilter.RejectUnexpectedBody rejection =
                new RequestBodyLimitFilter.RejectUnexpectedBody();
            private final RequestBodyLimitFilter.Enforce enforcement = new RequestBodyLimitFilter.Enforce();

            @Override
            protected void service(HttpServletRequest request, HttpServletResponse response)
                    throws ServletException, IOException {
                try {
                    var handler = switch (request.getServletPath()) {
                        case "/project/update" -> projectUpdate;
                        case "/client/new" -> clientCreate;
                        default -> null;
                    };
                    if (rejection.preHandle(request, response, handler)
                            && enforcement.preHandle(request, response, handler) && handler != null) {
                        if ("/project/update".equals(request.getServletPath())) {
                            assertEquals("from body", request.getParameter("title"));
                            assertEquals("17", request.getParameter("projectId"));
                        } else {
                            assertEquals("{}", new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                } catch (Exception e) {
                    throw new ServletException(e);
                }
            }
        }), "/");
        var server = new Server(new InetSocketAddress("127.0.0.1", 0));
        try {
            var connector = (ServerConnector) server.getConnectors()[0];
            connector.setIdleTimeout(5000);
            server.setHandler(context);
            server.start();
            int port = connector.getLocalPort();
            try (var socket = openRequest(port, "POST", "/client/new", 2, "{}")) {
                assertEquals(200, status(socket));
            }
            for (String connection : new String[]{"close", "keep-alive"}) {
                assertSlowUploadClosesConnection(port, timeoutMs, "POST", "/client/new", connection, "application/json");
            }
            try (var socket = openRequest(port, "GET", "/project/17", 64, "{", "keep-alive", null)) {
                assertImmediateClose(socket, timeoutMs);
            }
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.getOutputStream().write(("POST /cache/clientFindCache/clear HTTP/1.1\r\n"
                    + "Host: localhost\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nx")
                    .getBytes(StandardCharsets.US_ASCII));
                assertImmediateClose(socket, timeoutMs);
            }
            assertSlowUploadClosesConnection(port, timeoutMs, "POST", "/project/update", "keep-alive",
                "application/x-www-form-urlencoded");
            String form = "title=from+body";
            try (var socket = openRequest(port, "POST", "/project/update?projectId=17", form.length(), form, "close",
                    "application/x-www-form-urlencoded")) {
                assertEquals(200, status(socket));
            }
            try (var socket = openRequest(port, "GET", "/project/17", 65, "x", "close", null)) {
                assertEquals(400, status(socket));
            }
            for (String path : new String[]{"/health", "/health/"}) {
                try (var socket = openRequest(port, "GET", path, 64, "{")) {
                    socket.setSoTimeout(timeoutMs / 2);
                    assertEquals(path, 200, status(socket));
                }
            }
        } finally {
            server.stop();
        }
    }

    private static void assertImmediateClose(Socket socket, int timeoutMs) throws IOException {
        socket.setSoTimeout(timeoutMs / 2);
        var response = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        assertEquals(400, Integer.parseInt(response.readLine().split(" ")[1]));
        boolean closes = false;
        String header;
        while ((header = response.readLine()) != null && !header.isEmpty()) {
            closes |= "Connection: close".equalsIgnoreCase(header);
        }
        assertTrue("400 did not advertise Connection: close", closes);
        assertEquals("", header);
        assertEquals(-1, response.read());
    }

    private static void assertSlowUploadClosesConnection(int port, int timeoutMs, String method, String path,
            String connection, String contentType) throws IOException {
        try (var socket = openRequest(port, method, path, 64, "{", connection, contentType)) {
            var writer = Executors.newSingleThreadScheduledExecutor();
            try {
                var output = socket.getOutputStream();
                writer.scheduleAtFixedRate(() -> {
                    try {
                        output.write(' ');
                        output.flush();
                    } catch (IOException ignored) {
                        // Jetty closes the timed-out connection.
                    }
                }, 50, 50, TimeUnit.MILLISECONDS);
                long started = System.nanoTime();
                var response = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                assertEquals(408, Integer.parseInt(response.readLine().split(" ")[1]));
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertTrue("Upload timed out in " + elapsedMs + "ms",
                    elapsedMs >= timeoutMs - 100 && elapsedMs < 2000);
                writer.shutdownNow();
                boolean closes = false;
                String header;
                while ((header = response.readLine()) != null && !header.isEmpty()) {
                    closes |= "Connection: close".equalsIgnoreCase(header);
                }
                assertTrue("408 did not advertise Connection: close", closes);
                assertEquals("408 did not complete its headers", "", header);
                assertEquals("Upload connection remained open", -1, response.read());
            } finally {
                writer.shutdownNow();
            }
        }
    }

    private static Socket openRequest(int port, String method, String path, int length, String partialBody)
            throws IOException {
        return openRequest(port, method, path, length, partialBody, "close", "application/json");
    }

    private static Socket openRequest(int port, String method, String path, int length, String partialBody,
            String connection, String contentType) throws IOException {
        var socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(2200);
        try {
            String contentTypeHeader = contentType == null ? "" : "Content-Type: " + contentType + "\r\n";
            socket.getOutputStream().write(("%s %s HTTP/1.1\r\nHost: localhost\r\nConnection: %s\r\n"
                + "%sContent-Length: %d\r\n\r\n%s")
                .formatted(method, path, connection, contentTypeHeader, length, partialBody)
                .getBytes(StandardCharsets.US_ASCII));
            return socket;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    private static int status(Socket socket) throws IOException {
        var response = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        return Integer.parseInt(response.readLine().split(" ")[1]);
    }
}
