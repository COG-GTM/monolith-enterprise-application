package com.mycompany.entapp.snowman.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.servers.Server;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@OpenAPIDefinition(
    info = @Info(title = "Snowman REST API", version = "1.0",
        description = "Requires a Snowman bearer token. Operators and administrators can read /health, "
            + "/app/info, and the separate Actuator health probes. All other operations require an administrator."),
    security = @SecurityRequirement(name = "snowmanBearer"),
    servers = @Server(url = "/")
)
@SecurityScheme(name = "snowmanBearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class OpenApiConfig {
}
