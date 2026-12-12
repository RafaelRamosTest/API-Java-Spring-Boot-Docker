package com.exemple.activity.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Habilita recursos de desenvolvimento apenas quando local é o único perfil ativo. */
public class LocalOnlyCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String[] profiles = context.getEnvironment().getActiveProfiles();
        return profiles.length == 1 && "local".equals(profiles[0]);
    }
}
