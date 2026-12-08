package com.exemple.activity.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** Valida as propriedades e o circuito compartilhado pelo contexto Spring. */
class ExternalCircuitBreakerConfigTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory().setConversionService(
                    ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(ExternalCircuitBreakerConfig.class);

    @Test
    void configuredPropertiesSetCircuitPolicy() {
        runner.withPropertyValues(
                "app.external.circuit-breaker.sliding-window-size=6",
                "app.external.circuit-breaker.minimum-calls=3",
                "app.external.circuit-breaker.failure-rate-threshold=75",
                "app.external.circuit-breaker.open-wait=5s",
                "app.external.circuit-breaker.half-open-calls=1")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(CircuitBreaker.class);
                    var config = context.getBean(CircuitBreaker.class).getCircuitBreakerConfig();
                    assertThat(config.getSlidingWindowSize()).isEqualTo(6);
                    assertThat(config.getMinimumNumberOfCalls()).isEqualTo(3);
                    assertThat(config.getFailureRateThreshold()).isEqualTo(75);
                    assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(1);
                });
    }

    @Test
    void invalidSettingsPreventStartup() {
        for (String property : new String[]{
                "app.external.circuit-breaker.sliding-window-size=0",
                "app.external.circuit-breaker.minimum-calls=11",
                "app.external.circuit-breaker.failure-rate-threshold=0",
                "app.external.circuit-breaker.failure-rate-threshold=101",
                "app.external.circuit-breaker.open-wait=0s",
                "app.external.circuit-breaker.half-open-calls=0"}) {
            runner.withPropertyValues(property).run(context -> assertThat(context).as(property).hasFailed());
        }
    }
}
