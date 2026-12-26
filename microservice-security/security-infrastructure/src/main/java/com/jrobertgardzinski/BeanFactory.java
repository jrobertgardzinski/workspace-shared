package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.config.ladder.ConfigLadder;
import com.jrobertgardzinski.config.source.live.LiveConfigPort;
import com.jrobertgardzinski.config.source.live.SnapshotLiveConfigPort;
import com.jrobertgardzinski.config.source.restart.RestartConfigPort;
import com.jrobertgardzinski.persistence.SecuritySettingsTable;
import com.jrobertgardzinski.security.usecase.passwordreset.PasswordResetNotifier;
import com.jrobertgardzinski.security.orchestration.passwordreset.RequestPasswordReset;
import com.jrobertgardzinski.security.orchestration.settings.SetSetting;
import com.jrobertgardzinski.security.usecase.settings.SettingCatalog;
import com.jrobertgardzinski.security.usecase.settings.SettingsRepository;
import com.jrobertgardzinski.email.config.BlockedDomains;
import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.email.config.CompanyDomains;
import com.jrobertgardzinski.email.config.DisposableDomains;
import com.jrobertgardzinski.email.domain.DomainPart;
import com.jrobertgardzinski.hash.algorithm.argon2.Argon2HashAlgorithm;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicyInForce;
import com.jrobertgardzinski.password.domain.HashAlgorithmPort;
import com.jrobertgardzinski.config.Configuration;
import com.jrobertgardzinski.security.config.bruteforce.BruteForceConfig;
import com.jrobertgardzinski.security.config.bruteforce.vo.FailureWindowMinutes;
import com.jrobertgardzinski.security.config.bruteforce.vo.MaxBlockMinutes;
import com.jrobertgardzinski.security.config.bruteforce.vo.MaxFailures;
import com.jrobertgardzinski.security.config.bruteforce.vo.MaxFailuresPerSource;
import com.jrobertgardzinski.security.config.bruteforce.vo.MinBlockMinutes;
import com.jrobertgardzinski.security.config.mfa.vo.AdminMinFactors;
import com.jrobertgardzinski.security.config.mfa.vo.CodeLength;
import com.jrobertgardzinski.security.config.mfa.vo.CodeMaxAttempts;
import com.jrobertgardzinski.security.config.mfa.vo.CodeTtlMinutes;
import com.jrobertgardzinski.security.config.mfa.vo.ModeratorMinFactors;
import com.jrobertgardzinski.security.config.mfa.vo.RecoveryCodeCount;
import com.jrobertgardzinski.security.config.mfa.vo.RecoveryCodeLength;
import com.jrobertgardzinski.security.config.mfa.vo.UserMinFactors;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.usecase.roles.BootstrapAdmins;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;
import com.jrobertgardzinski.security.usecase.roles.RolesOf;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.usecase.verification.EmailVerificationNotifier;
import com.jrobertgardzinski.security.domain.repository.AuthenticationBlockRepository;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.MailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.RejectedAuthenticationRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.orchestration.authentication.Authentication;
import com.jrobertgardzinski.security.usecase.authentication.BlockDurationPolicy;
import com.jrobertgardzinski.security.usecase.authentication.RandomBlockDurationPolicy;
import com.jrobertgardzinski.security.orchestration.authorization.Authorize;
import com.jrobertgardzinski.security.orchestration.registration.Register;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import com.jrobertgardzinski.security.orchestration.session.ListActiveSessions;
import com.jrobertgardzinski.security.orchestration.session.Logout;
import com.jrobertgardzinski.security.orchestration.session.RefreshSession;
import com.jrobertgardzinski.security.orchestration.session.RevokeAllSessions;
import com.jrobertgardzinski.security.orchestration.account.ChangePassword;
import com.jrobertgardzinski.security.orchestration.account.ConfirmEmailChange;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.orchestration.account.RequestEmailChange;
import com.jrobertgardzinski.security.orchestration.passwordreset.ResetPassword;
import com.jrobertgardzinski.security.orchestration.verification.RequestEmailVerification;
import com.jrobertgardzinski.security.orchestration.verification.VerifyEmail;
import io.micronaut.context.annotation.Context;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.env.Environment;
import io.micronaut.core.type.Argument;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Production wiring for the use cases behind the HTTP entry points. Each use case the controllers
 * call is the very object the application-level Cucumber glue builds — shared behaviour, different
 * entry point. The repositories and the {@link Clock} (system clock in production, a steerable one
 * under the {@code test} environment) are contributed as beans elsewhere and injected here.
 */
@Factory
public class BeanFactory {

    /** One hash algorithm shared by registration (hashing) and authentication (verifying). */
    @Singleton
    HashAlgorithmPort hashAlgorithm() {
        return new Argon2HashAlgorithm();
    }

    /**
     * The live level of the configuration ladder: one snapshot of the {@code security_settings}
     * table, answering every key. The table is read when the service starts - {@code @Context},
     * so a table that cannot be read fails the boot, like an illegal property does - and again
     * after each admin's write, never on a question. The table is this service's and its API is
     * the only way in, so there is nothing to poll for: a row written behind the API's back is not
     * in force until the next start or the next admin's write.
     *
     * <p>The first read touches the datasource, so it waits for everything a deployment must BRING
     * with it: a missing or dev-default password, a missing JWT signing pair, a missing key for the
     * TOTP seeds. Each must be refused in its own words, not by the placeholder error of a
     * datasource that this snapshot would otherwise be the first to open. None of them has
     * anything to do with the snapshot, and they are named here for exactly that reason — it is the
     * cheapest way to say "before anything opens a connection". The list grows with every secret a
     * deployment is expected to bring, and that is the point: each one refuses in its own words.
     */
    @Context
    SnapshotLiveConfigPort settingsSnapshot(SecuritySettingsTable table, @Nullable CredentialsFuse fuse,
                                            @Nullable JwtKeyFuse jwtKeyFuse, TotpSecretCipher totpSecrets,
                                            @Nullable MetricsTokenFuse metricsTokenFuse) {
        return new SnapshotLiveConfigPort(table::rows);
    }

    /**
     * This deployment's configuration: the settings snapshot and the properties, from which every
     * rule is read either live or bound, over the rule the code ships.
     */
    @Singleton
    Configuration configuration(LiveConfigPort<String> rows, RestartConfigPort<String> properties) {
        return new Configuration(rows, properties);
    }

    /**
     * The password policy in force: every rule live over restart over rebuild, under the library's
     * own keys ({@code security.password.policy.*}). {@code @Context} so an illegal property fails
     * the boot and never the first request. The one bean of its kind: the use cases ask it as
     * {@link PasswordPolicyInForce}, and declaring its rules live is what enters them in the
     * catalogue the admin report reads their provenance from.
     */
    @Context
    LadderedPasswordPolicy passwordPolicyInForce(Configuration configuration) {
        return new LadderedPasswordPolicy(configuration);
    }

    /**
     * The rules an ADMIN may set while the system runs: exactly the keys declared live, straight
     * from the declarations - no list of its own to fall out of step with what the system reads.
     */
    @Singleton
    SettingCatalog settingCatalog(Configuration configuration) {
        return configuration::liveKey;
    }

    /**
     * The write side of the live level: an ADMIN's decision lands in the table under the rule's
     * key, and the snapshot is refreshed so the writer sees their own decision at once.
     */
    @Singleton
    SettingsRepository settingsRepository(SecuritySettingsTable table, SnapshotLiveConfigPort snapshot) {
        return (key, text) -> {
            table.put(key, text);
            snapshot.refresh();
        };
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.settings.StoreSetting storeSetting(
            SettingCatalog catalogue,
            SettingsRepository store) {
        return new com.jrobertgardzinski.security.usecase.settings.StoreSetting(catalogue, store);
    }

    @Singleton
    SetSetting setSetting(com.jrobertgardzinski.security.usecase.settings.StoreSetting storeSetting,
                          RequireRole requireRole,
                          com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new SetSetting(storeSetting, requireRole, sessionElevation);
    }

    /**
     * Who holds which role, for every admin gate at once: the persisted grants behind the port, and
     * the deployment's bootstrap admins ({@code security.bootstrap-admins}) as the way the first
     * admin exists before any grant.
     */
    @Singleton
    RolesOf rolesOf(UserRepository users) {
        return email -> users.findBy(email).map(User::roles).orElse(Set.of());
    }

    // at boot, like the e-mail policy: an address with a typo in security.bootstrap-admins must
    // not wait for the first admin request to be noticed
    @Context
    BootstrapAdmins bootstrapAdmins(@Value("${security.bootstrap-admins:}") List<String> addresses) {
        return BootstrapAdmins.of(addresses);
    }

    @Singleton
    RequireRole requireRole(BootstrapAdmins bootstrapAdmins, RolesOf rolesOf) {
        return new RequireRole(bootstrapAdmins, rolesOf);
    }

    /**
     * The email policy for registration — which domains may not register (blocked, disposable)
     * and, for a closed shop, which ones alone may (company). Deployment-level only for now: the
     * three lists are read from properties once at startup, so a misspelt domain fails the boot
     * rather than the first registration; an absent or empty list is an absent rule. Being fixed
     * for the life of the service, it is handed to the use case as a value — unlike the password
     * policy, which is asked for per attempt. The policy travels with every refusal, next to the
     * password policy, so a client can say WHICH domains an employee may register from — not
     * merely that this one was not among them.
     */
    @Context
    EmailPolicy emailPolicyAtBoot(Environment environment) {
        // @Context, not @Singleton: this is a VALUE read from properties, and the javadoc above has
        // always claimed it is read "once at startup, so a misspelt domain fails the boot rather
        // than the first registration". It was not: the policy was built inside the Register bean's
        // factory method, which Micronaut creates on demand — so `company.domains=acme` (no dot)
        // booted happily and the FIRST person to register met the failure.
        return emailPolicy(environment);
    }

    private static EmailPolicy emailPolicy(Environment environment) {
        return new EmailPolicy(
                domains(environment, "security.email.blocked.domains", BlockedDomains::new),
                domains(environment, "security.email.disposable.domains", DisposableDomains::new),
                domains(environment, "security.email.company.domains", CompanyDomains::new));
    }

    /** An empty list is a vacant level: {@code null}, which the policy reads as "no such rule". */
    private static <T> T domains(Environment environment, String property, Function<Set<DomainPart>, T> rule) {
        List<String> values = environment.getProperty(property, Argument.listOf(String.class)).orElse(List.of());
        Set<DomainPart> domains = values.stream()
                .map(String::strip).filter(value -> !value.isEmpty())
                .map(DomainPart::of)
                .collect(Collectors.toSet());
        return domains.isEmpty() ? null : rule.apply(domains);
    }

    /** One answer to "may this address hold an account here", for registration and for a change of address alike. */
    @Singleton
    AdmitEmail admitEmail(EmailPolicy emailPolicy) {
        return new AdmitEmail(emailPolicy);
    }

    /**
     * One judge of a new password, for registration, a change and a reset alike: it asks the policy
     * in force per attempt, so a rule an ADMIN sets while the system runs is measured from the next
     * attempt on.
     */
    @Singleton
    CreatePasswordHash createPasswordHash(HashAlgorithmPort hashAlgorithm, PasswordPolicyInForce passwordPolicyInForce) {
        return new CreatePasswordHash(hashAlgorithm, passwordPolicyInForce);
    }

    @Singleton
    Register register(UserRepository userRepository, AdmitEmail admitEmail, CreatePasswordHash createPasswordHash,
                      com.jrobertgardzinski.security.usecase.verification.StartEmailVerification startEmailVerification,
                      com.jrobertgardzinski.security.usecase.registration.RegistrationNoticeNotifier registrationNoticeNotifier,
                      @Named("registration") SourceThrottle throttle) {
        return new Register(userRepository, admitEmail, createPasswordHash,
                startEmailVerification, registrationNoticeNotifier, throttle);
    }

    // ---- the application layer: one bean per service, nothing decided here ----

    @Singleton
    com.jrobertgardzinski.security.application.registration.RegistrationService registrationService(
            OrchestrationRunner runner,
            Register register) {
        return new com.jrobertgardzinski.security.application.registration.RegistrationService(runner, register);
    }

    @Singleton
    com.jrobertgardzinski.security.application.authentication.AuthenticationService authenticationService(
            OrchestrationRunner runner,
            Authentication authentication,
            com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication continueAuthentication) {
        return new com.jrobertgardzinski.security.application.authentication.AuthenticationService(
                runner, authentication, continueAuthentication);
    }

    @Singleton
    com.jrobertgardzinski.security.application.authorization.AuthorizationService authorizationService(
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.authorization.Authorize authorize,
            com.jrobertgardzinski.security.orchestration.authorization.CheckMfaFloor checkMfaFloor) {
        return new com.jrobertgardzinski.security.application.authorization.AuthorizationService(
                runner, authorize, checkMfaFloor);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.authorization.CheckMfaFloor checkMfaFloor(
            com.jrobertgardzinski.security.usecase.mfa.MfaCompliance mfaCompliance) {
        return new com.jrobertgardzinski.security.orchestration.authorization.CheckMfaFloor(mfaCompliance);
    }

    @Singleton
    com.jrobertgardzinski.security.application.session.SessionService sessionService(
            OrchestrationRunner runner,
            RefreshSession refreshSession,
            Logout logout,
            ListActiveSessions listActiveSessions,
            RevokeAllSessions revokeAllSessions) {
        return new com.jrobertgardzinski.security.application.session.SessionService(
                runner, refreshSession, logout, listActiveSessions, revokeAllSessions);
    }

    @Singleton
    com.jrobertgardzinski.security.application.verification.VerificationService verificationService(
            OrchestrationRunner runner,
            RequestEmailVerification requestEmailVerification,
            VerifyEmail verifyEmail) {
        return new com.jrobertgardzinski.security.application.verification.VerificationService(
                runner, requestEmailVerification, verifyEmail);
    }

    @Singleton
    com.jrobertgardzinski.security.application.passwordreset.PasswordResetService passwordResetService(
            OrchestrationRunner runner,
            RequestPasswordReset requestPasswordReset,
            ResetPassword resetPassword) {
        return new com.jrobertgardzinski.security.application.passwordreset.PasswordResetService(
                runner, requestPasswordReset, resetPassword);
    }

    @Singleton
    com.jrobertgardzinski.security.application.account.AccountService accountService(
            OrchestrationRunner runner,
            ChangePassword changePassword,
            RequestEmailChange requestEmailChange,
            ConfirmEmailChange confirmEmailChange) {
        return new com.jrobertgardzinski.security.application.account.AccountService(
                runner, changePassword, requestEmailChange, confirmEmailChange);
    }

    @Singleton
    com.jrobertgardzinski.security.application.identity.IdentityService identityService(
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.identity.DescribeCaller describeCaller,
            com.jrobertgardzinski.security.orchestration.identity.DisplayNames displayNames) {
        return new com.jrobertgardzinski.security.application.identity.IdentityService(
                runner, describeCaller, displayNames);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.identity.DescribeCaller describeCaller(
            UserRepository userRepository,
            RequireRole requireRole,
            com.jrobertgardzinski.security.usecase.mfa.MfaCompliance mfaCompliance) {
        return new com.jrobertgardzinski.security.orchestration.identity.DescribeCaller(
                userRepository, requireRole, mfaCompliance);
    }

    @Singleton
    com.jrobertgardzinski.security.application.mfa.MfaService mfaService(
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.mfa.ListFactors listFactors,
            com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor enrolFactor,
            com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment confirmEnrolment,
            com.jrobertgardzinski.security.orchestration.mfa.RemoveFactor removeFactor,
            com.jrobertgardzinski.security.orchestration.mfa.GenerateRecoveryCodes generateRecoveryCodes,
            com.jrobertgardzinski.security.orchestration.mfa.CountUnusedRecoveryCodes countUnusedRecoveryCodes) {
        return new com.jrobertgardzinski.security.application.mfa.MfaService(
                runner, listFactors, enrolFactor, confirmEnrolment, removeFactor,
                generateRecoveryCodes, countUnusedRecoveryCodes);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.ListFactors listFactors(
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            com.jrobertgardzinski.security.usecase.mfa.FactorRegistry factorRegistry) {
        return new com.jrobertgardzinski.security.orchestration.mfa.ListFactors(
                enrolledFactorRepository, factorRegistry);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.RemoveFactor removeFactor(
            UserRepository userRepository,
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            com.jrobertgardzinski.security.usecase.mfa.MfaCompliance mfaCompliance,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new com.jrobertgardzinski.security.orchestration.mfa.RemoveFactor(
                userRepository, enrolledFactorRepository, mfaCompliance, sessionElevation);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.CountUnusedRecoveryCodes countUnusedRecoveryCodes(
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository) {
        return new com.jrobertgardzinski.security.orchestration.mfa.CountUnusedRecoveryCodes(
                enrolledFactorRepository);
    }

    @Singleton
    com.jrobertgardzinski.security.application.mfa.StepUpService stepUpService(
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.mfa.StepUp stepUp,
            com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp continueStepUp) {
        return new com.jrobertgardzinski.security.application.mfa.StepUpService(
                runner, stepUp, continueStepUp);
    }

    @Singleton
    com.jrobertgardzinski.security.application.admin.AdminService adminService(
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.mfa.ResetFactors resetFactors,
            com.jrobertgardzinski.security.orchestration.roles.SetUserRoles setUserRoles,
            com.jrobertgardzinski.security.orchestration.settings.ListSettings listSettings,
            com.jrobertgardzinski.security.orchestration.settings.ListPasswordPolicy listPasswordPolicy,
            SetSetting setSetting,
            com.jrobertgardzinski.security.orchestration.settings.SetPasswordMinLength setPasswordMinLength) {
        return new com.jrobertgardzinski.security.application.admin.AdminService(
                runner, resetFactors, setUserRoles, listSettings, listPasswordPolicy, setSetting,
                setPasswordMinLength);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.ResetFactors resetFactors(
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            RequireRole requireRole,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new com.jrobertgardzinski.security.orchestration.mfa.ResetFactors(
                enrolledFactorRepository, requireRole, sessionElevation);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.settings.ListSettings listSettings(
            Configuration configuration,
            RequireRole requireRole) {
        return new com.jrobertgardzinski.security.orchestration.settings.ListSettings(configuration, requireRole);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.settings.ListPasswordPolicy listPasswordPolicy(
            Configuration configuration,
            RequireRole requireRole) {
        return new com.jrobertgardzinski.security.orchestration.settings.ListPasswordPolicy(configuration, requireRole);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.settings.SetPasswordMinLength setPasswordMinLength(
            com.jrobertgardzinski.security.usecase.settings.StoreSetting storeSetting,
            RequireRole requireRole,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new com.jrobertgardzinski.security.orchestration.settings.SetPasswordMinLength(
                storeSetting, requireRole, sessionElevation);
    }

    @Singleton
    com.jrobertgardzinski.security.application.account.AccountDeletionService accountDeletionService(
            com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion startAccountDeletion,
            com.jrobertgardzinski.security.orchestration.account.DeleteNeverVerifiedAccount deleteNeverVerifiedAccount,
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.account.CompletePurge completePurge,
            com.jrobertgardzinski.security.orchestration.account.CompensatePurge compensatePurge,
            com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges compensateOverduePurges) {
        return new com.jrobertgardzinski.security.application.account.AccountDeletionService(
                startAccountDeletion, deleteNeverVerifiedAccount, runner,
                completePurge, compensatePurge, compensateOverduePurges);
    }

    @Singleton
    com.jrobertgardzinski.security.application.federation.FederationService federationService(
            OrchestrationRunner runner,
            com.jrobertgardzinski.security.orchestration.federation.FederatedSignIn federatedSignIn) {
        return new com.jrobertgardzinski.security.application.federation.FederationService(
                runner, federatedSignIn);
    }

    /**
     * One {@link SourceThrottle} per expensive anonymous endpoint — separate windows, so a burst
     * against one endpoint cannot starve another. Zero disables an instance.
     */
    @Singleton
    @Named("registration")
    SourceThrottle registrationThrottle(
            @io.micronaut.context.annotation.Value("${security.registration.max-per-window:5}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.registration.window-minutes:15}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    @Singleton
    @Named("password-reset")
    SourceThrottle passwordResetThrottle(
            @io.micronaut.context.annotation.Value("${security.password-reset.max-per-window:5}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.password-reset.window-minutes:15}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    @Singleton
    @Named("verification")
    SourceThrottle verificationThrottle(
            @io.micronaut.context.annotation.Value("${security.verification.max-per-window:5}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.verification.window-minutes:15}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    // step-up runs behind a live session, but it verifies a password and (for SECOND_FACTORS) mails a
    // code on every start — unthrottled it is a full-speed password oracle and a code mail-bomb. Cap
    // the rate per source, like the anonymous endpoints do.
    @Singleton
    @Named("step-up")
    SourceThrottle stepUpThrottle(
            @io.micronaut.context.annotation.Value("${security.step-up.max-per-window:10}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.step-up.window-minutes:15}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    // sign-in has a per-account brute-force guard, and a CORRECT password clears it — so somebody
    // who already holds the password can open MFA tickets without limit, and each ticket buys five
    // guesses at the second factor (and, for the code factors, mails the victim another code). The
    // per-source window is what caps that loop; it is deliberately generous, because an address is
    // not a person, and it is the same window for /authenticate and /authenticate/factor.
    @Singleton
    com.jrobertgardzinski.security.orchestration.identity.DisplayNames displayNames(
            com.jrobertgardzinski.security.domain.repository.UserRepository users,
            @Named("display-names") SourceThrottle displayNamesThrottle) {
        return new com.jrobertgardzinski.security.orchestration.identity.DisplayNames(users, displayNamesThrottle);
    }

    // the display-name lookup is anonymous and cheap, but it is a way to enumerate which ids exist;
    // a per-source window keeps a crawler from sweeping the id space at line speed
    @Singleton
    @Named("display-names")
    SourceThrottle displayNamesThrottle(
            @io.micronaut.context.annotation.Value("${security.display-names.max-per-window:120}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.display-names.window-minutes:1}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    @Singleton
    @Named("authentication")
    SourceThrottle authenticationThrottle(
            @io.micronaut.context.annotation.Value("${security.authentication.max-per-window:30}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.authentication.window-minutes:15}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    // changing a password verifies the CURRENT one with a full Argon2, reachable with nothing but a
    // live (possibly stolen) access token: unthrottled it is a password oracle answering in ~130 ms,
    // and a hit turns a time-boxed session theft into a takeover, because the change revokes every
    // session — the owner's included.
    @Singleton
    @Named("change-password")
    SourceThrottle changePasswordThrottle(
            @io.micronaut.context.annotation.Value("${security.change-password.max-per-window:10}") int maxPerWindow,
            @io.micronaut.context.annotation.Value("${security.change-password.window-minutes:15}") int windowMinutes,
            Clock clock) {
        return new SourceThrottle(maxPerWindow, java.time.Duration.ofMinutes(windowMinutes), clock);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.roles.SetUserRoles setUserRoles(
            UserRepository userRepository,
            com.jrobertgardzinski.security.usecase.roles.BootstrapAdmins bootstrapAdmins,
            RequireRole requireRole,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new com.jrobertgardzinski.security.orchestration.roles.SetUserRoles(
                userRepository, bootstrapAdmins, requireRole, sessionElevation);
    }

    /**
     * Two limits inside one window. The per-account one stays tight (a guessed password is the
     * threat); the per-source ceiling is deliberately far above it, because an address is not a
     * person — behind one there may be an office, a CGNAT or a CI runner, and a number chosen for a
     * single account locks all of them out over somebody else's typos. Every limit is declared
     * from its record alone ({@code ConfigValue}: key and default), the deployment's property over
     * the code default; a property outside a limit's range fails the boot, by name.
     */
    @Context
    BruteForceConfig bruteForceConfig(Configuration configuration) {
        return new BruteForceConfig(
                configuration.boundOver(FailureWindowMinutes.DEFAULT),
                configuration.boundOver(MaxFailures.DEFAULT),
                configuration.boundOver(MaxFailuresPerSource.DEFAULT),
                configuration.boundOver(MinBlockMinutes.DEFAULT),
                configuration.boundOver(MaxBlockMinutes.DEFAULT));
    }

    /**
     * How long an account nobody ever verified is kept, from the deployment's property over the
     * code default.
     *
     * <p>Two levels and not three, on purpose. Shortening a retention period DELETES accounts, so
     * it belongs to a release or a deployment — a live setting would be a deletion button on a web
     * form, reachable by whoever holds an admin session at the time.
     */
    @Context
    com.jrobertgardzinski.security.config.retention.vo.UnverifiedAccountDays unverifiedAccountDays(
            Configuration configuration) {
        return configuration.boundOver(
                com.jrobertgardzinski.security.config.retention.vo.UnverifiedAccountDays.DEFAULT);
    }

    /** Token validities from the deployment's properties over the code defaults, declared from the value objects. */
    @Context
    SessionTokensConfig sessionTokensConfig(Configuration configuration) {
        return new SessionTokensConfig(
                configuration.boundOver(RefreshTokenValidityInHours.DEFAULT),
                configuration.boundOver(AccessTokenValidityInHours.DEFAULT));
    }

    @Singleton
    BlockDurationPolicy blockDurationPolicy(BruteForceConfig bruteForceConfig) {
        return new RandomBlockDurationPolicy(bruteForceConfig);
    }

    /**
     * Each bound social-login provider becomes the config layer's own type — the rest of the code
     * never sees the Micronaut binding shim.
     *
     * <p>{@code @Context} so the settings are BUILT at boot: their rules live in the record's
     * constructor, and a provider that breaks one (a USERINFO provider with no userinfo-url) used
     * to boot without complaint and then take {@code GET /oauth/providers} down with a 500 — which
     * the browser reads as "no social buttons", for every provider at once.
     */
    @Context
    @io.micronaut.context.annotation.EachBean(OauthProviderConfig.class)
    com.jrobertgardzinski.security.config.oauth.OauthProviderSettings oauthProvider(
            OauthProviderConfig bound) {
        return bound.settings();
    }

    @Context
    com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig challengeCodeConfig(Configuration configuration) {
        return new com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig(
                configuration.boundOver(CodeTtlMinutes.DEFAULT),
                configuration.boundOver(CodeMaxAttempts.DEFAULT),
                configuration.boundOver(CodeLength.DEFAULT));
    }

    /** One {@link com.jrobertgardzinski.security.usecase.mfa.CodeFactor} per configured code channel
     *  (e-mail, SMS): the channel decides the factor type, so a new channel bean is a new factor. */
    @Singleton
    java.util.List<com.jrobertgardzinski.security.usecase.mfa.CodeFactor> codeFactors(
            java.util.List<com.jrobertgardzinski.security.usecase.mfa.CodeChannel> channels,
            com.jrobertgardzinski.security.usecase.mfa.CodeHasher codeHasher,
            com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig challengeCodeConfig,
            Clock clock) {
        return channels.stream()
                .map(channel -> new com.jrobertgardzinski.security.usecase.mfa.CodeFactor(
                        channel, codeHasher, challengeCodeConfig, clock))
                .toList();
    }

    /** The authenticator-app (TOTP) factor: self-contained, no channel. */
    @Singleton
    com.jrobertgardzinski.security.usecase.mfa.TotpFactor totpFactor(
            Clock clock, @io.micronaut.context.annotation.Value("${security.mfa.totp.issuer:security}") String issuer,
            com.jrobertgardzinski.security.usecase.mfa.SpentTotpSteps spentSteps) {
        return new com.jrobertgardzinski.security.usecase.mfa.TotpFactor(clock, issuer, spentSteps);
    }

    /** The WebAuthn / passkey factor: pure-JDK signature verification, no library. The proof that
     *  the factor port is plug-and-play — one more bean, no change to the chain. */
    @Singleton
    com.jrobertgardzinski.security.usecase.mfa.WebauthnFactor webauthnFactor(Clock clock,
            @io.micronaut.context.annotation.Value("${security.webauthn.rp-id:localhost}") String rpId,
            @io.micronaut.context.annotation.Value("${security.webauthn.rp-name:Security}") String rpName,
            @io.micronaut.context.annotation.Value("${security.webauthn.origins:`http://localhost:4200,http://localhost:8080`}")
                    String origins,
            @io.micronaut.context.annotation.Value("${security.webauthn.challenge-ttl-minutes:5}") int ttlMinutes) {
        java.util.List<String> allowed = java.util.Arrays.stream(origins.split(","))
                .map(String::trim).filter(o -> !o.isBlank()).toList();
        return new com.jrobertgardzinski.security.usecase.mfa.WebauthnFactor(clock, rpId, rpName, allowed, ttlMinutes);
    }

    /** Which factor methods this deployment offers = which factor beans are wired. */
    @Context
    com.jrobertgardzinski.security.usecase.mfa.FactorRegistry factorRegistry(
            java.util.List<com.jrobertgardzinski.security.usecase.mfa.CodeFactor> codeFactors,
            com.jrobertgardzinski.security.usecase.mfa.TotpFactor totpFactor,
            com.jrobertgardzinski.security.usecase.mfa.WebauthnFactor webauthnFactor,
            com.jrobertgardzinski.security.config.mfa.MfaPolicy mfaPolicy) {
        java.util.List<com.jrobertgardzinski.security.usecase.mfa.AuthenticationFactor> factors =
                new java.util.ArrayList<>(codeFactors);
        factors.add(totpFactor);
        factors.add(webauthnFactor);
        com.jrobertgardzinski.security.usecase.mfa.FactorRegistry registry =
                new com.jrobertgardzinski.security.usecase.mfa.FactorRegistry(factors);
        refuseFloorsAboveWhatIsOffered(registry, mfaPolicy);
        return registry;
    }

    /**
     * A minimum nobody can reach is not a policy, it is a lock-out: each rule has a floor of 1 and
     * no ceiling, so {@code security.mfa.min.factors.admin: 6} booted happily and then refused every
     * ADMIN entry to {@code /admin/**} for ever — including the administrator who would have to
     * change the number back. The ceiling is not a constant: it is how many factors this deployment
     * actually offers, which is exactly what the registry knows and nothing else does.
     */
    private static void refuseFloorsAboveWhatIsOffered(
            com.jrobertgardzinski.security.usecase.mfa.FactorRegistry registry,
            com.jrobertgardzinski.security.config.mfa.MfaPolicy policy) {
        int offered = registry.offered().size();
        for (String role : java.util.List.of("USER", "MODERATOR", "ADMIN")) {
            int required = policy.requiredFactorCount(java.util.Set.of(role));
            if (required > offered) {
                throw new IllegalStateException(("security.mfa.min.factors." + role.toLowerCase(java.util.Locale.ROOT)
                        + " is " + required + ", but this deployment offers only " + offered
                        + " factor" + (offered == 1 ? "" : "s") + " (" + registry.offered()
                        + ") - a " + role + " could never comply, and would be locked out of every"
                        + " guarded endpoint including the one that would put the number back"));
            }
        }
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor enrolFactor(
            com.jrobertgardzinski.security.usecase.mfa.FactorRegistry factorRegistry,
            com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository enrolmentChallengeRepository,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor(
                factorRegistry, enrolmentChallengeRepository, sessionElevation);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment confirmEnrolment(
            com.jrobertgardzinski.security.usecase.mfa.FactorRegistry factorRegistry,
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository enrolmentChallengeRepository) {
        return new com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment(
                factorRegistry, enrolledFactorRepository, enrolmentChallengeRepository);
    }

    /** The factor chain, shared by password sign-in, federated sign-in and the continuation. */
    @Singleton
    com.jrobertgardzinski.security.usecase.mfa.MfaChain mfaChain(
            com.jrobertgardzinski.security.usecase.mfa.FactorRegistry factorRegistry,
            com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig challengeCodeConfig,
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            com.jrobertgardzinski.security.usecase.mfa.RecoveryCodeHasher recoveryCodeHasher,
            Clock clock,
            @io.micronaut.context.annotation.Value("${security.mfa.ticket-ttl-minutes:10}") int ticketTtlMinutes) {
        return new com.jrobertgardzinski.security.usecase.mfa.MfaChain(
                factorRegistry, challengeCodeConfig, enrolledFactorRepository, recoveryCodeHasher, clock,
                ticketTtlMinutes);
    }

    @Context
    com.jrobertgardzinski.security.config.mfa.RecoveryCodeConfig recoveryCodeConfig(Configuration configuration) {
        return new com.jrobertgardzinski.security.config.mfa.RecoveryCodeConfig(
                configuration.boundOver(RecoveryCodeCount.DEFAULT),
                configuration.boundOver(RecoveryCodeLength.DEFAULT));
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes mintRecoveryCodes(
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            com.jrobertgardzinski.security.usecase.mfa.RecoveryCodeHasher recoveryCodeHasher,
            com.jrobertgardzinski.security.config.mfa.RecoveryCodeConfig recoveryCodeConfig) {
        return new com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes(
                enrolledFactorRepository, recoveryCodeHasher, recoveryCodeConfig);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.GenerateRecoveryCodes generateRecoveryCodes(
            com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes mintRecoveryCodes,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new com.jrobertgardzinski.security.orchestration.mfa.GenerateRecoveryCodes(
                mintRecoveryCodes, sessionElevation);
    }

    // ---- sign-in: the steps both halves share, then the two scenarios ----

    @Singleton
    com.jrobertgardzinski.security.usecase.authentication.GenerateSession generateSession(
            SessionRepository sessionRepository,
            Clock clock,
            SessionTokensConfig sessionTokensConfig,
            AccessTokenMintPort accessTokenMint) {
        return new com.jrobertgardzinski.security.usecase.authentication.GenerateSession(sessionRepository, clock, sessionTokensConfig, accessTokenMint);
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords updateBruteForceRecords(
            RejectedAuthenticationRepository rejectedAuthenticationRepository,
            Clock clock) {
        return new com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords(rejectedAuthenticationRepository, clock);
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.authentication.RequireVerifiedEmail requireVerifiedEmail(UserRepository userRepository) {
        return new com.jrobertgardzinski.security.usecase.authentication.RequireVerifiedEmail(userRepository);
    }

    @Singleton
    Authentication authentication(
            UserRepository userRepository,
            RejectedAuthenticationRepository rejectedAuthenticationRepository,
            AuthenticationBlockRepository authenticationBlockRepository,
            com.jrobertgardzinski.security.usecase.password.VerifyPassword verifyPassword,
            BruteForceConfig bruteForceConfig,
            Clock clock,
            BlockDurationPolicy blockDurationPolicy,
            com.jrobertgardzinski.security.usecase.authentication.RequireVerifiedEmail requireVerifiedEmail,
            com.jrobertgardzinski.security.usecase.authentication.GenerateSession generateSession,
            com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords updateBruteForceRecords,
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
            com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain openMfaChain,
            @Named("authentication") SourceThrottle throttle) {
        return new Authentication(
                new com.jrobertgardzinski.security.usecase.authentication.BruteForceGuard(
                        rejectedAuthenticationRepository, authenticationBlockRepository,
                        clock, bruteForceConfig, blockDurationPolicy),
                verifyPassword,
                userRepository,
                requireVerifiedEmail,
                generateSession,
                // no block repository here: a success clears this pair's failures and never a
                // placed block, which would hand the amnesty straight back
                new com.jrobertgardzinski.security.usecase.authentication.CleanBruteForceRecords(rejectedAuthenticationRepository),
                updateBruteForceRecords,
                enrolledFactorRepository,
                openMfaChain,
                throttle);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication continueAuthentication(
            UserRepository userRepository,
            com.jrobertgardzinski.security.usecase.mfa.MfaChain mfaChain,
            com.jrobertgardzinski.security.usecase.mfa.PendingAuthenticationRepository pendingAuthenticationRepository,
            Clock clock,
            com.jrobertgardzinski.security.usecase.authentication.RequireVerifiedEmail requireVerifiedEmail,
            com.jrobertgardzinski.security.usecase.authentication.GenerateSession generateSession,
            com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords updateBruteForceRecords,
            @Named("authentication") SourceThrottle throttle) {
        return new com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication(
                new com.jrobertgardzinski.security.usecase.mfa.PresentProof(mfaChain, pendingAuthenticationRepository, clock),
                generateSession,
                new com.jrobertgardzinski.security.usecase.authentication.AccountStillSignsIn(userRepository, requireVerifiedEmail),
                updateBruteForceRecords,
                throttle);
    }

    @Singleton
    RefreshSession refreshSession(
            SessionRepository sessionRepository,
            Clock clock,
            SessionTokensConfig sessionTokensConfig,
            AccessTokenMintPort accessTokenMint,
            com.jrobertgardzinski.security.config.session.vo.MaxSessionLifetimeHours maxLifetime) {
        return new RefreshSession(sessionRepository, clock, sessionTokensConfig, accessTokenMint,
                java.time.Duration.ofHours(maxLifetime.value()));
    }

    /**
     * The ceiling on a whole sign-in, from the deployment's property over the code default.
     *
     * <p>Two levels, like the token validities beside it: how long a session may live is a
     * deployment's policy, and a live one would let whoever holds an admin session at the time sign
     * everybody else out.
     */
    @Context
    com.jrobertgardzinski.security.config.session.vo.MaxSessionLifetimeHours maxSessionLifetimeHours(
            Configuration configuration) {
        return configuration.boundOver(
                com.jrobertgardzinski.security.config.session.vo.MaxSessionLifetimeHours.DEFAULT);
    }

    @Singleton
    Authorize authorize(SessionRepository sessionRepository, Clock clock) {
        return new Authorize(sessionRepository, clock);
    }

    @Singleton
    Logout logout(SessionRepository sessionRepository) {
        return new Logout(sessionRepository);
    }

    @Singleton
    RevokeAllSessions revokeAllSessions(SessionRepository sessionRepository) {
        return new RevokeAllSessions(sessionRepository);
    }

    @Singleton
    ListActiveSessions listActiveSessions(SessionRepository sessionRepository) {
        return new ListActiveSessions(sessionRepository);
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.verification.StartEmailVerification startEmailVerification(
            UserRepository userRepository,
            EmailVerificationNotifier notifier) {
        return new com.jrobertgardzinski.security.usecase.verification.StartEmailVerification(userRepository, notifier);
    }

    @Singleton
    RequestEmailVerification requestEmailVerification(
            UserRepository userRepository,
            com.jrobertgardzinski.security.usecase.verification.StartEmailVerification startEmailVerification,
            @Named("verification") SourceThrottle throttle) {
        return new RequestEmailVerification(userRepository, startEmailVerification, throttle);
    }

    @Singleton
    VerifyEmail verifyEmail(UserRepository userRepository,
                            @io.micronaut.context.annotation.Value(
                                    "${security.verification.ttl-hours:48}") int verificationTtlHours,
                            Clock clock) {
        // Two days by default, and the number is a trade rather than a convention: shorter and a
        // link read on Monday morning is dead, longer and an address somebody mistyped stays
        // claimable for a week. The password reset (1 h) and the e-mail change (24 h) are shorter
        // because what they open is bigger.
        return new VerifyEmail(userRepository,
                java.time.Duration.ofHours(verificationTtlHours), clock);
    }

    @Singleton
    RequestPasswordReset requestPasswordReset(
            MailedLinkRepository mailedLinkRepository,
            com.jrobertgardzinski.security.domain.repository.UserRepository users,
            PasswordResetNotifier notifier,
            @Named("password-reset") SourceThrottle throttle) {
        return new RequestPasswordReset(mailedLinkRepository, users, notifier, throttle);
    }

    @Singleton
    ResetPassword resetPassword(MailedLinkRepository mailedLinkRepository, UserRepository userRepository,
                                CreatePasswordHash createPasswordHash,
                                SessionRepository sessions,
                                @io.micronaut.context.annotation.Value("${security.password-reset.ttl-minutes:60}")
                                int resetTtlMinutes,
                                Clock clock) {
        return new ResetPassword(mailedLinkRepository, userRepository,
                createPasswordHash,
                sessions, java.time.Duration.ofMinutes(resetTtlMinutes), clock);
    }

    @Context
    com.jrobertgardzinski.security.config.mfa.MfaPolicy mfaPolicy(Configuration configuration) {
        return new com.jrobertgardzinski.security.config.mfa.MfaPolicy(
                configuration.boundOver(UserMinFactors.DEFAULT),
                configuration.boundOver(ModeratorMinFactors.DEFAULT),
                configuration.boundOver(AdminMinFactors.DEFAULT));
    }

    /**
     * The step-up requirement per action, one ladder per entry of the {@link StepUpAction}
     * catalogue: the deployment's property ({@code security.step.up.<action>}) over the requirement
     * the code ships. A property that is not NONE, SECOND_FACTORS or FULL_CHAIN fails the boot,
     * by name; an action the catalogue does not know does not compile.
     */
    @Context
    com.jrobertgardzinski.security.config.mfa.StepUpPolicy stepUpPolicy(Configuration configuration) {
        java.util.List<com.jrobertgardzinski.security.config.mfa.StepUpFor> requirements = new java.util.ArrayList<>();
        for (StepUpAction action : StepUpAction.values()) {
            requirements.add(configuration.boundOver(com.jrobertgardzinski.security.config.mfa.StepUpFor.shipped(action)));
        }
        return com.jrobertgardzinski.security.config.mfa.StepUpPolicy.of(requirements);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.StepUp stepUp(
            com.jrobertgardzinski.security.config.mfa.StepUpPolicy stepUpPolicy,
            com.jrobertgardzinski.security.usecase.password.VerifyPassword verifyPassword,
            UserRepository userRepository,
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactors,
            com.jrobertgardzinski.security.usecase.mfa.MfaChain mfaChain,
            com.jrobertgardzinski.security.usecase.mfa.StepUpRepository stepUpRepository,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation,
            @Named("step-up") SourceThrottle throttle) {
        return new com.jrobertgardzinski.security.orchestration.mfa.StepUp(
                stepUpPolicy, verifyPassword, userRepository, enrolledFactors,
                mfaChain, stepUpRepository, sessionElevation, throttle);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp continueStepUp(
            com.jrobertgardzinski.security.usecase.mfa.MfaChain mfaChain,
            com.jrobertgardzinski.security.usecase.mfa.StepUpRepository stepUpRepository,
            com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation,
            @Named("step-up") SourceThrottle throttle,
            Clock clock) {
        return new com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp(
                new com.jrobertgardzinski.security.usecase.mfa.PresentProof(mfaChain, stepUpRepository.chains(), clock),
                stepUpRepository, sessionElevation, throttle);
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.mfa.MfaCompliance mfaCompliance(
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactors,
            UserRepository userRepository,
            com.jrobertgardzinski.security.config.mfa.MfaPolicy mfaPolicy,
            @io.micronaut.context.annotation.Value("${security.bootstrap-admins:}") java.util.List<String> bootstrapAdmins) {
        return new com.jrobertgardzinski.security.usecase.mfa.MfaCompliance(
                enrolledFactors, userRepository, mfaPolicy, java.util.Set.copyOf(bootstrapAdmins));
    }

    /**
     * The one judge of "is this the account's own password", shared by sign-in, change-password and
     * step-up, so all three answer an unknown address in the same time as a known one.
     */
    @Singleton
    com.jrobertgardzinski.security.usecase.password.VerifyPassword verifyPassword(
            UserRepository userRepository, HashAlgorithmPort hashAlgorithm) {
        return new com.jrobertgardzinski.security.usecase.password.VerifyPassword(userRepository, hashAlgorithm);
    }

    /**
     * The one way a factor chain is opened, shared by password and federated sign-in: it demands
     * the source, so a wrong proof is always charged to the pair it came from.
     */
    @Singleton
    com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain openMfaChain(
            com.jrobertgardzinski.security.usecase.mfa.MfaChain mfaChain,
            com.jrobertgardzinski.security.usecase.mfa.PendingAuthenticationRepository pendingAuthenticationRepository) {
        return new com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain(mfaChain, pendingAuthenticationRepository);
    }

    @Singleton
    ChangePassword changePassword(UserRepository userRepository,
                                  com.jrobertgardzinski.security.usecase.password.VerifyPassword verifyPassword,
                                  SessionRepository sessions, CreatePasswordHash createPasswordHash,
                                  @Named("change-password") SourceThrottle changePasswordThrottle) {
        return new ChangePassword(userRepository, verifyPassword, createPasswordHash, sessions,
                changePasswordThrottle);
    }

    @Singleton
    RequestEmailChange requestEmailChange(UserRepository userRepository,
                                          MailedLinkRepository mailedLinkRepository,
                                          EmailVerificationNotifier notifier, AdmitEmail admitEmail,
                                          com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation,
                                          com.jrobertgardzinski.security.usecase.registration.RegistrationNoticeNotifier registrationNoticeNotifier) {
        // the same judge Register is given: one deployment, one answer to "may this address hold
        // an account here"
        return new RequestEmailChange(userRepository, mailedLinkRepository, notifier, admitEmail,
                sessionElevation, registrationNoticeNotifier);
    }

    @Singleton
    ConfirmEmailChange confirmEmailChange(MailedLinkRepository mailedLinkRepository, UserRepository userRepository,
                                          com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository
                                                  enrolledFactorRepository,
                                          SessionRepository sessionRepository,
                                          @io.micronaut.context.annotation.Value(
                                                  "${security.email-change.ttl-minutes:1440}")
                                          int changeTtlMinutes,
                                          Clock clock) {
        return new ConfirmEmailChange(mailedLinkRepository, userRepository,
                enrolledFactorRepository, sessionRepository,
                java.time.Duration.ofMinutes(changeTtlMinutes), clock);
    }

    @Singleton
    DeleteAccount deleteAccount(UserRepository userRepository, SessionRepository sessionRepository,
                                com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactorRepository,
                                MailedLinkRepository mailedLinkRepository) {
        return new DeleteAccount(userRepository, sessionRepository,
                enrolledFactorRepository, mailedLinkRepository);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.account.DeleteNeverVerifiedAccount deleteNeverVerifiedAccount(
            DeleteAccount deleteAccount) {
        return new com.jrobertgardzinski.security.orchestration.account.DeleteNeverVerifiedAccount(deleteAccount);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.federation.FederatedSignIn federatedSignIn(
            UserRepository userRepository,
            SessionRepository sessionRepository,
            HashAlgorithmPort hashAlgorithm,
            SessionTokensConfig sessionTokensConfig,
            Clock clock,
            AccessTokenMintPort accessTokenMint,
            com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository enrolledFactors,
            com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain openMfaChain) {
        return new com.jrobertgardzinski.security.orchestration.federation.FederatedSignIn(
                userRepository,
                sessionRepository, hashAlgorithm, sessionTokensConfig, clock, accessTokenMint,
                enrolledFactors, openMfaChain);
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.account.CloseAccount closeAccount(UserRepository userRepository,
                                                                             SessionRepository sessionRepository,
                                                                             ContentPurge saga) {
        return new com.jrobertgardzinski.security.usecase.account.CloseAccount(userRepository, sessionRepository, saga);
    }

    @Singleton
    StartAccountDeletion startAccountDeletion(UserRepository userRepository,
                                              com.jrobertgardzinski.security.usecase.account.CloseAccount closeAccount,
                                              RequireRole requireRole,
                                              com.jrobertgardzinski.security.usecase.mfa.SessionElevation sessionElevation) {
        return new StartAccountDeletion(userRepository, closeAccount, requireRole, sessionElevation);
    }

    @Singleton
    com.jrobertgardzinski.security.config.account.AccountDeletionConfig accountDeletionConfig(
            // The safety net must fire well AFTER the portal's own worst case, so the portal's
            // verdict wins the race and this net is left for what it is FOR: a coordinator that
            // died, not a slow participant.
            //
            // 12m, and the number is derived rather than felt. The portal's sweeper measures its
            // purge timeout from the last command the participant actually RECEIVED (P18), so a
            // silent participant costs 120s per delivered command and the whole case takes
            // purgeTimeout x (retries + 1) = 120s x 4 = 8 minutes, plus a 15s sweep and the mail
            // road. The old default of 5m predates that change and had quietly become the FIRST of
            // the two to fire: measured on the live stack 2026-08-08, the account came back at
            // ~5 min and its content only at ~8. Nobody decided that; it was the sum of two
            // timeouts nobody re-read together.
            //
            // Raising this is the cheaper half of the fix. The expensive half would be teaching the
            // two services about each other's clocks, and they are deliberately independent — so
            // the rule is written down instead: this value stays above the portal's
            // OFFBOARDING_PURGE_TIMEOUT_SEC x (OFFBOARDING_MAX_PURGE_RETRIES+1).
            @io.micronaut.context.annotation.Value("${account-deletion.purge-timeout:12m}") java.time.Duration purgeTimeout,
            // An identity-only deployment (no portal, e.g. security + the F1 game) sets this to
            // false: there is no content to purge anywhere, so the account deletes immediately.
            @io.micronaut.context.annotation.Value("${account-deletion.await-portal-purge:true}") boolean awaitPortalPurge) {
        return new com.jrobertgardzinski.security.config.account.AccountDeletionConfig(purgeTimeout, awaitPortalPurge);
    }

    @Singleton
    com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion beginAccountDeletion(
            com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository accountDeletionSagaRepository,
            com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer closureAnnouncer,
            DeleteAccount deleteAccount,
            UserRepository userRepository,
            com.jrobertgardzinski.security.config.account.AccountDeletionConfig accountDeletionConfig,
            Clock clock) {
        return new com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion(
                accountDeletionSagaRepository, closureAnnouncer, deleteAccount,
                userRepository, accountDeletionConfig, clock);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.account.CompletePurge completePurge(
            com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository accountDeletionSagaRepository,
            UserRepository userRepository,
            DeleteAccount deleteAccount,
            com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer closureAnnouncer,
            Clock clock) {
        return new com.jrobertgardzinski.security.orchestration.account.CompletePurge(
                accountDeletionSagaRepository, userRepository, deleteAccount, closureAnnouncer, clock);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.account.CompensatePurge compensatePurge(
            com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository accountDeletionSagaRepository,
            UserRepository userRepository,
            com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer closureAnnouncer,
            Clock clock) {
        return new com.jrobertgardzinski.security.orchestration.account.CompensatePurge(
                accountDeletionSagaRepository, userRepository, closureAnnouncer, clock);
    }

    @Singleton
    com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges compensateOverduePurges(
            com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository accountDeletionSagaRepository,
            UserRepository userRepository,
            com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer closureAnnouncer,
            com.jrobertgardzinski.security.config.account.AccountDeletionConfig accountDeletionConfig,
            Clock clock) {
        return new com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges(
                accountDeletionSagaRepository, userRepository, closureAnnouncer, accountDeletionConfig, clock);
    }
}
