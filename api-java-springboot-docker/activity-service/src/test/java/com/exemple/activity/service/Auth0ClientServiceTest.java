package com.exemple.activity.service;

import com.exemple.activity.config.Auth0Config;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import org.springframework.http.HttpStatus;
import com.sun.net.httpserver.HttpServer;
import org.springframework.web.client.ResourceAccessException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/** Testa a obtenção de token Auth0, configuração HTTP e tratamento de falhas. */
class Auth0ClientServiceTest {

    private MockRestServiceServer server;
    private Auth0ClientService service;

    /** Prepara o serviço e um servidor HTTP simulado para controlar as respostas do Auth0. */
    @BeforeEach
    void setUp() {
        // O servidor simulado intercepta o mesmo RestTemplate usado pelo cliente Auth0.
        RestTemplate restTemplate = new Auth0Config().restTemplate(3000, 5000);
        server = MockRestServiceServer.createServer(restTemplate);
        service = new Auth0ClientService(restTemplate, "auth.example.com", "client", "secret", "api");
    }

    /** Verifica que o contexto inicia e cria os clientes HTTP sem solicitar token. */
    @Test
    void contextStartsWithoutRequestingToken() {
        // Cria o contexto com propriedades de teste e confere os beans sem chamar o Auth0.
        new ApplicationContextRunner()
                .withUserConfiguration(Auth0Config.class, Auth0ClientService.class)
                .withPropertyValues(
                        "auth0.domain=auth.example.com",
                        "auth0.clientId=client",
                        "auth0.clientSecret=secret",
                        "auth0.audience=api")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(RestTemplate.class)).hasSize(2);
                    assertThat(context).hasSingleBean(Auth0ClientService.class);
                    assertThat(context.getBeansOfType(String.class)).isEmpty();
                });
    }

    /** Verifica que timeouts de leitura ou conexão inválidos impedem a inicialização. */
    @Test
    void invalidTimeoutPreventsStartup() {
        // Testa separadamente limites inválidos de leitura e de conexão.
        new ApplicationContextRunner().withUserConfiguration(Auth0Config.class)
                .withPropertyValues("app.http.read-timeout-ms=0")
                .run(context -> assertThat(context).hasFailed());
        new ApplicationContextRunner().withUserConfiguration(Auth0Config.class)
                .withPropertyValues("app.http.connect-timeout-ms=-1")
                .run(context -> assertThat(context).hasFailed());
    }

    /** Verifica o timeout de leitura usando um servidor HTTP local que responde lentamente. */
    @Test
    void configuredReadTimeoutInterruptsSlowHttpResponse() throws Exception {
        // O servidor local demora mais que o limite de leitura configurado.
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/slow", exchange -> {
            try {
                TimeUnit.MILLISECONDS.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        // A requisição deve falhar por timeout; o finally sempre encerra o servidor.
        httpServer.start();
        try {
            RestTemplate restTemplate = new Auth0Config().restTemplate(1000, 100);
            assertThatThrownBy(() -> restTemplate.getForObject(
                    "http://127.0.0.1:" + httpServer.getAddress().getPort() + "/slow", String.class))
                    .isInstanceOf(ResourceAccessException.class);
        } finally {
            httpServer.stop(0);
        }
    }

    /** Verifica a requisição de credenciais ao Auth0 e a extração do token sob demanda. */
    @Test
    void requestsTokenOnDemand() {
        // O mock valida URL, método e credenciais antes de devolver o token em JSON.
        server.expect(requestTo("https://auth.example.com/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"client_id":"client","client_secret":"secret","audience":"api","grant_type":"client_credentials"}
                        """))
                .andRespond(withSuccess("{\"access_token\":\"machine-token\"}", MediaType.APPLICATION_JSON));

        // A chamada extrai o token e verify confirma que a requisição esperada ocorreu.
        assertThat(service.getAccessToken()).isEqualTo("machine-token");
        server.verify();
    }

    /** Verifica a rejeição de respostas ausentes, malformadas ou sem token válido. */
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"access_token\":null}", "{\"access_token\":\" \"}",
            "{\"access_token\":123}", "not-json", ""})
    void rejectsInvalidResponses(String response) {
        // Cada entrada parametrizada representa um corpo sem token utilizável.
        server.expect(requestTo("https://auth.example.com/oauth/token"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        assertThatThrownBy(service::getAccessToken)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Auth0");
        server.verify();
    }

    /** Verifica que falha HTTP é informada sem expor o corpo da resposta. */
    @Test
    void reportsHttpFailureWithoutExposingResponse() {
        // A resposta simulada contém detalhe privado que não deve aparecer na exceção.
        server.expect(requestTo("https://auth.example.com/oauth/token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("sensitive response"));

        assertThatThrownBy(service::getAccessToken)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Erro ao obter access_token do Auth0")
                .hasMessageNotContaining("sensitive response");
        server.verify();
    }
}
