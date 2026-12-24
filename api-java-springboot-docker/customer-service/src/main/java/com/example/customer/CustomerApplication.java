package com.example.customer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Inicia o serviço de clientes e habilita tarefas periódicas de publicação e auditoria. */
@SpringBootApplication
@EnableScheduling
public class CustomerApplication {
    /** Inicia o contexto Spring para disponibilizar a API e seus componentes. */
    public static void main(String[] args) {
        SpringApplication.run(CustomerApplication.class, args);
    }
}
