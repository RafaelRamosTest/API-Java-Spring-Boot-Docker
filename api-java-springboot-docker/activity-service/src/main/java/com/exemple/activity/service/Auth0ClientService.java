package com.exemple.activity.service;

import com.exemple.activity.exception.DependencyUnavailableException;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

/** Obtém tokens de acesso do Auth0 usando o fluxo de credenciais da aplicação. */
@Service
public class Auth0ClientService {

    private static final Logger log = LoggerFactory.getLogger(Auth0ClientService.class);
    private final RestTemplate restTemplate;
    private final String domain;
    private final String clientId;
    private final String clientSecret;
    private final String audience;

    /** Recebe o cliente HTTP e as configurações de autenticação fornecidas pelo Spring. */
    public Auth0ClientService(RestTemplate restTemplate,
                              @Value("${auth0.domain}") String domain,
                              @Value("${auth0.clientId}") String clientId,
                              @Value("${auth0.clientSecret}") String clientSecret,
                              @Value("${auth0.audience}") String audience) {
        this.restTemplate = restTemplate;
        this.domain = domain;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.audience = audience;
    }

    /** Solicita e valida um token de acesso, sinalizando falhas da dependência externa. */
    public String getAccessToken() {
        String url = "https://" + domain + "/oauth/token";

        // No fluxo client credentials, a própria aplicação solicita acesso para a audiência configurada.
        Map<String, String> body = Map.of(
                "client_id", clientId,
                "client_secret", clientSecret,
                "audience", audience,
                "grant_type", "client_credentials");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        HttpEntity<Map<String, String>> request = new HttpEntity<>(body, headers);

        // Traduz falhas HTTP ou de comunicação para a exceção usada para dependências indisponíveis.
        ResponseEntity<JsonNode> response;
        try {
            response = restTemplate.postForEntity(url, request, JsonNode.class);
        } catch (RestClientException e) {
            log.warn("Falha na solicitação de token ao Auth0 ({})", e.getClass().getSimpleName());
            throw new DependencyUnavailableException("Erro ao obter access_token do Auth0", e);
        }

        // Não entrega ao chamador uma resposta sem token textual e não vazio.
        JsonNode token = response.getBody() == null ? null : response.getBody().get("access_token");
        if (token == null || !token.isTextual() || token.asText().isBlank()) {
            log.warn("Resposta do Auth0 não contém access_token válido");
            throw new DependencyUnavailableException("Resposta inválida ao obter access_token do Auth0", null);
        }
        return token.asText();
    }
}
