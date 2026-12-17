package com.mycompany.entapp.snowman;

import org.eclipse.jetty.util.component.AbstractLifeCycle;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.WebServerException;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnterpriseApplicationTest {

    @Test
    void reportsJettyStopFailureWithoutClaimingCleanShutdown() {
        var bootstrap = new EnterpriseApplication.WebBootstrap();
        var factory = bootstrap.jettyServletWebServerFactory();
        factory.addServerCustomizers(server -> server.addBean(new AbstractLifeCycle() {
            @Override
            protected void doStop() {
                throw new IllegalStateException("Test stop failure");
            }
        }));
        var webServer = factory.getWebServer();
        var originalOut = System.out;
        var originalErr = System.err;
        var output = new ByteArrayOutputStream();
        try (var captured = new PrintStream(output)) {
            System.setOut(captured);
            System.setErr(captured);
            assertThrows(WebServerException.class, webServer::stop);
            bootstrap.reportShutdown();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        assertTrue(output.toString().contains("Shutdown Jetty stop failed: WebServerException"));
        assertFalse(output.toString().contains("Shutdown resources closed: Jetty and Spring context"));
    }
}
