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

class Auth0ClientServiceTest {

    private MockRestServiceServer server;
    private Auth0ClientService service;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new Auth0Config().restTemplate();
        server = MockRestServiceServer.createServer(restTemplate);
        service = new Auth0ClientService(restTemplate, "auth.example.com", "client", "secret", "api");
    }

    @Test
    void contextStartsWithoutRequestingToken() {
        new ApplicationContextRunner()
                .withUserConfiguration(Auth0Config.class, Auth0ClientService.class)
                .withPropertyValues(
                        "auth0.domain=auth.example.com",
                        "auth0.clientId=client",
                        "auth0.clientSecret=secret",
                        "auth0.audience=api")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RestTemplate.class);
                    assertThat(context).hasSingleBean(Auth0ClientService.class);
                    assertThat(context.getBeansOfType(String.class)).isEmpty();
                });
    }

    @Test
    void requestsTokenOnDemand() {
        server.expect(requestTo("https://auth.example.com/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"client_id":"client","client_secret":"secret","audience":"api","grant_type":"client_credentials"}
                        """))
                .andRespond(withSuccess("{\"access_token\":\"machine-token\"}", MediaType.APPLICATION_JSON));

        assertThat(service.getAccessToken()).isEqualTo("machine-token");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"access_token\":null}", "{\"access_token\":\" \"}",
            "{\"access_token\":123}", "not-json", ""})
    void rejectsInvalidResponses(String response) {
        server.expect(requestTo("https://auth.example.com/oauth/token"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        assertThatThrownBy(service::getAccessToken)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Auth0");
        server.verify();
    }

    @Test
    void reportsHttpFailureWithoutExposingResponse() {
        server.expect(requestTo("https://auth.example.com/oauth/token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("sensitive response"));

        assertThatThrownBy(service::getAccessToken)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Erro ao obter access_token do Auth0")
                .hasMessageNotContaining("sensitive response");
        server.verify();
    }
}
