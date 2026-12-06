package com.exemple.activity.config;

import com.mongodb.ReadPreference;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/** Configura a preferência de leitura do MongoDB para favorecer a consistência do cache. */
@Configuration
public class MongoCacheConsistencyConfig {
    /** Aplica leitura no nó primário ao cliente MongoDB com baixa precedência de ordenação. */
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    MongoClientSettingsBuilderCustomizer primaryReadsForActivityCache() {
        return builder -> builder.readPreference(ReadPreference.primary());
    }
}
