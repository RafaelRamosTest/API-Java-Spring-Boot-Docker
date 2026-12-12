package com.exemple.activity.config;

import com.exemple.activity.controller.AuthController;
import com.exemple.activity.service.Auth0ClientService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Confere que o emissor local não é registrado em outros perfis. */
class LocalOnlyConditionTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(Auth0ClientService.class, () -> mock(Auth0ClientService.class))
            .withUserConfiguration(AuthController.class);

    @Test
    void tokenControllerRequiresLocalAsOnlyActiveProfile() {
        context.run(app -> assertThat(app).doesNotHaveBean(AuthController.class));
        context.withPropertyValues("spring.profiles.active=local")
                .run(app -> assertThat(app).hasSingleBean(AuthController.class));
        context.withPropertyValues("spring.profiles.active=docker")
                .run(app -> assertThat(app).doesNotHaveBean(AuthController.class));
        context.withPropertyValues("spring.profiles.active=local,prod")
                .run(app -> assertThat(app).doesNotHaveBean(AuthController.class));
    }
}
