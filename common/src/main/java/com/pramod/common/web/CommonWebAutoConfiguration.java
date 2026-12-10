package com.pramod.common.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;

/**
 * Wires the shared web setup into every servlet service that depends on common,
 * without each service having to scan the com.pramod.common package.
 * Registered in META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports.
 * Skipped in the reactive API gateway.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(GlobalExceptionHandler.class)
public class CommonWebAutoConfiguration {

    static final String BEARER_SCHEME = "bearerAuth";

    // Nested so the condition is checked before any OpenAPI class is loaded
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.swagger.v3.oas.models.OpenAPI")
    static class OpenApiConfiguration {

        @Bean
        @ConditionalOnMissingBean
        OpenAPI serviceOpenApi(@Value("${spring.application.name}") String serviceName) {
            return new OpenAPI()
                    .info(new Info().title(serviceName).version("v1"))
                    // Relative, so "Try it out" calls whichever host served the docs:
                    // the gateway, when viewed through its aggregated Swagger UI
                    .servers(List.of(new Server().url("/")))
                    .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                            .type(SecurityScheme.Type.HTTP)
                            .scheme("bearer")
                            .bearerFormat("JWT")))
                    .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
        }
    }
}
