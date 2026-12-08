package com.exemple.activity.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.HttpClientErrorException;

import java.time.Duration;

/** Configura a proteção das chamadas à API externa de atividades. */
@Configuration
public class ExternalCircuitBreakerConfig {
    private static final Logger log = LoggerFactory.getLogger(ExternalCircuitBreakerConfig.class);

    /** Cria um único circuito compartilhado pelas requisições deste processo. */
    @Bean
    public CircuitBreaker externalActivityCircuitBreaker(
            @Value("${app.external.circuit-breaker.sliding-window-size:10}") int windowSize,
            @Value("${app.external.circuit-breaker.minimum-calls:5}") int minimumCalls,
            @Value("${app.external.circuit-breaker.failure-rate-threshold:50}") float threshold,
            @Value("${app.external.circuit-breaker.open-wait:30s}") Duration openWait,
            @Value("${app.external.circuit-breaker.half-open-calls:2}") int halfOpenCalls) {
        if (windowSize < 1 || minimumCalls < 1 || minimumCalls > windowSize
                || !Float.isFinite(threshold) || threshold <= 0 || threshold > 100
                || openWait.isNegative() || openWait.isZero() || openWait.toMillis() < 1
                || halfOpenCalls < 1) {
            throw new IllegalArgumentException("Configuração do circuit breaker externo inválida");
        }
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(windowSize)
                .minimumNumberOfCalls(minimumCalls)
                .failureRateThreshold(threshold)
                .waitDurationInOpenState(openWait)
                .permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
                // Erros 4xx normalmente não indicam indisponibilidade; 429 indica sobrecarga.
                .ignoreException(error -> error instanceof HttpClientErrorException clientError
                        && clientError.getStatusCode().value() != 429)
                .build();
        CircuitBreaker breaker = CircuitBreaker.of("externalActivities", config);
        breaker.getEventPublisher().onStateTransition(event ->
                log.info("Circuito da API externa mudou de {} para {}",
                        event.getStateTransition().getFromState(), event.getStateTransition().getToState()));
        return breaker;
    }
}
