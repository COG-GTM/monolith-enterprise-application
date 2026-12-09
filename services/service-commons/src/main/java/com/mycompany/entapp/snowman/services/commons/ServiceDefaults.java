package com.mycompany.entapp.snowman.services.commons;

import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

public class ServiceDefaults implements EnvironmentPostProcessor {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        environment.getPropertySources().addLast(new MapPropertySource("snowmanServiceDefaults", Map.of(
                "logging.structured.format.console", "logstash",
                "management.endpoint.health.probes.enabled", "true"
        )));
    }
}
