package com.exemple.activity.service;

import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.config.Auth0Config;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ExternalActivityClientTest {
    private static final String URL = "https://example.test/custom/activities";
    private ExternalActivityClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new Auth0Config().externalActivitiesRestTemplate(3000, 5000);
        server = MockRestServiceServer.createServer(restTemplate);
        client = new ExternalActivityClient(restTemplate, URL);
    }

    @Test
    void returnsActivitiesFromExternalApi() {
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "[{\"id\":\"1\",\"title\":\"Example\",\"completed\":true}]", MediaType.APPLICATION_JSON));
        var result = client.listActivities();
        assertEquals(1, result.size());
        assertEquals("Example", result.get(0).getTitle());
        server.verify();
    }

    @Test
    void returnsEmptyListForEmptyBody() {
        server.expect(requestTo(URL)).andRespond(withSuccess());
        assertEquals(0, client.listActivities().size());
        server.verify();
    }

    @Test
    void convertsHttpFailureToUnavailableDependency() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        server.verify();
    }

    @Test
    void invalidUrlPreventsApplicationContextFromStarting() {
        var contextRunner = new ApplicationContextRunner()
                .withBean("externalActivitiesRestTemplate", RestTemplate.class)
                .withBean(ExternalActivityClient.class);
        for (String invalid : new String[]{"", "example.test", "ftp://example.test", "https://",
                "https://user@example.test", "https://example.test:70000", "https://example.test/#fragment"}) {
            contextRunner.withPropertyValues("app.external.activities.url=" + invalid).run(context ->
                    org.assertj.core.api.Assertions.assertThat(context).hasFailed());
        }
        contextRunner.withPropertyValues("app.external.activities.url=" + URL).run(context ->
                org.assertj.core.api.Assertions.assertThat(context).hasNotFailed());
    }

    @Test
    void rejectsResponsesLargerThanOneMiB() {
        String response = "[{\"title\":\"" + "a".repeat(1024 * 1024) + "\"}]";
        server.expect(requestTo(URL)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        server.verify();
    }

    @Test
    void stopsReadingOversizedBodyWithoutContentLength() {
        byte[] response = new byte[2 * 1024 * 1024];
        AtomicInteger bytesRead = new AtomicInteger();
        server.expect(requestTo(URL)).andRespond(request -> new MockClientHttpResponse(response, HttpStatus.OK) {
            @Override
            public InputStream getBody() throws IOException {
                return new FilterInputStream(super.getBody()) {
                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        int count = in.read(b, off, len);
                        if (count > 0) {
                            bytesRead.addAndGet(count);
                        }
                        return count;
                    }
                };
            }
        });
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(1024 * 1024 + 1, bytesRead.get());
        server.verify();
    }

    @Test
    void doesNotReadErrorResponseBody() {
        AtomicInteger bodyReads = new AtomicInteger();
        server.expect(requestTo(URL)).andRespond(request ->
                new MockClientHttpResponse(new byte[2 * 1024 * 1024], HttpStatus.BAD_GATEWAY) {
                    @Override
                    public InputStream getBody() throws IOException {
                        bodyReads.incrementAndGet();
                        return super.getBody();
                    }

                    @Override
                    public void close() {
                    }
                });
        assertThrows(DependencyUnavailableException.class, client::listActivities);
        assertEquals(0, bodyReads.get());
        server.verify();
    }

    @Test
    void acceptsResponseExactlyAtLimit() {
        String prefix = "[{\"title\":\"";
        String suffix = "\"}]";
        String response = prefix + "a".repeat(1024 * 1024 - prefix.length() - suffix.length()) + suffix;
        server.expect(requestTo(URL)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertEquals(1, client.listActivities().size());
        server.verify();
    }
}
