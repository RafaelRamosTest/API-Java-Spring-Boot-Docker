package com.exemple.activity.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Define os metadados da API e documenta o uso de tokens JWT no Swagger. */
@Configuration
public class OpenApiConfig {
    /** Cria o esquema Bearer usado para autorizar as chamadas na interface. */
    @Bean
    public OpenAPI activityOpenApi() {
        return new OpenAPI()
                .info(new Info().title("API de Atividades")
                        .description("Consulta e gerenciamento de atividades")
                        .version("1.0"))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").bearerFormat("JWT")));
    }
}
