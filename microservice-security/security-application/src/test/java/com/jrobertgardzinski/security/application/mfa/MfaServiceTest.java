package com.jrobertgardzinski.security.application.mfa;

import com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.OneShotElevations;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig;
import com.jrobertgardzinski.security.config.mfa.MfaPolicy;
import com.jrobertgardzinski.security.config.mfa.RecoveryCodeConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.CapturingCodeChannel;
import com.jrobertgardzinski.security.usecase.mfa.CodeFactor;
import com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment;
import com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import com.jrobertgardzinski.security.usecase.mfa.FakeEnrolmentChallengeRepository;
import com.jrobertgardzinski.security.orchestration.mfa.GenerateRecoveryCodes;
import com.jrobertgardzinski.security.orchestration.mfa.RemoveFactor;
import com.jrobertgardzinski.security.orchestration.mfa.ListFactors;
import com.jrobertgardzinski.security.orchestration.mfa.CountUnusedRecoveryCodes;
import com.jrobertgardzinski.security.usecase.mfa.MfaCompliance;
import com.jrobertgardzinski.security.usecase.mfa.TotpFactor;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is the order of
 * the gates in front of a change to the caller's factors, and that a request which could never
 * succeed does not cost the one-shot elevation.
 */
class MfaServiceTest {

    private static final String OWNER = "owner@example.com";
    private static final String PASSWORD = "StrongPassword1!";
    private static final String ACCESS_TOKEN = "the-access-token";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    private final FakeEnrolledFactorRepository enrolledFactors = new FakeEnrolledFactorRepository();
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    private final CapturingCodeChannel mailbox = new CapturingCodeChannel(FactorType.EMAIL_CODE);
    private final OneShotElevations elevations = new OneShotElevations();

    // this deployment offers the e-mail code and TOTP; nobody serves SMS
    private final FactorRegistry registry = new FactorRegistry(List.of(
            new CodeFactor(mailbox, raw -> "hash:" + raw, ChallengeCodeConfig.withDefaults(), clock),
            new TotpFactor(clock, "Security", (enrolment, step) -> true)));
    private final FakeEnrolmentChallengeRepository enrolmentStore = new FakeEnrolmentChallengeRepository();

    private final MfaService service = new MfaService(
            new OrchestrationRunner(new FakeTransactions()),
            new ListFactors(enrolledFactors, registry),
            new EnrolFactor(registry, enrolmentStore, elevations),
            new ConfirmEnrolment(registry, enrolledFactors, enrolmentStore),
            new RemoveFactor(
                    users, enrolledFactors,
                    new MfaCompliance(enrolledFactors, users, MfaPolicy.withDefaults(), Set.of()),
                    elevations),
            new GenerateRecoveryCodes(
                    new MintRecoveryCodes(enrolledFactors, raw -> "hash:" + raw, RecoveryCodeConfig.withDefaults()),
                    elevations),
            new CountUnusedRecoveryCodes(enrolledFactors));

    private void theOwnerExists() {
        users.save(new User(Email.of(OWNER), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
    }

    private void theOwnerHasEnrolledTheEmailFactor() {
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);
        service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.empty());
        assertInstanceOf(
                ConfirmEnrolment.Result.Enrolled.class,
                service.confirmEnrolment(OWNER, "EMAIL_CODE", Optional.of(mailbox.lastCodeFor(OWNER))));
    }

    @Test
    void the_list_says_what_the_caller_has_and_what_the_deployment_offers() {
        theOwnerExists();
        theOwnerHasEnrolledTheEmailFactor();

        ListFactors.Result.Factors factors = factorsOf(OWNER);

        assertEquals(
                List.of(FactorType.EMAIL_CODE),
                factors.enrolled().stream().map(EnrolledFactor::type).toList());
        assertEquals(Set.of(FactorType.EMAIL_CODE, FactorType.TOTP), factors.offered());
    }

    @Test
    void enrolling_needs_a_fresh_elevation_and_spends_it() {
        theOwnerExists();

        EnrolFactor.Result.StepUpRequired refused = assertInstanceOf(
                EnrolFactor.Result.StepUpRequired.class,
                service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.empty()));
        assertEquals(StepUpAction.ENROL_FACTOR, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);
        EnrolFactor.Result.Started codeSent = assertInstanceOf(
                EnrolFactor.Result.Started.class,
                service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.empty()));
        assertNull(codeSent.display(), "a code factor shows nothing: the code went by mail");

        // one-shot: the same token does not open the door twice
        assertInstanceOf(
                EnrolFactor.Result.StepUpRequired.class,
                service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.empty()));
    }

    @Test
    void a_request_without_a_bearer_token_has_not_stepped_up() {
        theOwnerExists();
        theOwnerHasEnrolledTheEmailFactor();

        assertInstanceOf(
                EnrolFactor.Result.StepUpRequired.class,
                service.startEnrolment(OWNER, Optional.empty(), "EMAIL_CODE", Optional.empty()));
        assertInstanceOf(
                RemoveFactor.Result.StepUpRequired.class,
                service.removeFactor(OWNER, Optional.empty(), "EMAIL_CODE"));
        assertInstanceOf(
                GenerateRecoveryCodes.Result.StepUpRequired.class,
                service.generateRecoveryCodes(OWNER, Optional.empty()));
    }

    @Test
    void the_code_of_the_email_factor_goes_to_the_callers_own_address_whatever_the_request_names() {
        theOwnerExists();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);

        service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.of("attacker@evil.com"));

        assertNotNull(mailbox.lastCodeFor(OWNER));
        assertNull(mailbox.lastCodeFor("attacker@evil.com"));
    }

    @Test
    void a_possession_factor_answers_with_what_to_show() {
        theOwnerExists();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);

        EnrolFactor.Result.Started ready = assertInstanceOf(
                EnrolFactor.Result.Started.class,
                service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "TOTP", Optional.empty()));

        assertTrue(ready.display().startsWith("otpauth://"), ready.display());
    }

    @Test
    void a_factor_type_that_cannot_be_enrolled_does_not_cost_the_elevation() {
        theOwnerExists();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);

        assertInstanceOf(
                EnrolFactor.Result.UnsupportedFactor.class,
                service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "SMS_CODE", Optional.empty()));
        assertInstanceOf(
                EnrolFactor.Result.UnreadableFactorType.class,
                service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "  ", Optional.empty()));

        // the elevation is still there for the corrected attempt
        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR));
    }

    @Test
    void only_the_right_code_enrols_and_only_what_was_started() {
        theOwnerExists();

        assertInstanceOf(
                ConfirmEnrolment.Result.NoPendingEnrolment.class,
                service.confirmEnrolment(OWNER, "EMAIL_CODE", Optional.of("000000")));

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);
        service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.empty());

        assertInstanceOf(
                ConfirmEnrolment.Result.WrongProof.class,
                service.confirmEnrolment(OWNER, "EMAIL_CODE", Optional.of("not-the-code")));
        assertInstanceOf(
                ConfirmEnrolment.Result.UnreadableFactorType.class,
                service.confirmEnrolment(OWNER, " ", Optional.of(mailbox.lastCodeFor(OWNER))));

        ConfirmEnrolment.Result.Enrolled enrolled = assertInstanceOf(
                ConfirmEnrolment.Result.Enrolled.class,
                service.confirmEnrolment(OWNER, "EMAIL_CODE", Optional.of(mailbox.lastCodeFor(OWNER))));
        assertEquals(FactorType.EMAIL_CODE, enrolled.type());
    }

    @Test
    void removal_needs_a_fresh_elevation_and_then_removes() {
        theOwnerExists();
        theOwnerHasEnrolledTheEmailFactor();

        RemoveFactor.Result.StepUpRequired refused = assertInstanceOf(
                RemoveFactor.Result.StepUpRequired.class,
                service.removeFactor(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE"));
        assertEquals(StepUpAction.REMOVE_FACTOR, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.REMOVE_FACTOR);
        assertInstanceOf(
                RemoveFactor.Result.Removed.class,
                service.removeFactor(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE"));

        assertEquals(List.of(), factorsOf(OWNER).enrolled());
    }

    @Test
    void a_removal_that_would_break_the_role_floor_is_refused_before_the_elevation_is_spent() {
        theOwnerExists();
        theOwnerHasEnrolledTheEmailFactor();
        // a MODERATOR owes two factors: the password and the one enrolled are exactly that
        users.setRoles(Email.of(OWNER), Set.of(Role.MODERATOR));
        elevations.elevate(ACCESS_TOKEN, StepUpAction.REMOVE_FACTOR);

        assertInstanceOf(
                RemoveFactor.Result.WouldBreakFloor.class,
                service.removeFactor(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE"));

        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.REMOVE_FACTOR));
        assertEquals(1, factorsOf(OWNER).enrolled().size());
    }

    @Test
    void a_blank_factor_type_is_not_removed_and_does_not_cost_the_elevation() {
        theOwnerExists();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.REMOVE_FACTOR);

        assertInstanceOf(
                RemoveFactor.Result.UnreadableFactorType.class,
                service.removeFactor(OWNER, Optional.of(ACCESS_TOKEN), " "));

        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.REMOVE_FACTOR));
    }

    @Test
    void recovery_codes_need_a_fresh_elevation_and_are_counted_afterwards() {
        theOwnerExists();

        GenerateRecoveryCodes.Result.StepUpRequired refused = assertInstanceOf(
                GenerateRecoveryCodes.Result.StepUpRequired.class,
                service.generateRecoveryCodes(OWNER, Optional.of(ACCESS_TOKEN)));
        assertEquals(StepUpAction.GENERATE_RECOVERY_CODES, refused.action());
        assertEquals(new CountUnusedRecoveryCodes.Result.Unused(0), service.unusedRecoveryCodes(OWNER));

        elevations.elevate(ACCESS_TOKEN, StepUpAction.GENERATE_RECOVERY_CODES);
        GenerateRecoveryCodes.Result.Generated generated = assertInstanceOf(
                GenerateRecoveryCodes.Result.Generated.class,
                service.generateRecoveryCodes(OWNER, Optional.of(ACCESS_TOKEN)));

        assertEquals(RecoveryCodeConfig.withDefaults().count().value(), generated.codes().size());
        assertEquals(new CountUnusedRecoveryCodes.Result.Unused(generated.codes().size()), service.unusedRecoveryCodes(OWNER));
    }

    private ListFactors.Result.Factors factorsOf(String callerEmail) {
        return assertInstanceOf(ListFactors.Result.Factors.class, service.factors(callerEmail));
    }

    @Test
    void a_code_nobody_sent_is_a_wrong_one() {
        theOwnerExists();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ENROL_FACTOR);
        service.startEnrolment(OWNER, Optional.of(ACCESS_TOKEN), "EMAIL_CODE", Optional.empty());

        assertInstanceOf(
                ConfirmEnrolment.Result.WrongProof.class,
                service.confirmEnrolment(OWNER, "EMAIL_CODE", Optional.empty()));

        // it cost an attempt, not the enrolment
        assertInstanceOf(
                ConfirmEnrolment.Result.Enrolled.class,
                service.confirmEnrolment(OWNER, "EMAIL_CODE", Optional.of(mailbox.lastCodeFor(OWNER))));
    }
}
