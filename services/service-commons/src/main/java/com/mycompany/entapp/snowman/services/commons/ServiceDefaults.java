package com.mycompany.entapp.snowman.services.commons;

import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.DefaultPropertiesPropertySource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;

public class ServiceDefaults implements EnvironmentPostProcessor {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        var defaults = new HashMap<String, Object>(Map.of(
                "logging.structured.format.console", "logstash",
                "management.endpoint.health.probes.enabled", "true"
        ));
        var sources = environment.getPropertySources();
        var applicationDefaults = sources.get(DefaultPropertiesPropertySource.NAME);
        if (applicationDefaults != null) {
            defaults.keySet().removeIf(applicationDefaults::containsProperty);
        }
        DefaultPropertiesPropertySource.addOrMerge(defaults, sources);
    }
}
