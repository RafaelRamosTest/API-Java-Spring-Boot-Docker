package com.exemple.activity.controller;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import com.exemple.activity.service.Auth0ClientService;
import com.exemple.activity.config.LocalOnlyCondition;
import org.springframework.context.annotation.Conditional;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import java.util.Map;

/** Expõe o endpoint de obtenção de token, permitido pela configuração de segurança. */
@RestController
@RequestMapping("/auth")
@Conditional(LocalOnlyCondition.class)
@Tag(name = "Autenticação", description = "Obtenção de token de acesso")
public class AuthController {

    private final Auth0ClientService auth0ClientService;

    /**
     * Recebe o cliente responsável pela obtenção de tokens.
     * @param auth0ClientService serviço de acesso ao Auth0
     */
    public AuthController(Auth0ClientService auth0ClientService) {
        this.auth0ClientService = auth0ClientService;
    }

    /**
     * Solicita um token ao serviço de autenticação.
     * @return resposta HTTP com o campo {@code access_token}
     */
    @Operation(summary = "Obter token de acesso do Auth0")
    @PostMapping("/token")
    public ResponseEntity<Map<String, String>> getToken() {
        // O serviço solicita o token ao Auth0 quando esta rota é chamada.
        String accessToken = auth0ClientService.getAccessToken();
        // O Spring serializa o mapa como JSON na resposta HTTP 200.
        return ResponseEntity.ok(Map.of("access_token", accessToken));
    }
}
