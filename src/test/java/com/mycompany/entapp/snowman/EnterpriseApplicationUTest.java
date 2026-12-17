/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class EnterpriseApplicationUTest {

    private Server server;
    private int port;

    @Before
    public void startServer() throws Exception {
        server = new Server(0);
        server.setHandler(EnterpriseApplication.createRequestBodyLimitHandler(new AbstractHandler() {
            @Override
            public void handle(String target, Request baseRequest, HttpServletRequest request,
                               HttpServletResponse response) throws IOException, ServletException {
                byte[] buffer = new byte[1024];
                while (request.getInputStream().read(buffer) != -1) {
                }
                response.setStatus(HttpServletResponse.SC_OK);
                baseRequest.setHandled(true);
            }
        }, 1024));
        server.start();
        port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
    }

    @After
    public void stopServer() throws Exception {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void rejectsOversizedContentLengthRequest() throws Exception {
        assertEquals(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, post(new byte[2048], false));
    }

    @Test
    public void rejectsOversizedChunkedRequest() throws Exception {
        int status = post(new byte[2048], true);

        assertTrue("Expected non-200 for oversized chunked request, got " + status,
            status != HttpServletResponse.SC_OK);
    }

    @Test
    public void acceptsRequestBelowBodyLimit() throws Exception {
        assertEquals(HttpServletResponse.SC_OK, post(new byte[512], false));
    }

    private int post(byte[] body, boolean chunked) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://localhost:" + port + "/")
            .openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        if (chunked) {
            connection.setChunkedStreamingMode(0);
        } else {
            connection.setFixedLengthStreamingMode(body.length);
        }
        connection.getOutputStream().write(body);
        int status = connection.getResponseCode();
        connection.disconnect();
        return status;
    }
}
