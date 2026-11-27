package com.jrobertgardzinski;

import com.sun.net.httpserver.HttpServer;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * The text's two halves: the channel puts it on the outbox inside the transaction, and the gateway
 * hands the same body to microservice-sms after the commit.
 */
class SmsDeliveryTest {

    private record Appended(String topic, String key, String payload) {
    }

    private record Received(String path, String apiKey, String body) {
    }

    private final JsonMapper json = JsonMapper.createDefault();
    private final List<Appended> outbox = new ArrayList<>();
    private final List<Received> received = new ArrayList<>();
    private HttpServer sms;

    @AfterEach
    void stopSms() {
        if (sms != null) {
            sms.stop(0);
        }
    }

    @Test
    @DisplayName("the code goes on the outbox as the sms service's request, keyed by the number, and nothing is sent yet")
    void the_code_goes_on_the_outbox() throws IOException {
        OutboxSmsCodeChannel channel = new OutboxSmsCodeChannel(
                (topic, key, payload) -> outbox.add(new Appended(topic, key, payload)), json);

        channel.sendCode("+48 555 \"123\"", "654321");

        assertThat(outbox).singleElement().satisfies(appended -> {
            assertThat(appended.topic()).isEqualTo("sms-requests");
            assertThat(appended.key()).isEqualTo("+48 555 \"123\"");
            assertThat(json.readValue(appended.payload(), Map.class)).isEqualTo(Map.of(
                    "to", "+48 555 \"123\"",
                    "subject", "Sign-in code",
                    "body", "Your sign-in code is 654321"));
        });
    }

    @Test
    @DisplayName("the gateway posts the body as it came to /send, with the api key when there is one")
    void the_gateway_posts_the_body() throws IOException {
        int port = startSms(202);
        HttpSmsGateway gateway = new HttpSmsGateway("http://localhost:" + port, "key-1");

        gateway.send("{\"to\":\"+48555123456\",\"subject\":\"Sign-in code\",\"body\":\"Your sign-in code is 1\"}");

        assertThat(received).containsExactly(new Received(
                "/send", "key-1", "{\"to\":\"+48555123456\",\"subject\":\"Sign-in code\",\"body\":\"Your sign-in code is 1\"}"));
    }

    @Test
    @DisplayName("a refusal or a service that is down is logged, not thrown: the listener moves on")
    void a_refusal_is_not_thrown() throws IOException {
        int port = startSms(500);
        assertThatNoException().isThrownBy(() -> new HttpSmsGateway("http://localhost:" + port, "").send("{}"));

        sms.stop(0);
        sms = null;
        assertThatNoException().isThrownBy(() -> new HttpSmsGateway("http://localhost:" + port, "").send("{}"));
    }

    private int startSms(int status) throws IOException {
        sms = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        sms.createContext("/", exchange -> {
            received.add(new Received(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("X-Api-Key"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        sms.start();
        return sms.getAddress().getPort();
    }
}
