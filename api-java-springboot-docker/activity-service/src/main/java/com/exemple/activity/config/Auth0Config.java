package com.exemple.activity.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/** Configura clientes HTTP do Spring para chamadas externas com limites de espera. */
@Configuration
public class Auth0Config {

    /** Disponibiliza o cliente HTTP padrão para injeção, com tempos de espera configuráveis. */
    @Bean
    @Primary
    public RestTemplate restTemplate(
            @Value("${app.http.connect-timeout-ms:3000}") int connectTimeout,
            @Value("${app.http.read-timeout-ms:5000}") int readTimeout) {
        return createRestTemplate(connectTimeout, readTimeout);
    }

    /** Cria o cliente de atividades externas, convertendo respostas HTTP de erro em exceções. */
    @Bean
    public RestTemplate externalActivitiesRestTemplate(
            @Value("${app.http.connect-timeout-ms:3000}") int connectTimeout,
            @Value("${app.http.read-timeout-ms:5000}") int readTimeout) {
        RestTemplate template = createRestTemplate(connectTimeout, readTimeout);
        // Substitui o tratamento padrão para não incluir o corpo externo na mensagem da exceção.
        template.setErrorHandler(new DefaultResponseErrorHandler() {
            /** Informa o status recebido sem incluir o corpo da resposta na exceção. */
            @Override
            public void handleError(ClientHttpResponse response) throws IOException {
                if (response.getStatusCode().is4xxClientError()) {
                    throw new HttpClientErrorException(response.getStatusCode());
                }
                if (response.getStatusCode().is5xxServerError()) {
                    throw new HttpServerErrorException(response.getStatusCode());
                }
                throw new RestClientException("API externa retornou HTTP " + response.getStatusCode().value());
            }
        });
        return template;
    }

    /** Valida os tempos em milissegundos e cria o cliente com a fábrica HTTP configurada. */
    private RestTemplate createRestTemplate(int connectTimeout, int readTimeout) {
        // Falha na criação do bean se os limites de conexão ou leitura forem inválidos.
        if (connectTimeout <= 0 || readTimeout <= 0) {
            throw new IllegalArgumentException("HTTP timeouts must be positive milliseconds");
        }
        // A fábrica aplica esses limites às conexões feitas pelo RestTemplate.
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return new RestTemplate(factory);
    }
}
