package com.jrobertgardzinski.security.infrastructure;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Trusted proxies named by their network, the only stable name a Kubernetes pod has. */
@Epic("Throttling")
@Feature("Trusted proxy")
class TrustedProxyNetworkTest {

    private EmbeddedServer server;
    private BlockingHttpClient client;

    @BeforeEach
    void start() {
        server = ApplicationContext.run(EmbeddedServer.class,
                Map.of("security.trusted-proxies", List.of("127.0.0.0/8", "::1/128", "10.42.0.0/16"),
                        "security.registration.max-per-window", 1),
                "test");
        client = server.getApplicationContext().createBean(HttpClient.class, server.getURL()).toBlocking();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    @DisplayName("any address of the network is one of our hops, so the visitor before it is the source")
    void every_pod_of_the_network_is_trusted() {
        assertEquals(HttpStatus.CREATED, register("alice@example.com", "9.9.9.9, 10.42.3.7"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, register("bob@example.com", "9.9.9.9, 10.42.255.255"));
        assertEquals(HttpStatus.CREATED, register("carol@example.com", "8.8.8.8, 10.42.3.7"));
    }

    @Test
    @DisplayName("the first address past the network is a stranger, and the source is the stranger")
    void the_network_ends_where_its_prefix_says() {
        assertEquals(HttpStatus.CREATED, register("dave@example.com", "9.9.9.9, 10.43.0.0"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, register("erin@example.com", "8.8.8.8, 10.43.0.0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.42.0.0/33", "10.42.0.0/-1", "10.42.0.0/", "10.42.0.0/sixteen", "ingress.local"})
    @DisplayName("an entry that means nothing refuses the start instead of trusting nobody quietly")
    void a_malformed_entry_is_refused(String entry) {
        RuntimeException refused = assertThrows(RuntimeException.class, () -> ApplicationContext
                .run(EmbeddedServer.class, Map.of("security.trusted-proxies", entry), "test").close());
        assertTrue(said(refused).contains(
                "security.trusted-proxies: '" + entry + "' is neither an address nor a CIDR block"), said(refused));
    }

    /** Every message down to the cause: the framework wraps what the resolver said. */
    private static String said(Throwable refused) {
        StringBuilder all = new StringBuilder();
        for (Throwable cause = refused; cause != null; cause = cause.getCause()) {
            all.append(cause.getMessage()).append('\n');
        }
        return all.toString();
    }

    private HttpStatus register(String email, String forwardedFor) {
        HttpRequest<?> request = HttpRequest.POST("/register", Map.of("email", email, "password", "StrongPassword1!"))
                .header("X-Forwarded-For", forwardedFor);
        try {
            return client.exchange(request, Map.class).getStatus();
        } catch (HttpClientResponseException e) {
            return e.getStatus();
        }
    }
}
