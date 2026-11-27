package com.jrobertgardzinski.security.application.feature.session;

import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionRefreshRequest;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;
import com.jrobertgardzinski.security.domain.vo.token.expiration.AccessTokenExpiration;
import com.jrobertgardzinski.security.domain.vo.token.expiration.RefreshTokenExpiration;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.security.orchestration.session.RefreshSession;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

public class SessionSteps {

    private static final RefreshToken TOKEN = new RefreshToken("refresh-token");
    private static final SessionTokensConfig CONFIG = new SessionTokensConfig(
            new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1));

    private final Clock clock = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeSessionRepository authorizationData = new FakeSessionRepository(clock);
    private final OrchestrationRunner runner = new OrchestrationRunner(new FakeTransactions());
    private final RefreshSession refreshSession = new RefreshSession(authorizationData, clock, CONFIG, com.jrobertgardzinski.security.domain.AccessTokenMintPort.RANDOM,
            java.time.Duration.ofDays(30));

    private Email email;
    private RefreshSession.Result result;

    @Given("a registered USER {string}")
    public void aRegisteredUser(String email) {
        this.email = Email.of(email);
    }

    @Given("the USER has an active session")
    public void theUserHasAnActiveSession() {
        authorizationData.store(sessionExpiringAt(LocalDateTime.now(clock).plusHours(1)));
    }

    @Given("the USER'S session has expired")
    public void theUsersSessionHasExpired() {
        authorizationData.store(sessionExpiringAt(LocalDateTime.now(clock).minusHours(1)));
    }

    @Given("the USER has no session")
    public void theUserHasNoSession() {
        // nothing stored — findByRefreshToken will return empty
    }

    @When("the USER REFRESHES the session")
    public void theUserRefreshesTheSession() {
        result = runner.run(refreshSession, new RefreshSession.Input(new SessionRefreshRequest(TOKEN)));
    }

    @Then("a fresh session is returned")
    public void aFreshSessionIsReturned() {
        assertInstanceOf(RefreshSession.Result.Refreshed.class, result);
    }

    @Then("the REFRESH is rejected because the session has expired")
    public void rejectedAsExpired() {
        assertInstanceOf(RefreshSession.Result.Expired.class, result);
    }

    @Then("the REFRESH is rejected because there is no session to REFRESH")
    public void rejectedAsNotFound() {
        assertInstanceOf(RefreshSession.Result.NotFound.class, result);
    }

    private SessionTokens sessionExpiringAt(LocalDateTime refreshExpiry) {
        return new SessionTokens(
                email,
                TOKEN,
                AccessToken.random(),
                new RefreshTokenExpiration(refreshExpiry),
                AccessTokenExpiration.validInHours(new AccessTokenValidityInHours(1), clock));
    }
}
