package com.mycompany.entapp.snowman.services.gateway;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNoException;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

class GatewayPropertiesTest {
    private static final URI MONOLITH = URI.create("http://monolith:8090");
    private static final URI SERVICE = URI.create("http://app-info-service:8091");

    @Test
    void disabledRoutesNeedNoTarget() {
        assertThatNoException().isThrownBy(() -> properties(new GatewayProperties.ServiceRoute(false, null, null, null)));
    }

    @Test
    void enabledRoutesNeedALiteralPathAndAuthCheck() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                properties(new GatewayProperties.ServiceRoute(true, "/app/**", SERVICE, "/app/info")));
        assertThatIllegalArgumentException().isThrownBy(() ->
                properties(new GatewayProperties.ServiceRoute(true, "/app/info", SERVICE, null)));
        assertThatIllegalArgumentException().isThrownBy(() ->
                properties(new GatewayProperties.ServiceRoute(true, "/app/info", URI.create("app-info:8091"), "/app/info")));
    }

    @Test
    void monolithTargetIsRequired() {
        assertThatIllegalArgumentException().isThrownBy(() -> new GatewayProperties(null, Duration.ofSeconds(1), null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new GatewayProperties(URI.create("http://user:secret@monolith:8090"), Duration.ofSeconds(1), null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new GatewayProperties(URI.create("http://monolith:8090/snowman"), Duration.ofSeconds(1), null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                properties(new GatewayProperties.ServiceRoute(true, "/app/info", URI.create("http://app-info:8091/v1"),
                        "/app/info")));
        assertThatNoException().isThrownBy(() ->
                new GatewayProperties(URI.create("http://monolith:8090/"), Duration.ofSeconds(1), null));
    }

    private static GatewayProperties properties(GatewayProperties.ServiceRoute route) {
        return new GatewayProperties(MONOLITH, Duration.ofSeconds(1), Map.of("app-info", route));
    }
}
