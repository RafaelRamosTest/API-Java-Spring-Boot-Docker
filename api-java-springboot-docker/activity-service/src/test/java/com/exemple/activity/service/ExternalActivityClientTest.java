package com.exemple.activity.service;

import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.config.Auth0Config;
import com.exemple.activity.config.ExternalCircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Testa o cliente de atividades externas com respostas HTTP simuladas. */
class ExternalActivityClientTest {
    private static final String URL = "https://example.test/custom/activities";
    private ExternalActivityClient client;
    private MockRestServiceServer server;
    private CircuitBreaker breaker;

    /** Prepara o cliente e o servidor simulado que intercepta suas requisições HTTP. */
    @BeforeEach
    void setUp() {
        // O servidor simulado intercepta as chamadas do RestTemplate usado pelo cliente.
        RestTemplate restTemplate = new Auth0Config().externalActivitiesRestTemplate(3000, 5000);
        server = MockRestServiceServer.createServer(restTemplate);
        breaker = new ExternalCircuitBreakerConfig().externalActivityCircuitBreaker(2, 2, 50, Duration.ofSeconds(30), 2);
        client = new ExternalActivityClient(restTemplate, URL, breaker);
    }

    /** Verifica a conversão de uma resposta JSON em atividades. */
    @Test
    void returnsActivitiesFromExternalApi() {
        // Devolve JSON conhecido para verificar desserialização e chamada à URL configurada.
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "[{\"id\":\"1\",\"title\":\"Example\",\"completed\":true}]", MediaType.APPLICATION_JSON));
        var result = client.listActivities();
        assertEquals(1, result.size());
        assertEquals("Example", result.get(0).getTitle());
        server.verify();
    }

    /** Verifica que uma resposta sem corpo produz uma lista vazia. */
    @Test
    void returnsEmptyListForEmptyBody() {
        // Uma resposta sem corpo deve ser interpretada como coleção vazia.
        server.expect(requestTo(URL)).andRespond(withSuccess());
        assertEquals(0, client.listActivities().size());
        server.verify();
    }

    /** Verifica que falha HTTP da API externa se torna erro de dependência indisponível. */
    @Test
    void convertsHttpFailureToUnavailableDependency() {
        // Mesmo um 404 externo representa indisponibilidade da dependência, não do recurso local.
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        server.verify();
    }

    /** Verifica que URLs inválidas impedem o contexto Spring de iniciar. */
    @Test
    void invalidUrlPreventsApplicationContextFromStarting() {
        // Sobe contextos isolados para rejeitar URLs malformadas e aceitar a URL válida.
        var contextRunner = new ApplicationContextRunner()
                .withBean("externalActivitiesRestTemplate", RestTemplate.class)
                .withBean("externalActivityCircuitBreaker", CircuitBreaker.class,
                        () -> CircuitBreaker.ofDefaults("test"))
                .withBean(ExternalActivityClient.class);
        for (String invalid : new String[]{"", "example.test", "ftp://example.test", "https://",
                "https://user@example.test", "https://example.test:70000", "https://example.test/#fragment"}) {
            contextRunner.withPropertyValues("app.external.activities.url=" + invalid).run(context ->
                    org.assertj.core.api.Assertions.assertThat(context).hasFailed());
        }
        contextRunner.withPropertyValues("app.external.activities.url=" + URL).run(context ->
                org.assertj.core.api.Assertions.assertThat(context).hasNotFailed());
    }

    /** Verifica que respostas maiores que um MiB são rejeitadas. */
    @Test
    void rejectsResponsesLargerThanOneMiB() {
        // O JSON ultrapassa o limite de tamanho e deve ser recusado.
        String response = "[{\"title\":\"" + "a".repeat(1024 * 1024) + "\"}]";
        server.expect(requestTo(URL)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        server.verify();
    }

    /** Verifica que a leitura para ao ultrapassar um MiB mesmo sem Content-Length. */
    @Test
    void stopsReadingOversizedBodyWithoutContentLength() {
        // O fluxo instrumentado conta bytes sem depender do cabeçalho Content-Length.
        byte[] response = new byte[2 * 1024 * 1024];
        AtomicInteger bytesRead = new AtomicInteger();
        server.expect(requestTo(URL)).andRespond(request -> new MockClientHttpResponse(response, HttpStatus.OK) {
            /** Fornece um fluxo que contabiliza os bytes lidos pelo cliente. */
            @Override
            public InputStream getBody() throws IOException {
                return new FilterInputStream(super.getBody()) {
                    /** Conta os bytes lidos no bloco para verificar o limite. */
                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        // Conta apenas leituras efetivas, sem somar o marcador de fim do fluxo.
                        int count = in.read(b, off, len);
                        if (count > 0) {
                            bytesRead.addAndGet(count);
                        }
                        return count;
                    }
                };
            }
        });
        // Basta ler um byte além do limite para rejeitar o corpo sem consumi-lo inteiro.
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(1024 * 1024 + 1, bytesRead.get());
        server.verify();
    }

    /** Verifica que o cliente não lê o corpo de uma resposta HTTP de erro. */
    @Test
    void doesNotReadErrorResponseBody() {
        // O corpo de erro é instrumentado para detectar qualquer tentativa de leitura.
        AtomicInteger bodyReads = new AtomicInteger();
        server.expect(requestTo(URL)).andRespond(request ->
                new MockClientHttpResponse(new byte[2 * 1024 * 1024], HttpStatus.BAD_GATEWAY) {
                    /** Conta tentativas de acesso ao corpo da resposta de erro. */
                    @Override
                    public InputStream getBody() throws IOException {
                        bodyReads.incrementAndGet();
                        return super.getBody();
                    }

                    /** Impede que o fechamento da resposta leia o corpo durante o teste. */
                    @Override
                    public void close() {
                    }
                });
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(0, bodyReads.get());
        server.verify();
    }

    /** Verifica que uma resposta com exatamente um MiB é aceita. */
    @Test
    void acceptsResponseExactlyAtLimit() {
        // Calcula o preenchimento para que o JSON completo tenha exatamente um MiB.
        String prefix = "[{\"title\":\"";
        String suffix = "\"}]";
        String response = prefix + "a".repeat(1024 * 1024 - prefix.length() - suffix.length()) + suffix;
        server.expect(requestTo(URL)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertEquals(1, client.listActivities().size());
        server.verify();
    }

    @Test
    void opensAfterFailuresAndClosesAfterSuccessfulHalfOpenProbes() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(1, breaker.getMetrics().getNumberOfNotPermittedCalls());
        breaker.transitionToHalfOpenState();
        assertEquals(0, client.listActivities().size());
        assertEquals(0, client.listActivities().size());
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
        server.verify();
    }

    @Test
    void clientErrorsDoNotOpenCircuitButRateLimitsDo() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
        assertEquals(0, breaker.getMetrics().getNumberOfBufferedCalls());
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        server.verify();
    }

    @Test
    void thresholdCountsBothSuccessfulAndFailedCalls() {
        server.expect(requestTo(URL)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertEquals(0, client.listActivities().size());
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        assertEquals(50.0f, breaker.getMetrics().getFailureRate());
        server.verify();
    }

    @Test
    void failedHalfOpenProbeReopensCircuit() {
        breaker.transitionToOpenState();
        breaker.transitionToHalfOpenState();
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        server.verify();
    }

    @Test
    void timeoutCountsAsFailure() {
        server.expect(requestTo(URL)).andRespond(request -> {
            throw new java.net.SocketTimeoutException("timeout");
        });
        server.expect(requestTo(URL)).andRespond(request -> {
            throw new java.net.SocketTimeoutException("timeout");
        });
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        server.verify();
    }

    @Test
    void afterOpenWaitNextRequestAutomaticallyTestsRecovery() throws InterruptedException {
        RestTemplate restTemplate = new Auth0Config().externalActivitiesRestTemplate(3000, 5000);
        MockRestServiceServer localServer = MockRestServiceServer.createServer(restTemplate);
        CircuitBreaker localBreaker = new ExternalCircuitBreakerConfig()
                .externalActivityCircuitBreaker(1, 1, 50, Duration.ofMillis(20), 1);
        ExternalActivityClient localClient = new ExternalActivityClient(restTemplate, URL, localBreaker);
        localServer.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        localServer.expect(requestTo(URL)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        assertThrows(DependencyUnavailableException.class, localClient::listActivities);
        assertEquals(CircuitBreaker.State.OPEN, localBreaker.getState());
        Thread.sleep(100);
        assertEquals(0, localClient.listActivities().size());
        assertEquals(CircuitBreaker.State.CLOSED, localBreaker.getState());
        localServer.verify();
    }
}
