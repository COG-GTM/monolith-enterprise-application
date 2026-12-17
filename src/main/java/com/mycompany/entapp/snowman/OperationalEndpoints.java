package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.db.health.DBHealthCheck;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityProbesAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.servlet.ServletManagementContextAutoConfiguration;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.availability.ApplicationAvailabilityAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

@ImportAutoConfiguration({ApplicationAvailabilityAutoConfiguration.class,
        AvailabilityHealthContributorAutoConfiguration.class, AvailabilityProbesAutoConfiguration.class,
        EndpointAutoConfiguration.class, WebEndpointAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
        ManagementContextAutoConfiguration.class, ServletManagementContextAutoConfiguration.class,
        SpringDocConfiguration.class,
        SpringDocConfigProperties.class, SpringDocWebMvcConfiguration.class})
class OperationalEndpoints {

    static void configure(ConfigurableEnvironment environment, int port) {
        environment.getPropertySources().addFirst(new MapPropertySource("snowmanOperationalEndpoints", Map.ofEntries(
                entry("management.server.port", port == 0 ? "" : port),
                entry("management.endpoints.web.base-path", "/actuator"),
                entry("management.endpoints.web.exposure.include", "health"),
                entry("management.endpoints.web.discovery.enabled", false),
                entry("management.endpoints.access.default", "none"),
                entry("management.endpoint.health.access", "read-only"),
                entry("management.endpoint.health.probes.enabled", true),
                entry("management.endpoint.health.probes.add-additional-paths", false),
                entry("management.endpoint.health.group.readiness.include", "readinessState,db"),
                entry("management.endpoint.health.show-details", "never"),
                entry("management.endpoint.health.show-components", "never"),
                entry("springdoc.show-actuator", false),
                entry("springdoc.allowed-locales", "en"),
                entry("springdoc.default-flat-param-object", true),
                entry("springdoc.api-docs.path", "/v3/api-docs"),
                entry("springdoc.packages-to-scan", "com.mycompany.entapp.snowman.infrastructure.rest.endpoint,"
                        + "com.mycompany.entapp.snowman.infrastructure.management"))));
    }

    @Bean
    HealthIndicator dbHealthIndicator(DBHealthCheck dbHealthCheck) {
        return () -> (dbHealthCheck.getDBStatus() ? Health.up() : Health.down()).build();
    }

    @Bean
    OpenAPI snowmanOpenApi() {
        var googleIdToken = new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                .description("Google ID token for the configured Snowman audience.");
        return new OpenAPI()
                .info(new Info().title("Snowman API").version("1.0")
                        .description("Operators and administrators can read /health and /app/info. "
                                + "Other documented operations require an administrator."))
                .servers(List.of(new Server().url("/")))
                .components(new Components().addSecuritySchemes("googleIdToken", googleIdToken))
                .addSecurityItem(new SecurityRequirement().addList("googleIdToken"));
    }

    @Bean
    OpenApiCustomizer legacyPathContracts() {
        return api -> {
            var paths = api.getPaths();
            if (paths != null) {
                var clearCache = paths.get("/cache/{cacheName}/clear");
                if (clearCache != null) {
                    clearCache.setOptions(null);
                }
                var updateProject = paths.remove("/project/update}");
                if (updateProject != null) {
                    paths.addPathItem("/project/update%7D", updateProject);
                }
            }
        };
    }

    @Bean
    OpenApiCustomizer projectDateResponseSchema() {
        return api -> {
            var schemas = api.getComponents().getSchemas();
            var project = schemas == null ? null : schemas.get("ProjectResource");
            if (project != null) {
                for (String date : List.of("dateStarted", "dateEnded")) {
                    var schema = new IntegerSchema().format("int64")
                            .description("Milliseconds since the Unix epoch");
                    if ("dateEnded".equals(date)) {
                        schema.setTypes(Set.of("integer", "null"));
                    }
                    project.addProperty(date, schema);
                }
            }
        };
    }
}
