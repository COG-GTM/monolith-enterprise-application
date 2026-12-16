package com.mycompany.entapp.snowman.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@OpenAPIDefinition(
    info = @Info(title = "Snowman REST API", version = "1.0",
        description = "Requires a Snowman bearer token. Operators can read /health and /app/info; "
            + "all other operations require an administrator."),
    security = @SecurityRequirement(name = "snowmanBearer")
)
@SecurityScheme(name = "snowmanBearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class OpenApiConfig {
}
