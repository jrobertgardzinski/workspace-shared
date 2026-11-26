package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.CapturingPasswordResetNotifier;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.orchestration.passwordreset.PasswordResetNotifier;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A reset link is remembered and mailed together, or not at all.
 *
 * <p>Nothing on the way marks the request as a unit of work any more: {@code RequestPasswordReset}
 * is an {@code AllOrNothing}, so the orchestration runner opens its transaction, and this is the
 * test that the kind keeps its promise. The scenario writes the pending reset FIRST and mails the
 * link second, so a mail that cannot be written must take the pending reset back with it. A real
 * rollback of a real table, so only PostgreSQL can settle it.
 *
 * <p>Checked by mutation on 2026-11-25: with the mark removed from the controller method this went
 * red, the pending reset stayed behind. Checked again on 2026-11-26, after the mark gave way to the
 * runner: with the scenario made a {@code StepByStep} (no transaction around it) it goes red.
 */
@Testcontainers(disabledWithoutDocker = true)
class ResetRequestAtomicityTest {

    private static final String ADDRESS = "atomic-reset@example.com";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18-alpine");

    static EmbeddedServer server;
    static BlockingHttpClient client;

    @BeforeAll
    static void startServer() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "datasources.default.url", POSTGRES.getJdbcUrl(),
                "datasources.default.username", POSTGRES.getUsername(),
                "datasources.default.password", POSTGRES.getPassword(),
                "datasources.default.driver-class-name", "org.postgresql.Driver",
                "datasources.default.dialect", "POSTGRES",
                "flyway.datasources.default.enabled", true,
                "test.reset-mail.fails", true), "test");
        client = server.getApplicationContext()
                .createBean(HttpClient.class, server.getURL()).toBlocking();
    }

    @AfterAll
    static void stopServer() {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @Test
    @DisplayName("a reset request whose mail fails leaves no pending reset behind")
    void the_pending_reset_and_its_mail_commit_together() {
        client.exchange(HttpRequest.POST("/register", Map.of(
                "email", ADDRESS, "password", "StrongPassword1!")));

        assertThatThrownBy(() -> client.exchange(HttpRequest.POST("/reset-password/request", Map.of(
                "email", ADDRESS))))
                .as("the mail could not be written, so the request did not succeed")
                .isInstanceOf(HttpClientResponseException.class)
                .satisfies(refused -> assertThat(((HttpClientResponseException) refused).getStatus().getCode())
                        .as("and it failed for THIS reason: a 202 would mean the request never"
                                + " reached the mail at all, and the test would prove nothing")
                        .isEqualTo(500));

        PasswordResetJdbcRepository resets =
                server.getApplicationContext().getBean(PasswordResetJdbcRepository.class);

        assertThat(resets.findById(ADDRESS))
                .as("a pending reset nobody was mailed is a live token for the account that its"
                        + " owner does not know exists")
                .isEmpty();
    }
}

/** The one half of the pair a test can make fail: appending the mail. */
@Singleton
@Requires(property = "test.reset-mail.fails", value = "true")
@Replaces(CapturingPasswordResetNotifier.class)
class ExplodingPasswordResetNotifier implements PasswordResetNotifier {

    @Override
    public void sendResetLink(Email email, PasswordResetToken token) {
        throw new IllegalStateException("the outbox is unreachable");
    }
}
