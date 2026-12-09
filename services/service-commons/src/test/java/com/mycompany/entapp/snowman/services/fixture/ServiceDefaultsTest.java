package com.mycompany.entapp.snowman.services.fixture;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceDefaultsTest {
    @Test
    void applicationBuilderPropertiesOverrideLibraryDefaults() {
        try (var context = new SpringApplicationBuilder(Fixture.class).web(WebApplicationType.NONE)
                .properties("logging.structured.format.console=ecs", "management.endpoint.health.probes.enabled=false")
                .run()) {
            var environment = context.getEnvironment();
            assertThat(environment.getProperty("logging.structured.format.console")).isEqualTo("ecs");
            assertThat(environment.getProperty("management.endpoint.health.probes.enabled", Boolean.class)).isFalse();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Fixture {
    }
}
