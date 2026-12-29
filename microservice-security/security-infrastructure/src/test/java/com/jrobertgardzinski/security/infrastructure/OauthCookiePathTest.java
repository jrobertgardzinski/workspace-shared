package com.jrobertgardzinski.security.infrastructure;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** A browser returns a cookie only under its path, so the path has to be the callback's as the browser sees it. */
@Epic("Federated sign-in")
@Feature("State cookie")
class OauthCookiePathTest {

    @Test
    @DisplayName("called directly, the state cookie belongs to /oauth")
    void by_default() {
        assertTrue(startSetsCookie(Map.of()).contains("Path=/oauth;"));
    }

    @Test
    @DisplayName("behind a gateway that adds a prefix, it belongs to the prefixed path")
    void behind_a_gateway() {
        assertTrue(startSetsCookie(Map.of("security.oauth.cookie.path", "/api/oauth")).contains("Path=/api/oauth;"));
    }

    private static String startSetsCookie(Map<String, Object> deployment) {
        Map<String, Object> properties = new HashMap<>(Map.of(
                "security.oauth.providers.fake.issuer", "http://idp.example",
                "security.oauth.providers.fake.authorize-url", "http://idp.example/authorize",
                "security.oauth.providers.fake.token-url", "http://idp.example/token",
                "security.oauth.providers.fake.client-id", "test-client",
                "security.oauth.providers.fake.client-secret", "test-secret",
                "security.oauth.providers.fake.redirect-uri", "http://security.example/oauth/callback"));
        properties.putAll(deployment);
        DefaultHttpClientConfiguration noRedirects = new DefaultHttpClientConfiguration();
        noRedirects.setFollowRedirects(false);
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties, "test");
             HttpClient client = server.getApplicationContext()
                     .createBean(HttpClient.class, server.getURL(), noRedirects)) {
            HttpResponse<?> redirect = client.toBlocking().exchange(HttpRequest.GET("/oauth/fake/start"));
            return redirect.getHeaders().get("Set-Cookie") + ";";
        }
    }
}
