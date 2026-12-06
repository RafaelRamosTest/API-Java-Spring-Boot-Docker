package com.exemple.activity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;

/** Inicializa o serviço Spring Boot e habilita o suporte a cache. */
@SpringBootApplication
@EnableCaching
public class ActivityApplication {
    /**
     * Inicia a aplicação e seu contexto Spring.
     * @param args argumentos de linha de comando repassados ao Spring Boot
     */
    public static void main(String[] args) {
        // O Spring Boot cria o contexto, registra os componentes e inicia o servidor web.
        SpringApplication.run(ActivityApplication.class, args);
    }
}
