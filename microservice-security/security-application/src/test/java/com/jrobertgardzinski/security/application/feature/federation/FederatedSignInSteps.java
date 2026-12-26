package com.jrobertgardzinski.security.application.feature.federation;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.ProviderIdentity;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionFamily;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.orchestration.federation.FederatedSignIn;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.time.Clock;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Application-level glue for {@code federated-sign-in.feature}: the {@link FederatedSignIn} use
 * case driven directly, with the OAuth dance already behind us — the scenarios start from what
 * the provider asserted (a {@link ProviderIdentity}), which is exactly the use case's boundary.
 */
public class FederatedSignInSteps {

    private final FakeUserRepository users = new FakeUserRepository();
    private final FakeSessionRepository sessions = new FakeSessionRepository(Clock.systemUTC());
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    // a real e-mail factor over a capturing channel, so a scenario can enrol one and prove the
    // federated sign-in then owes it
    private final com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository enrolledFactors =
            new com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository();
    private final com.jrobertgardzinski.security.usecase.mfa.CapturingCodeChannel emailChannel =
            new com.jrobertgardzinski.security.usecase.mfa.CapturingCodeChannel(
                    com.jrobertgardzinski.security.domain.vo.FactorType.EMAIL_CODE);
    private final com.jrobertgardzinski.security.usecase.mfa.FactorRegistry registry =
            new com.jrobertgardzinski.security.usecase.mfa.FactorRegistry(java.util.List.of(
                    new com.jrobertgardzinski.security.usecase.mfa.CodeFactor(emailChannel, raw -> "h:" + raw,
                            com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig.withDefaults(), Clock.systemUTC())));
    private final com.jrobertgardzinski.security.usecase.mfa.FakeEnrolmentChallengeRepository enrolmentStore =
            new com.jrobertgardzinski.security.usecase.mfa.FakeEnrolmentChallengeRepository();
    private final com.jrobertgardzinski.orchestration.OrchestrationRunner runner =
            new com.jrobertgardzinski.orchestration.OrchestrationRunner(
                    new com.jrobertgardzinski.orchestration.test.database.FakeTransactions());
    /** The seeding step enrols past the gate: it grants itself the step-up the gate asks for. */
    private final com.jrobertgardzinski.security.application.OneShotElevations elevations =
            new com.jrobertgardzinski.security.application.OneShotElevations();
    private final com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor enrolFactor =
            new com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor(
                    registry, enrolmentStore, elevations);
    private final com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment confirmEnrolment =
            new com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment(registry, enrolledFactors, enrolmentStore);
    private final FederatedSignIn federatedSignIn = new FederatedSignIn(
            users, sessions, hashAlgorithm,
            new SessionTokensConfig(new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1)),
            Clock.systemUTC(), AccessTokenMintPort.RANDOM, enrolledFactors,
            new com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain(
                    new com.jrobertgardzinski.security.usecase.mfa.MfaChain(registry,
                            com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig.withDefaults(),
                            new com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository(),
                            raw -> "hash:" + raw, Clock.systemUTC(), 10),
                    new com.jrobertgardzinski.security.usecase.mfa.FakePendingAuthenticationRepository()));

    private FederatedSignIn.Result result;

    @io.cucumber.java.en.Given("the ACCOUNT {string} has enrolled an e-mail FACTOR")
    public void hasEnrolledFactor(String email) {
        elevations.elevate("seed", com.jrobertgardzinski.security.domain.vo.StepUpAction.ENROL_FACTOR);
        runner.run(enrolFactor, new com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor.Input(
                () -> new Caller(Email.of(email)), () -> new AccessToken("seed"),
                () -> com.jrobertgardzinski.security.domain.vo.FactorType.EMAIL_CODE, Optional.of(email)));
        runner.run(confirmEnrolment, new com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment.Input(
                () -> new Caller(Email.of(email)), () -> com.jrobertgardzinski.security.domain.vo.FactorType.EMAIL_CODE,
                Optional.of(emailChannel.lastCodeFor(email))));
    }

    @io.cucumber.java.en.Then("the SIGN IN needs a further FACTOR")
    public void needsAFurtherFactor() {
        assertInstanceOf(FederatedSignIn.Result.MfaRequired.class, result);
    }

    @Given("a local ACCOUNT {string} with a verified email and the password {string}")
    public void aVerifiedLocalAccount(String email, String password) {
        users.save(new User(Email.of(email), hashAlgorithm.hash(PlaintextPassword.of(password))));
        users.markVerified(Email.of(email));
    }

    @Given("a local ACCOUNT {string} with an unverified email and the password {string}")
    public void anUnverifiedLocalAccount(String email, String password) {
        users.save(new User(Email.of(email), hashAlgorithm.hash(PlaintextPassword.of(password))));
    }

    @Given("a DELETION is running for {string}")
    public void aDeletionIsRunning(String email) {
        users.markPendingDeletion(Email.of(email));
    }

    @Then("the ACCOUNT {string} is still unverified")
    public void stillUnverified(String email) {
        assertFalse(users.isVerified(Email.of(email)),
                "a refused sign-in must not mark the address verified");
    }

    @Then("no PROVIDER identity is linked to {string}")
    public void noIdentityLinked(String email) {
        // the whole point of the ordering: claimByEmail WRITES (password wiped, sessions revoked,
        // address verified, identity linked) and used to run BEFORE the pending-deletion check, so
        // an account on its way out got a provider identity welded onto it while sign-in was refused
        assertEquals(0, users.countLinksOf(Email.of(email)),
                "a refused sign-in must leave no provider identity behind");
    }

    @Given("the ACCOUNT {string} holds an active session")
    public void anActiveSession(String email) {
        sessions.create(SessionTokens.createFor(Email.of(email),
                new SessionTokensConfig(new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1)),
                Clock.systemUTC(), com.jrobertgardzinski.security.domain.AccessTokenMintPort.RANDOM),
                SessionFamily.start());
        assertFalse(sessions.listActiveSessions(Email.of(email)).isEmpty(), "failed to seed a session");
    }

    /** The account as it stood after the FIRST contact — what "not a twin" is measured against. */
    private com.jrobertgardzinski.identity.UserId accountBefore;

    @Given("the USER already SIGNED IN with a PROVIDER identity vouching for {string}")
    public void alreadySignedInWith(String email) {
        signIn(email, true);
        assertInstanceOf(FederatedSignIn.Result.SignedIn.class, result, "failed to seed the first sign-in");
        accountBefore = users.findBy(Email.of(email)).orElseThrow().id();
    }

    @When("the USER SIGNS IN with a PROVIDER identity vouching for {string}")
    public void signsInVouched(String email) {
        signIn(email, true);
    }

    @When("the USER SIGNS IN with a PROVIDER identity NOT vouching for {string}")
    public void signsInUnvouched(String email) {
        signIn(email, false);
    }

    @Then("the USER is SIGNED IN")
    public void isSignedIn() {
        assertInstanceOf(FederatedSignIn.Result.SignedIn.class, result);
    }

    @Then("the SIGN IN is refused")
    public void isRefused() {
        org.junit.jupiter.api.Assertions.assertTrue(
                result instanceof FederatedSignIn.Result.EmailNotVouched
                        || result instanceof FederatedSignIn.Result.AccountClosing,
                "expected a refusal, got " + result);
    }

    @Then("the ACCOUNT {string} exists, verified from birth")
    public void accountExistsVerified(String email) {
        assertTrue(users.findBy(Email.of(email)).isPresent(), "the account was not created");
        assertTrue(users.isVerified(Email.of(email)),
                "the provider's word replaces our mail loop — the account must be born verified");
    }

    /**
     * The twin check, in the scenario that is about twins.
     *
     * <p>It used to live inside the step above — which belongs to a DIFFERENT example, and which
     * performed a second sign-in of its own to have something to compare. So the scenario named
     * "not a twin" asserted only that somebody was signed in, and the assertion that gave it its
     * name ran somewhere else, on data that step had made up.
     */
    @Then("the ACCOUNT {string} is the one that already existed")
    public void theSameAccountAsBefore(String email) {
        assertNotNull(accountBefore, "nothing was signed in before this — the example is misread");
        assertEquals(accountBefore, users.findBy(Email.of(email)).orElseThrow().id(),
                "a repeat sign-in must reuse the account, not mint a twin: the address answers with"
                        + " a different account than it did a moment ago");
    }

    @Then("no ACCOUNT {string} exists")
    public void noAccountExists(String email) {
        assertTrue(users.findBy(Email.of(email)).isEmpty());
    }

    @Then("the password {string} still opens the ACCOUNT {string}")
    public void passwordStillWorks(String password, String email) {
        HashedPassword stored = users.findBy(Email.of(email)).orElseThrow().passwordHash();
        assertTrue(hashAlgorithm.verify(stored, PlaintextPassword.of(password)),
                "auto-linking must not touch the existing password");
    }

    @Then("the password {string} no longer opens the ACCOUNT {string}")
    public void passwordDied(String password, String email) {
        HashedPassword stored = users.findBy(Email.of(email)).orElseThrow().passwordHash();
        assertFalse(hashAlgorithm.verify(stored, PlaintextPassword.of(password)),
                "the squatter's unproven password must die with the takeover");
        assertNotEquals(password, stored.value(), "the replacement must be a fresh secret");
    }

    @Then("every previous session of {string} is revoked")
    public void sessionsRevoked(String email) {
        // the takeover revoked everything, then the sign-in itself opened exactly one new session
        assertEquals(1, sessions.listActiveSessions(Email.of(email)).size(),
                "only the takeover's own session may survive");
    }

    private void signIn(String email, boolean vouched) {
        result = runner.run(federatedSignIn, new FederatedSignIn.Input(
                () -> new ProviderIdentity("stub", "sub-" + email, Email.of(email), vouched),
                () -> com.jrobertgardzinski.security.domain.vo.Source.of(
                        com.jrobertgardzinski.security.domain.vo.IpAddress.of("203.0.113.9"))));
    }
}
