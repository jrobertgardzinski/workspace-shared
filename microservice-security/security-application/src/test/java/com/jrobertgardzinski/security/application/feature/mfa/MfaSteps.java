package com.jrobertgardzinski.security.application.feature.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.usecase.mfa.CapturingCodeChannel;
import com.jrobertgardzinski.security.domain.repository.FakeAuthenticationBlockRepository;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeRejectedAuthenticationRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.usecase.mfa.FakeEnrolmentChallengeRepository;
import com.jrobertgardzinski.security.usecase.mfa.FakePendingAuthenticationRepository;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.config.bruteforce.BruteForceConfig;
import com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.AuthenticationRequest;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.orchestration.authentication.Authentication;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.application.feature.support.SignIns;
import com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.CodeFactor;
import com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Application-level glue for {@code mfa.feature}: the chain use cases driven directly. An e-mail
 * factor is enrolled over a capturing code channel (so the "mailed" code can be read back), then a
 * sign-in is walked from the password step through the factor step to a session. The identity
 * hasher and code hasher are transparent test doubles — the crypto is tested elsewhere; here the
 * chain's behaviour is under test.
 */
public class MfaSteps {

    private static final String PASSWORD = "StrongPassword1!";
    private static final Source SOURCE = Source.of(IpAddress.of("192.168.0.1"));
    private static final SessionTokensConfig SESSION_TOKENS_CONFIG =
            new SessionTokensConfig(new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1));

    private final Clock clock = Clock.fixed(Instant.parse("2026-07-05T10:00:00Z"), ZoneOffset.UTC);
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    private final FakeUserRepository users = new FakeUserRepository();
    private final FakeSessionRepository sessions = new FakeSessionRepository(clock);
    private final FakeRejectedAuthenticationRepository rejections = new FakeRejectedAuthenticationRepository();
    private final FakeAuthenticationBlockRepository blocks = new FakeAuthenticationBlockRepository();
    private final FakeEnrolledFactorRepository enrolledFactors = new FakeEnrolledFactorRepository();
    private final FakePendingAuthenticationRepository pendingRepository = new FakePendingAuthenticationRepository();
    private final FakeEnrolmentChallengeRepository enrolmentStore = new FakeEnrolmentChallengeRepository();
    private final CapturingCodeChannel emailChannel = new CapturingCodeChannel(FactorType.EMAIL_CODE);

    private final FactorRegistry registry = new FactorRegistry(List.of(
            new CodeFactor(emailChannel, raw -> "hash:" + raw, ChallengeCodeConfig.withDefaults(), clock)));
    /** The scenarios enrol past the gate: the seeding step grants itself the step-up it asks for. */
    private final com.jrobertgardzinski.security.application.OneShotElevations elevations =
            new com.jrobertgardzinski.security.application.OneShotElevations();
    private final EnrolFactor enrolFactor = new EnrolFactor(registry, enrolmentStore, elevations);
    private final com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment confirmEnrolment =
            new com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment(registry, enrolledFactors, enrolmentStore);
    private final com.jrobertgardzinski.security.usecase.mfa.MfaChain mfaChain =
            new com.jrobertgardzinski.security.usecase.mfa.MfaChain(registry, ChallengeCodeConfig.withDefaults(),
                    enrolledFactors, raw -> "hash:" + raw, clock, 10);
    private final com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes mintRecoveryCodes =
            new com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes(
                    enrolledFactors, raw -> "hash:" + raw,
                    com.jrobertgardzinski.security.config.mfa.RecoveryCodeConfig.withDefaults());

    private final OrchestrationRunner runner = new OrchestrationRunner(new FakeTransactions());

    private final SignIns useCases = SignIns.assemble(
            users, rejections, blocks, sessions,
            new com.jrobertgardzinski.security.usecase.password.VerifyPassword(users, hashAlgorithm),
            BruteForceConfig.builder().build(), SESSION_TOKENS_CONFIG, clock,
            () -> 5, AccessTokenMintPort.RANDOM,
            enrolledFactors,
            mfaChain,
            pendingRepository,
            new com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain(mfaChain, pendingRepository),
            // the scenarios drive the use cases with requests already built, past the window
            new com.jrobertgardzinski.security.usecase.throttle.SourceThrottle(0, java.time.Duration.ofMinutes(15), clock));
    private final Authentication authentication = useCases.authentication();
    private final ContinueAuthentication continueAuthentication = useCases.continueAuthentication();

    private String email;
    private Authentication.Result authResult;
    private ContinueAuthentication.Result factorResult;
    private List<String> generatedRecoveryCodes;
    private String spentRecoveryCode;

    @Given("a verified USER {string} with password {string}")
    public void aVerifiedUser(String email, String password) {
        this.email = email;
        users.save(new User(Email.of(email), hashAlgorithm.hash(PlaintextPassword.of(password))));
        users.markVerified(Email.of(email));
    }

    @Given("the USER has enrolled the e-mail FACTOR")
    public void enrolledEmailFactor() {
        elevations.elevate("seed", com.jrobertgardzinski.security.domain.vo.StepUpAction.ENROL_FACTOR);
        runner.run(enrolFactor, new EnrolFactor.Input(
                () -> new Caller(Email.of(email)), () -> new AccessToken("seed"), () -> FactorType.EMAIL_CODE, Optional.of(email)));
        com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment.Result result =
                runner.run(confirmEnrolment, new com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment.Input(
                        () -> new Caller(Email.of(email)), () -> FactorType.EMAIL_CODE, Optional.of(mailedCode())));
        assertInstanceOf(com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment.Result.Enrolled.class, result,
                "failed to seed the e-mail factor");
    }

    @Given("the USER has AUTHENTICATED the password step")
    public void authenticatedPasswordStep() {
        authenticateWithPassword();
        assertInstanceOf(Authentication.Result.MfaRequired.class, authResult, "the password step did not reach MFA");
    }

    @When("the USER AUTHENTICATES with the correct password")
    public void authenticateWithPassword() {
        authResult = runner.run(authentication, new Authentication.Input(
                () -> SOURCE, () -> Email.of(email), () -> PlaintextPassword.of(PASSWORD)));
    }

    @When("the USER submits the mailed CODE")
    public void submitMailedCode() {
        factorResult = runner.run(continueAuthentication, new ContinueAuthentication.Input(Optional.of(ticket()), Optional.of(mailedCode()), () -> SOURCE.ipAddress()));
    }

    @When("the USER submits a wrong CODE")
    public void submitWrongCode() {
        factorResult = runner.run(continueAuthentication, new ContinueAuthentication.Input(Optional.of(ticket()), Optional.of("000000"), () -> SOURCE.ipAddress()));
    }

    @Given("the USER has GENERATED RECOVERY CODES")
    public void generatedRecoveryCodes() {
        generatedRecoveryCodes = mintRecoveryCodes.execute(Email.of(email));
    }

    @When("the USER submits a RECOVERY CODE instead of the mailed CODE")
    public void submitRecoveryCode() {
        spentRecoveryCode = generatedRecoveryCodes.get(0);
        factorResult = runner.run(continueAuthentication, new ContinueAuthentication.Input(Optional.of(ticket()), Optional.of(spentRecoveryCode), () -> SOURCE.ipAddress()));
    }

    @Given("the USER has signed in with a RECOVERY CODE once already")
    public void signedInWithRecoveryCodeOnce() {
        authenticatedPasswordStep();
        submitRecoveryCode();
        assertInstanceOf(ContinueAuthentication.Result.Completed.class, factorResult,
                "the first recovery-code sign-in should have succeeded");
    }

    @When("the USER submits the same RECOVERY CODE again")
    public void submitSameRecoveryCodeAgain() {
        factorResult = runner.run(continueAuthentication, new ContinueAuthentication.Input(Optional.of(ticket()), Optional.of(spentRecoveryCode), () -> SOURCE.ipAddress()));
    }

    @Then("a FACTOR CODE is required, not a session")
    public void aFactorCodeIsRequired() {
        assertInstanceOf(Authentication.Result.MfaRequired.class, authResult);
    }

    @Then("the USER is signed in")
    public void userIsSignedIn() {
        assertInstanceOf(ContinueAuthentication.Result.Completed.class, factorResult);
    }

    @Then("the sign-in is refused and a session is not issued")
    public void signInRefused() {
        assertInstanceOf(ContinueAuthentication.Result.WrongProof.class, factorResult);
    }

    private String ticket() {
        return ((Authentication.Result.MfaRequired) authResult).ticket();
    }

    private String mailedCode() {
        return emailChannel.lastCodeFor(email);
    }
}
