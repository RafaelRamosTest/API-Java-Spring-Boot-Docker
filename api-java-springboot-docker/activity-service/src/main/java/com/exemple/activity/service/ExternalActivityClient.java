package com.exemple.activity.service;

import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.exception.DependencyUnavailableException;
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

@Component
public class ExternalActivityClient {
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private final RestTemplate restTemplate;
    private final URI url;

    public ExternalActivityClient(@Qualifier("externalActivitiesRestTemplate") RestTemplate restTemplate,
                                  @Value("${app.external.activities.url}") String url) {
        this.restTemplate = restTemplate;
        try {
            this.url = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("app.external.activities.url deve ser uma URL HTTP ou HTTPS válida", e);
        }
        String scheme = this.url.getScheme();
        int port = this.url.getPort();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || this.url.getHost() == null || this.url.getUserInfo() != null
                || this.url.getFragment() != null || port == 0 || port > 65535) {
            throw new IllegalArgumentException("app.external.activities.url deve ser uma URL HTTP ou HTTPS válida");
        }
    }

    public List<ActivityResponseExternal> listActivities() {
        ActivityResponseExternal[] body;
        try {
            var extractor = new HttpMessageConverterExtractor<>(ActivityResponseExternal[].class,
                    restTemplate.getMessageConverters());
            body = restTemplate.execute(url, HttpMethod.GET,
                    restTemplate.acceptHeaderRequestCallback(ActivityResponseExternal[].class), response -> {
                byte[] bytes;
                try (InputStream input = response.getBody()) {
                    bytes = input.readNBytes(MAX_RESPONSE_BYTES + 1);
                    if (bytes.length > MAX_RESPONSE_BYTES) {
                        throw new DependencyUnavailableException("Resposta da API externa excede o limite de 1 MB", null);
                    }
                }
                return extractor.extractData(new BoundedResponse(response, bytes));
            });
        } catch (RestClientException e) {
            throw new DependencyUnavailableException("Falha ao consultar API externa", e);
        }
        return body != null ? Arrays.asList(body) : Collections.emptyList();
    }

    private record BoundedResponse(ClientHttpResponse response, byte[] bytes) implements ClientHttpResponse {
        @Override
        public HttpStatusCode getStatusCode() throws IOException {
            return response.getStatusCode();
        }

        @Override
        public String getStatusText() throws IOException {
            return response.getStatusText();
        }

        @Override
        public void close() {
            response.close();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public HttpHeaders getHeaders() {
            return response.getHeaders();
        }
    }
}
