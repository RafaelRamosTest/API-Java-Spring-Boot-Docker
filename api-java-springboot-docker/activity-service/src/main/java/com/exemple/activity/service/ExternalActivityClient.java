package com.exemple.activity.service;

import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.exception.DependencyUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpMessageConverterExtractor;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Consulta a API externa de atividades e limita o tamanho da resposta recebida. */
@Component
public class ExternalActivityClient {
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private final RestTemplate restTemplate;
    private final URI url;
    private final CircuitBreaker circuitBreaker;

    /** Recebe o cliente HTTP configurado e valida a URL externa na inicialização. */
    public ExternalActivityClient(@Qualifier("externalActivitiesRestTemplate") RestTemplate restTemplate,
                                  @Value("${app.external.activities.url}") String url,
                                  @Qualifier("externalActivityCircuitBreaker") CircuitBreaker circuitBreaker) {
        this.restTemplate = restTemplate;
        this.circuitBreaker = circuitBreaker;
        // Converte a configuração uma vez; uma URL inválida impede a inicialização do componente.
        try {
            this.url = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("app.external.activities.url deve ser uma URL HTTP ou HTTPS válida", e);
        }
        String scheme = this.url.getScheme();
        int port = this.url.getPort();
        // Aceita apenas destinos HTTP(S) com host, sem credenciais ou fragmento na URL.
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || this.url.getHost() == null || this.url.getUserInfo() != null
                || this.url.getFragment() != null || port == 0 || port > 65535) {
            throw new IllegalArgumentException("app.external.activities.url deve ser uma URL HTTP ou HTTPS válida");
        }
    }

    /** Busca e converte as atividades externas, retornando lista vazia quando não há corpo. */
    public List<ActivityResponseExternal> listActivities() {
        try {
            // O circuito decide se a chamada pode ser executada e contabiliza o resultado.
            return circuitBreaker.executeSupplier(this::fetchActivities);
        } catch (CallNotPermittedException e) {
            throw new DependencyUnavailableException("Circuito da API externa aberto", e);
        } catch (RestClientException e) {
            throw new DependencyUnavailableException("Falha ao consultar API externa", e);
        }
    }

    /** Faz a chamada HTTP e aplica o limite de tamanho antes da conversão. */
    private List<ActivityResponseExternal> fetchActivities() {
        // Reutiliza os conversores do RestTemplate, mas limita o corpo antes da desserialização.
        var extractor = new HttpMessageConverterExtractor<>(ActivityResponseExternal[].class,
                restTemplate.getMessageConverters());
        ActivityResponseExternal[] body = restTemplate.execute(url, HttpMethod.GET,
                restTemplate.acceptHeaderRequestCallback(ActivityResponseExternal[].class), response -> {
                    byte[] bytes;
                    try (InputStream input = response.getBody()) {
                        // Lê um byte além do limite para detectar respostas grandes sem carregar todo o corpo.
                        bytes = input.readNBytes(MAX_RESPONSE_BYTES + 1);
                        if (bytes.length > MAX_RESPONSE_BYTES) {
                            throw new DependencyUnavailableException("Resposta da API externa excede o limite de 1 MB", null);
                        }
                    }
                    return extractor.extractData(new BoundedResponse(response, bytes));
                });
        // Uma resposta sem corpo é representada como lista vazia para os chamadores.
        return body != null ? Arrays.asList(body) : Collections.emptyList();
    }

    /** Adapta a resposta HTTP para que o conversor leia apenas o corpo previamente limitado. */
    private record BoundedResponse(ClientHttpResponse response, byte[] bytes) implements ClientHttpResponse {
        /** Delega o código de status à resposta original. */
        @Override
        public HttpStatusCode getStatusCode() throws IOException {
            return response.getStatusCode();
        }

        /** Delega o texto de status à resposta original. */
        @Override
        public String getStatusText() throws IOException {
            return response.getStatusText();
        }

        /** Fecha a resposta HTTP original. */
        @Override
        public void close() {
            response.close();
        }

        /** Disponibiliza ao conversor o corpo já lido e limitado. */
        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(bytes);
        }

        /** Delega os cabeçalhos à resposta original. */
        @Override
        public HttpHeaders getHeaders() {
            return response.getHeaders();
        }
    }
}
