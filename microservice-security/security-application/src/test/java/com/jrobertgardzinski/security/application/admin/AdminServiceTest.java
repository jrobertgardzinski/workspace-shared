package com.jrobertgardzinski.security.application.admin;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.config.LiveKey;
import com.jrobertgardzinski.security.orchestration.settings.SetPasswordMinLength;
import com.jrobertgardzinski.security.orchestration.settings.ListPasswordPolicy;
import com.jrobertgardzinski.security.orchestration.settings.ListSettings;
import com.jrobertgardzinski.security.usecase.settings.StoreSetting;
import com.jrobertgardzinski.security.orchestration.mfa.ResetFactors;
import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.config.Configuration;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.config.MinLength;
import com.jrobertgardzinski.password.config.RequiresDigit;
import com.jrobertgardzinski.password.config.SpecialChars;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.OneShotElevations;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.roles.BootstrapAdmins;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;
import com.jrobertgardzinski.security.orchestration.roles.SetUserRoles;
import com.jrobertgardzinski.security.orchestration.settings.SetSetting;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is the order of
 * the two gates in front of every lever: an ADMIN first, a fresh step-up last, and what the request
 * names read in between, so that a typo does not cost the one-shot elevation.
 */
class AdminServiceTest {

    private static final String ADMIN = "admin@example.com";
    private static final String SOMEBODY = "somebody@example.com";
    private static final String LOCKED_OUT = "locked-out@example.com";
    private static final String PASSWORD = "StrongPassword1!";
    private static final String ACCESS_TOKEN = "the-access-token";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    private final FakeEnrolledFactorRepository enrolledFactors = new FakeEnrolledFactorRepository();
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    private final OneShotElevations elevations = new OneShotElevations();

    /** The live level of the ladder: what an ADMIN has told the rules so far. */
    private final Map<String, String> rows = new HashMap<>();
    private final Configuration configuration = new Configuration(rows::get, key -> null);

    private final AdminService service = service(BootstrapAdmins.of(List.of(ADMIN)));

    private AdminService service(BootstrapAdmins bootstrapAdmins) {
        RequireRole requireRole = new RequireRole(
                bootstrapAdmins,
                email -> users.findBy(email).map(User::roles).orElse(Set.of()));
        StoreSetting storeSetting = new StoreSetting(configuration::liveKey, rows::put);
        return new AdminService(
                new OrchestrationRunner(new FakeTransactions()),
                new ResetFactors(enrolledFactors, requireRole, elevations),
                new SetUserRoles(users, bootstrapAdmins, requireRole, elevations),
                new ListSettings(configuration, requireRole),
                new ListPasswordPolicy(configuration, requireRole),
                new SetSetting(storeSetting, requireRole, elevations),
                new SetPasswordMinLength(storeSetting, requireRole, elevations));
    }

    private void anAccountOf(String email) {
        users.save(new User(Email.of(email), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
    }

    private void theLockedOutUserHasAFactor() {
        anAccountOf(LOCKED_OUT);
        enrolledFactors.enrol(
                new EnrolledFactor(Email.of(LOCKED_OUT), FactorType.EMAIL_CODE, "E-mail code", 0, LOCKED_OUT));
    }

    private void theLengthAndTheDigitRuleAreLive() {
        configuration.liveOver(MinLength.DEFAULT);
        configuration.liveOver(RequiresDigit.DEFAULT);
    }

    // ---- resetting somebody's factors ----

    @Test
    void somebody_who_is_not_an_admin_learns_only_that() {
        anAccountOf(SOMEBODY);
        theLockedOutUserHasAFactor();
        theLengthAndTheDigitRuleAreLive();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_RESET);

        assertInstanceOf(
                ResetFactors.Result.NotAnAdmin.class,
                service.resetFactors(SOMEBODY, Optional.of(ACCESS_TOKEN), LOCKED_OUT));
        // not even that the address they named is no address, or that the role they named is no role
        assertInstanceOf(
                ResetFactors.Result.NotAnAdmin.class,
                service.resetFactors(SOMEBODY, Optional.of(ACCESS_TOKEN), "not-an-address"));
        assertInstanceOf(
                SetUserRoles.Result.NotAnAdmin.class,
                service.setRoles(SOMEBODY, Optional.of(ACCESS_TOKEN), "not-an-address", Optional.of(List.of("EMPEROR"))));
        assertInstanceOf(
                ListSettings.Result.NotAnAdmin.class,
                service.settings(SOMEBODY));
        assertInstanceOf(
                ListPasswordPolicy.Result.NotAnAdmin.class,
                service.passwordPolicy(SOMEBODY));
        assertInstanceOf(
                SetSetting.Result.NotAnAdmin.class,
                service.setSetting(SOMEBODY, Optional.of(ACCESS_TOKEN), MinLength.KEY, Optional.empty()));
        assertInstanceOf(
                SetPasswordMinLength.Result.NotAnAdmin.class,
                service.setPasswordMinLength(SOMEBODY, Optional.of(ACCESS_TOKEN), Optional.of("not-a-number")));

        assertEquals(1, enrolledFactors.findByUser(Email.of(LOCKED_OUT)).size());
        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_RESET));
    }

    @Test
    void an_admin_must_have_just_stepped_up_and_the_elevation_is_spent_on_the_reset() {
        anAccountOf(ADMIN);
        theLockedOutUserHasAFactor();

        ResetFactors.Result.StepUpRequired refused = assertInstanceOf(
                ResetFactors.Result.StepUpRequired.class,
                service.resetFactors(ADMIN, Optional.of(ACCESS_TOKEN), LOCKED_OUT));
        assertEquals(StepUpAction.ADMIN_RESET, refused.action());
        assertEquals(1, enrolledFactors.findByUser(Email.of(LOCKED_OUT)).size());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_RESET);
        assertInstanceOf(
                ResetFactors.Result.FactorsReset.class,
                service.resetFactors(ADMIN, Optional.of(ACCESS_TOKEN), LOCKED_OUT));
        assertEquals(List.of(), enrolledFactors.findByUser(Email.of(LOCKED_OUT)));

        // one-shot: the same token does not pull the lever twice
        assertInstanceOf(
                ResetFactors.Result.StepUpRequired.class,
                service.resetFactors(ADMIN, Optional.of(ACCESS_TOKEN), LOCKED_OUT));
    }

    @Test
    void an_admin_without_a_bearer_token_has_not_stepped_up() {
        anAccountOf(ADMIN);
        anAccountOf(SOMEBODY);
        theLengthAndTheDigitRuleAreLive();

        assertInstanceOf(
                ResetFactors.Result.StepUpRequired.class,
                service.resetFactors(ADMIN, Optional.empty(), LOCKED_OUT));
        assertInstanceOf(
                SetUserRoles.Result.StepUpRequired.class,
                service.setRoles(ADMIN, Optional.empty(), SOMEBODY, Optional.of(List.of("MODERATOR"))));
        assertInstanceOf(
                SetSetting.Result.StepUpRequired.class,
                service.setSetting(ADMIN, Optional.empty(), MinLength.KEY, Optional.of("12")));
        assertInstanceOf(
                SetPasswordMinLength.Result.StepUpRequired.class,
                service.setPasswordMinLength(ADMIN, Optional.empty(), Optional.of("12")));
    }

    @Test
    void a_typo_in_the_address_does_not_cost_the_elevation() {
        anAccountOf(ADMIN);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_RESET);

        assertInstanceOf(
                ResetFactors.Result.InvalidEmail.class,
                service.resetFactors(ADMIN, Optional.of(ACCESS_TOKEN), "not-an-address"));

        // the elevation is still there for the corrected attempt
        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_RESET));
    }

    // ---- granting and revoking roles ----

    @Test
    void a_grant_needs_a_fresh_elevation_and_answers_with_the_roles_now_held() {
        anAccountOf(ADMIN);
        anAccountOf(SOMEBODY);

        SetUserRoles.Result.StepUpRequired refused = assertInstanceOf(
                SetUserRoles.Result.StepUpRequired.class,
                service.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), SOMEBODY, Optional.of(List.of("MODERATOR"))));
        assertEquals(StepUpAction.ADMIN_ROLES, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_ROLES);
        SetUserRoles.Result.Updated updated = assertInstanceOf(
                SetUserRoles.Result.Updated.class,
                service.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), SOMEBODY, Optional.of(List.of(" moderator "))));

        // USER is what "signed in" means: it cannot be taken away
        assertEquals(Set.of(Role.MODERATOR, Role.USER), updated.roles());
        assertFalse(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_ROLES));
    }

    @Test
    void an_address_or_a_role_that_does_not_exist_does_not_cost_the_elevation() {
        anAccountOf(ADMIN);
        anAccountOf(SOMEBODY);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_ROLES);

        assertInstanceOf(
                SetUserRoles.Result.InvalidEmail.class,
                service.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), "not-an-address", Optional.of(List.of("MODERATOR"))));

        assertInstanceOf(
                SetUserRoles.Result.UnknownRole.class,
                service.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), SOMEBODY, Optional.of(List.of("EMPEROR"))));

        // a request that carried no list at all names no role either
        assertInstanceOf(
                SetUserRoles.Result.UnknownRole.class,
                service.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), SOMEBODY, Optional.empty()));

        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_ROLES));
    }

    @Test
    void an_address_nobody_holds_is_said_by_the_use_case() {
        anAccountOf(ADMIN);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_ROLES);

        assertInstanceOf(
                SetUserRoles.Result.NoSuchUser.class,
                service.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), "nobody@example.com", Optional.of(List.of("MODERATOR"))));
    }

    @Test
    void the_last_admin_cannot_drop_their_own_grant() {
        // no bootstrap admin in this deployment: the only ADMIN there is holds it by a row
        AdminService withoutBootstrap = service(BootstrapAdmins.none());
        anAccountOf(ADMIN);
        users.setRoles(Email.of(ADMIN), Set.of(Role.ADMIN));
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_ROLES);

        SetUserRoles.Result.WouldLeaveNoAdmin refused = assertInstanceOf(
                SetUserRoles.Result.WouldLeaveNoAdmin.class,
                withoutBootstrap.setRoles(ADMIN, Optional.of(ACCESS_TOKEN), ADMIN, Optional.of(List.of("USER"))));

        assertEquals(Set.of(Role.ADMIN, Role.USER), refused.roles());
    }

    // ---- the rules the running system may be told ----

    @Test
    void reading_the_rules_needs_the_role_and_no_step_up() {
        anAccountOf(ADMIN);
        theLengthAndTheDigitRuleAreLive();

        ListSettings.Result.Settings settings = assertInstanceOf(
                ListSettings.Result.Settings.class,
                service.settings(ADMIN));

        // in the order the rules were declared
        assertEquals(
                List.of(MinLength.KEY, RequiresDigit.KEY),
                settings.liveKeys().stream().map(LiveKey::key).toList());
        assertEquals(MinLength.DEFAULT.value(), settings.liveKeys().get(0).resolution().value().value());
    }

    @Test
    void the_password_policy_is_reported_in_its_own_order_whatever_else_is_live() {
        anAccountOf(ADMIN);
        configuration.liveOver(RequiresDigit.DEFAULT);
        configuration.liveOver(SpecialChars.DEFAULT);
        configuration.liveOver(MinLength.DEFAULT);

        ListPasswordPolicy.Result.Settings policy = assertInstanceOf(
                ListPasswordPolicy.Result.Settings.class,
                service.passwordPolicy(ADMIN));

        assertEquals(
                List.of(MinLength.KEY, SpecialChars.KEY, RequiresDigit.KEY),
                policy.liveKeys().stream().map(LiveKey::key).toList());
    }

    @Test
    void telling_a_rule_needs_a_fresh_elevation_and_the_rule_holds_what_it_was_told() {
        anAccountOf(ADMIN);
        theLengthAndTheDigitRuleAreLive();

        SetSetting.Result.StepUpRequired refused = assertInstanceOf(
                SetSetting.Result.StepUpRequired.class,
                service.setSetting(ADMIN, Optional.of(ACCESS_TOKEN), MinLength.KEY, Optional.of("12")));
        assertEquals(StepUpAction.ADMIN_SETTINGS, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS);
        SetSetting.Result.Accepted accepted = assertInstanceOf(
                SetSetting.Result.Accepted.class,
                service.setSetting(ADMIN, Optional.of(ACCESS_TOKEN), MinLength.KEY, Optional.of("12")));
        assertEquals(12, accepted.value());

        ListSettings.Result.Settings settings = assertInstanceOf(
                ListSettings.Result.Settings.class,
                service.settings(ADMIN));
        assertEquals(12, settings.liveKeys().get(0).resolution().value().value());
    }

    @Test
    void a_request_that_tells_a_rule_nothing_does_not_cost_the_elevation() {
        anAccountOf(ADMIN);
        theLengthAndTheDigitRuleAreLive();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS);

        assertInstanceOf(
                SetSetting.Result.NoValue.class,
                service.setSetting(ADMIN, Optional.of(ACCESS_TOKEN), MinLength.KEY, Optional.empty()));
        assertInstanceOf(
                SetPasswordMinLength.Result.NotANumber.class,
                service.setPasswordMinLength(ADMIN, Optional.of(ACCESS_TOKEN), Optional.empty()));
        assertInstanceOf(
                SetPasswordMinLength.Result.NotANumber.class,
                service.setPasswordMinLength(ADMIN, Optional.of(ACCESS_TOKEN), Optional.of("twelve")));

        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS));
    }

    @Test
    void a_value_the_rule_refuses_and_a_key_nobody_declared_write_nothing() {
        anAccountOf(ADMIN);
        theLengthAndTheDigitRuleAreLive();

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS);
        SetSetting.Result.Refused refused = assertInstanceOf(
                SetSetting.Result.Refused.class,
                service.setSetting(ADMIN, Optional.of(ACCESS_TOKEN), MinLength.KEY, Optional.of(Integer.toString(MinLength.BOUNDARY - 1))));
        assertEquals("minLength must be at least " + MinLength.BOUNDARY, refused.reason());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS);
        assertInstanceOf(
                SetSetting.Result.UnknownKey.class,
                service.setSetting(ADMIN, Optional.of(ACCESS_TOKEN), "security.nobody.declared.this", Optional.of("1")));

        assertTrue(rows.isEmpty());
    }

    @Test
    void the_minimum_length_has_a_lever_of_its_own_under_the_same_action() {
        anAccountOf(ADMIN);
        theLengthAndTheDigitRuleAreLive();

        SetPasswordMinLength.Result.StepUpRequired refused = assertInstanceOf(
                SetPasswordMinLength.Result.StepUpRequired.class,
                service.setPasswordMinLength(ADMIN, Optional.of(ACCESS_TOKEN), Optional.of("12")));
        assertEquals(StepUpAction.ADMIN_SETTINGS, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS);
        SetPasswordMinLength.Result.Accepted accepted = assertInstanceOf(
                SetPasswordMinLength.Result.Accepted.class,
                service.setPasswordMinLength(ADMIN, Optional.of(ACCESS_TOKEN), Optional.of(" 12 ")));
        assertEquals(12, accepted.value());
        assertEquals("12", rows.get(MinLength.KEY));

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_SETTINGS);
        assertInstanceOf(
                SetPasswordMinLength.Result.Refused.class,
                service.setPasswordMinLength(ADMIN, Optional.of(ACCESS_TOKEN), Optional.of(Integer.toString(MinLength.BOUNDARY - 1))));
        assertEquals("12", rows.get(MinLength.KEY));
    }
}
