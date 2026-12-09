package com.mycompany.entapp.snowman.services.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "snowman.gateway.routes.app-info.enabled=true",
                "snowman.gateway.auth-check-timeout=1s"})
class UnreachableMonolithTest extends GatewayTestSupport {

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (var socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("snowman.gateway.monolith-uri", () -> "http://127.0.0.1:" + closedPort);
        registry.add("snowman.gateway.routes.app-info.uri", APP_INFO::uri);
    }

    @Test
    void appInfoFailsClosedWhenTheMonolithIsUnreachable() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(APP_INFO.requests).isEmpty();
    }
}
