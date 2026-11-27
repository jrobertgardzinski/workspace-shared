package com.jrobertgardzinski;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * microservice-sms, the standalone SMS channel the paddock also uses, over its wire contract
 * {@code POST /send {to, subject, body}}. Called after a commit, by {@link SmsRequestListener},
 * never from inside a transaction.
 */
@Singleton
@Requires(notEnv = "test")
class HttpSmsGateway {

    private static final Logger LOG = LoggerFactory.getLogger(HttpSmsGateway.class);

    /**
     * A hanging provider must not park the listener. Both timeouts are deliberate and short: the
     * fallback — "no code arrived, try again" — is far better than a consumer thread parked until
     * the socket gives up on its own, which for a default {@link HttpClient} is never.
     */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    private final String smsUrl;
    private final String apiKey;

    HttpSmsGateway(@Value("${security.sms.url:`http://localhost:8088`}") String smsUrl,
                   @Value("${security.sms.api-key:}") String apiKey) {
        this.smsUrl = smsUrl;
        this.apiKey = apiKey;
    }

    /** {@code body} is the sms service's JSON request, rendered by {@link OutboxSmsCodeChannel}. */
    void send(String body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(smsUrl + "/send"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (!apiKey.isBlank()) {
                request.header("X-Api-Key", apiKey);
            }
            HttpResponse<Void> response = http.send(request.build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() >= 300) {
                // the status was discarded along with the body once, so a channel that had been
                // refusing every message for weeks would have looked exactly like one that worked
                LOG.warn("the SMS channel refused the code with HTTP {}", response.statusCode());
            }
        } catch (Exception smsDown) {
            // best-effort: a failed send leaves the user without a code to enter — they retry
            LOG.warn("the SMS channel did not accept the code: {}", smsDown.toString());
            if (smsDown instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
