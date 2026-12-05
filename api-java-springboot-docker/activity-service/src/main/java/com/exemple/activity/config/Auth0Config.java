package com.exemple.activity.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestClientException;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

@Configuration
public class Auth0Config {

    @Bean
    @Primary
    public RestTemplate restTemplate(
            @Value("${app.http.connect-timeout-ms:3000}") int connectTimeout,
            @Value("${app.http.read-timeout-ms:5000}") int readTimeout) {
        return createRestTemplate(connectTimeout, readTimeout);
    }

    @Bean
    public RestTemplate externalActivitiesRestTemplate(
            @Value("${app.http.connect-timeout-ms:3000}") int connectTimeout,
            @Value("${app.http.read-timeout-ms:5000}") int readTimeout) {
        RestTemplate template = createRestTemplate(connectTimeout, readTimeout);
        template.setErrorHandler(new DefaultResponseErrorHandler() {
            @Override
            public void handleError(ClientHttpResponse response) throws IOException {
                throw new RestClientException("API externa retornou HTTP " + response.getStatusCode().value());
            }
        });
        return template;
    }

    private RestTemplate createRestTemplate(int connectTimeout, int readTimeout) {
        if (connectTimeout <= 0 || readTimeout <= 0) {
            throw new IllegalArgumentException("HTTP timeouts must be positive milliseconds");
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return new RestTemplate(factory);
    }
}
