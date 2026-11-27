package com.jrobertgardzinski;

import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;
import io.micronaut.context.annotation.Requires;

/**
 * Hands each text the outbox let out after its commit ({@link OutboxSmsCodeChannel}) to
 * microservice-sms. The payload is already the sms service's wire body ({@code {to, subject, body}}),
 * so nothing is read here.
 *
 * <p>Best effort, as the direct send always was: a text the sms service does not take is logged by
 * {@link HttpSmsGateway} and dropped, and the offset moves on. A sign-in code lives a few minutes, so
 * a retry that lands later would deliver a code that no longer works; the user asks for a new one.
 */
@KafkaListener(groupId = "security-sms", offsetReset = OffsetReset.EARLIEST)
@Requires(notEnv = "test")
class SmsRequestListener {

    private final HttpSmsGateway gateway;

    SmsRequestListener(HttpSmsGateway gateway) {
        this.gateway = gateway;
    }

    @Topic(OutboxSmsCodeChannel.TOPIC)
    void send(String payload) {
        gateway.send(payload);
    }
}
