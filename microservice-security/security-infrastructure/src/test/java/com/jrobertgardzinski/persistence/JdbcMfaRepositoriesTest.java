package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.TokenHashing;
import com.jrobertgardzinski.TotpSecretCipher;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.Challenge;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository.PendingEnrolment;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthenticationRepository;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.mfa.SpentTotpSteps;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository.StepUpPending;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.type.Argument;
import io.micronaut.transaction.TransactionOperations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The five MFA tables of V3 against a real PostgreSQL: the same contracts the in-memory twins
 * answer ({@code InMemoryMfaRepositoriesTest}), and then what only a database can be asked — what
 * the columns hold, what a rollback gives back, and what is left of a row once it has expired.
 *
 * <p>The adapters under the contracts are built here around a clock the test moves, from the
 * context's own repositories, cipher and transaction manager; the context's beans are checked
 * separately to be the very same classes, so the wiring and the behaviour are both covered.
 */
@Testcontainers(disabledWithoutDocker = true)
class JdbcMfaRepositoriesTest {

    private static final String SEED = "JBSWY3DPEHPK3PXP";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18-alpine");

    static ApplicationContext context;

    @BeforeAll
    static void startContext() {
        context = ApplicationContext.run(Map.of(
                "datasources.default.url", POSTGRES.getJdbcUrl(),
                "datasources.default.username", POSTGRES.getUsername(),
                "datasources.default.password", POSTGRES.getPassword(),
                "datasources.default.driver-class-name", "org.postgresql.Driver",
                "datasources.default.dialect", "POSTGRES",
                "flyway.datasources.default.enabled", true));
    }

    @AfterAll
    static void stopContext() {
        if (context != null) {
            context.close();
        }
    }

    private final MovableClock clock = new MovableClock();

    // ----------------------------------------------------------------- the production wiring

    @Test
    @DisplayName("with a datasource, every MFA port is served by its table")
    void the_tables_are_the_production_wiring() {
        assertThat(context.getBean(PendingAuthenticationRepository.class))
                .isInstanceOf(JdbcPendingAuthenticationRepository.class);
        assertThat(context.getBean(StepUpRepository.class)).isInstanceOf(JdbcStepUpRepository.class);
        assertThat(context.getBean(EnrolmentChallengeRepository.class))
                .isInstanceOf(JdbcEnrolmentChallengeRepository.class);
        assertThat(context.getBean(SessionElevation.class)).isInstanceOf(JdbcSessionElevation.class);
        assertThat(context.getBean(SpentTotpSteps.class)).isInstanceOf(JdbcSpentTotpSteps.class);
    }

    // ----------------------------------------------------------------- the contracts

    @Test
    @DisplayName("a sign-in in flight comes back as it was opened")
    void pending_round_trip() {
        PendingAuthenticationRepositoryContract.aChainComesBackAsItWasOpened(pendingStore(), factors(), clock);
        PendingAuthenticationRepositoryContract.aChainWithNoSourceAndNoChallengeStaysThatWay(
                pendingStore(), factors(), clock);
    }

    @Test
    @DisplayName("a sign-in's chain is changed in place and a closed ticket is gone")
    void pending_changes() {
        PendingAuthenticationRepositoryContract.aChangeIsWrittenBackAndAClosedTicketIsGone(
                pendingStore(), factors(), clock);
    }

    @Test
    @DisplayName("a sign-in past its window is as good as absent, on read")
    void pending_expiry() {
        PendingAuthenticationRepositoryContract.aTicketPastItsWindowIsAsGoodAsAbsent(
                pendingStore(), factors(), clock, () -> { });
    }

    @Test
    @DisplayName("twenty proofs at once spend twenty of a sign-in's attempts — the row lock decides")
    void pending_race() throws InterruptedException {
        PendingAuthenticationRepositoryContract.twentyProofsAtOnceSpendTwentyAttempts(
                pendingStore(), factors(), clock);
    }

    @Test
    @DisplayName("a step-up keeps its session and its action through every change of its chain")
    void step_up() {
        StepUpRepositoryContract.aStepUpComesBackWithItsSessionAndItsAction(stepUpStore(cipher()), factors(), clock);
        StepUpRepositoryContract.theChainChangesAndTheSessionStays(stepUpStore(cipher()), factors(), clock);
    }

    @Test
    @DisplayName("a step-up past its window is as good as absent, on read")
    void step_up_expiry() {
        StepUpRepositoryContract.aStepUpPastItsWindowIsAsGoodAsAbsent(
                stepUpStore(cipher()), factors(), clock, () -> { });
    }

    @Test
    @DisplayName("twenty proofs at once spend twenty of a step-up's attempts — the row lock decides")
    void step_up_race() throws InterruptedException {
        StepUpRepositoryContract.twentyProofsAtOnceSpendTwentyAttempts(stepUpStore(cipher()), factors(), clock);
    }

    @Test
    @DisplayName("a half-finished enrolment is kept per user and factor type")
    void enrolment() {
        EnrolmentChallengeRepositoryContract.anEnrolmentIsKeptPerUserAndFactorType(enrolmentStore(cipher()), clock);
    }

    @Test
    @DisplayName("an enrolment past its deadline is as good as absent, on read")
    void enrolment_expiry() {
        EnrolmentChallengeRepositoryContract.anEnrolmentPastItsDeadlineIsAsGoodAsAbsent(
                enrolmentStore(cipher()), clock, () -> { });
    }

    @Test
    @DisplayName("an elevation is for one token, one action and one use")
    void elevation() {
        SessionElevationContract.anElevationIsForOneTokenOneActionAndOneUse(elevations());
    }

    @Test
    @DisplayName("an elevation lasts its window and no longer, on read")
    void elevation_expiry() {
        SessionElevationContract.anElevationLastsItsWindowAndNoLonger(elevations(), clock, () -> { });
    }

    @Test
    @DisplayName("twenty requests carrying one elevation spend it once — one DELETE decides")
    void elevation_race() throws InterruptedException {
        SessionElevationContract.twentyRequestsOnOneElevationSpendItOnce(elevations());
    }

    @Test
    @DisplayName("a TOTP step is spent once, and every earlier one with it")
    void spent_steps() {
        SpentTotpStepsContract.aStepIsSpentOnceAndEveryEarlierOneWithIt(spentSteps(), clock);
        SpentTotpStepsContract.aStepOutsideTheWindowIsNobodysLiveCode(spentSteps(), clock);
    }

    @Test
    @DisplayName("twenty relays of one TOTP code win once — one upsert decides")
    void spent_steps_race() throws InterruptedException {
        SpentTotpStepsContract.twentyRelaysOfOneCodeWinOnce(spentSteps(), clock);
    }

    // ----------------------------------------------------------------- what only a table can be asked

    /**
     * The reason these became tables: a scenario consumes an elevation in the same transaction as
     * the change it guards, and when that transaction fails the change never happened. A map kept
     * the elevation spent anyway; a row comes back.
     */
    @Test
    @DisplayName("a rolled-back scenario gives back the elevation and the TOTP step it spent")
    void a_rollback_takes_back_what_the_scenario_spent() {
        Transactions transactions = context.getBean(Transactions.class);
        SessionElevation elevations = elevations();
        SpentTotpSteps steps = spentSteps();
        String token = "access-" + UUID.randomUUID();
        EnrolledFactor totp = new EnrolledFactor(PendingAuthenticationRepositoryContract.someone("rolled-back"),
                FactorType.TOTP, "authenticator app", 0, SEED);
        long step = clock.instant().getEpochSecond() / 30;
        elevations.elevate(token, StepUpAction.ADMIN_ROLES);

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            assertThat(elevations.consume(token, StepUpAction.ADMIN_ROLES)).isTrue();
            assertThat(steps.claim(totp, step)).isTrue();
            throw new IllegalStateException("the change the elevation guarded failed");
        })).hasMessageContaining("guarded failed");

        assertThat(elevations.consume(token, StepUpAction.ADMIN_ROLES))
                .as("the roles were never changed, so the re-proof was never used: SetUserRoles failing"
                        + " after its elevation must not make the administrator step up again")
                .isTrue();
        assertThat(steps.claim(totp, step))
                .as("the sign-in that spent the code never happened, so the owner's retry with the"
                        + " same code is not a replay")
                .isTrue();
    }

    @Test
    @DisplayName("no factor material, no access token and no ticket reaches a column in the clear")
    void what_the_columns_hold() throws SQLException {
        TotpSecretCipher cipher = cipher();
        Email user = PendingAuthenticationRepositoryContract.someone("at-rest");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, SEED);
        factors().enrol(totp);
        PendingAuthentication chain = new PendingAuthentication(user,
                Optional.of(new Source(IpAddress.of("198.51.100.30"), "at-rest/1.0")), List.of(totp), null, 5,
                LocalDateTime.now(clock).plusMinutes(10));
        String accessToken = "access-" + UUID.randomUUID();

        String signIn = pendingStore().open(chain);
        String stepUp = stepUpStore(cipher).open(new StepUpPending(user, accessToken, StepUpAction.DELETE_ACCOUNT, chain));
        elevations().elevate(accessToken, StepUpAction.DELETE_ACCOUNT);
        enrolmentStore(cipher).put(user, FactorType.TOTP, PendingEnrolment.beginning(SEED, null));
        enrolmentStore(cipher).put(user, FactorType.EMAIL_CODE, PendingEnrolment.beginning(user.value(),
                Challenge.secret("code-hash", LocalDateTime.now(clock).plusMinutes(5))));

        List<String> everything = new ArrayList<>();
        for (String table : List.of("pending_authentications", "step_up_tickets", "enrolment_challenges",
                "session_elevations", "spent_totp_steps")) {
            everything.addAll(rowsOf(table));
        }
        assertThat(everything)
                .as("a copy of these tables must not mint anybody's codes, present anybody's session"
                        + " or finish anybody's sign-in")
                .noneMatch(row -> row.contains(SEED))
                .noneMatch(row -> row.contains(accessToken))
                .noneMatch(row -> row.contains(signIn))
                .noneMatch(row -> row.contains(stepUp));

        assertThat(rowsOf("pending_authentications")).anyMatch(row -> row.contains(TokenHashing.hash(signIn)));
        assertThat(column("step_up_tickets", "access_token", "ticket_hash", TokenHashing.hash(stepUp)))
                .as("the one token that must come back out is ciphertext")
                .startsWith(TotpSecretCipher.MARKER);
        assertThat(column("session_elevations", "id", "id",
                TokenHashing.hash(accessToken) + "|" + StepUpAction.DELETE_ACCOUNT.wire()))
                .as("an elevation is found by the digest of the token, as a session is")
                .isNotNull();
        assertThat(column("enrolment_challenges", "secret_material", "id", user.value() + "|TOTP"))
                .as("a seed not yet enrolled is stored as an enrolled one is")
                .startsWith(TotpSecretCipher.MARKER);
        assertThat(column("enrolment_challenges", "secret_material", "id", user.value() + "|EMAIL_CODE"))
                .as("and an address as an enrolled one is — where the code is sent, not a secret")
                .isEqualTo(user.value());
    }

    @Test
    @DisplayName("a chain reads its factors as they are enrolled now, and one that is gone ends it")
    void a_chain_follows_its_factors() {
        Email user = PendingAuthenticationRepositoryContract.someone("re-enrolled");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 0, user.value());
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 1, SEED);
        factors().enrol(mail);
        factors().enrol(totp);
        PendingAuthenticationRepository store = pendingStore();
        String ticket = store.open(new PendingAuthentication(user, Optional.empty(), List.of(mail, totp), null, 5,
                LocalDateTime.now(clock).plusMinutes(10)));

        String newSeed = "KRUGS4ZANFZSAYJA";
        factors().enrol(new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 1, newSeed));
        assertThat(store.find(ticket).orElseThrow().remaining().get(1).secretMaterial())
                .as("the seed comes from enrolled_factors, decrypted there, and as it is now")
                .isEqualTo(newSeed);

        factors().remove(user, FactorType.EMAIL_CODE);
        assertThat(store.find(ticket))
                .as("a chain cannot ask for a factor that is no longer enrolled: start over")
                .isEmpty();
    }

    @Test
    @DisplayName("a row the key can no longer open is as good as absent")
    void a_rotated_key_loses_what_is_in_flight() {
        TotpSecretCipher otherKey = new TotpSecretCipher(
                Base64.getEncoder().encodeToString("another-key-for-the-same-table!!".getBytes()),
                context.getEnvironment());
        Email user = PendingAuthenticationRepositoryContract.someone("rotated");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, SEED);
        factors().enrol(totp);
        String ticket = stepUpStore(cipher()).open(new StepUpPending(user, "access-" + UUID.randomUUID(),
                StepUpAction.DELETE_ACCOUNT, new PendingAuthentication(user, Optional.empty(), List.of(totp), null,
                5, LocalDateTime.now(clock).plusMinutes(10))));
        enrolmentStore(cipher()).put(user, FactorType.TOTP, PendingEnrolment.beginning(SEED, null));

        assertThat(stepUpStore(otherKey).find(ticket))
                .as("the person steps up again — what a lost ticket has always cost").isEmpty();
        assertThat(enrolmentStore(otherKey).get(user, FactorType.TOTP))
                .as("and starts the enrolment again").isEmpty();
    }

    /**
     * Nothing sweeps these tables on a timer; each write takes a batch of expired rows with it.
     * Without that, every sign-in abandoned after the password step would leave an address and a
     * source behind for good, and every unspent elevation a digest of a live session.
     */
    @Test
    @DisplayName("expired rows go on the back of the next write")
    void expired_rows_are_deleted_by_later_writes() throws SQLException {
        Email user = PendingAuthenticationRepositoryContract.someone("swept");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, SEED);
        factors().enrol(totp);
        LocalDateTime now = LocalDateTime.now(clock);
        PendingAuthentication chain = new PendingAuthentication(user, Optional.empty(), List.of(totp), null, 5,
                now.plusMinutes(10));
        String token = "access-" + UUID.randomUUID();
        String signIn = pendingStore().open(chain);
        String stepUp = stepUpStore(cipher()).open(new StepUpPending(user, token, StepUpAction.DELETE_ACCOUNT, chain));
        elevations().elevate(token, StepUpAction.DELETE_ACCOUNT);
        enrolmentStore(cipher()).put(user, FactorType.TOTP, PendingEnrolment.beginning(SEED, null));
        assertThat(spentSteps().claim(totp, clock.instant().getEpochSecond() / 30)).isTrue();

        clock.advance(Duration.ofHours(2));
        Email later = PendingAuthenticationRepositoryContract.someone("later");
        EnrolledFactor latersTotp = new EnrolledFactor(later, FactorType.TOTP, "authenticator app", 0, SEED);
        factors().enrol(latersTotp);
        PendingAuthentication latersChain = new PendingAuthentication(later, Optional.empty(), List.of(latersTotp),
                null, 5, LocalDateTime.now(clock).plusMinutes(10));
        pendingStore().open(latersChain);
        stepUpStore(cipher()).open(new StepUpPending(later, "access-" + UUID.randomUUID(),
                StepUpAction.DELETE_ACCOUNT, latersChain));
        elevations().elevate("access-" + UUID.randomUUID(), StepUpAction.DELETE_ACCOUNT);
        enrolmentStore(cipher()).put(later, FactorType.TOTP, PendingEnrolment.beginning(SEED, null));
        spentSteps().claim(latersTotp, clock.instant().getEpochSecond() / 30);

        assertThat(column("pending_authentications", "ticket_hash", "ticket_hash", TokenHashing.hash(signIn))).isNull();
        assertThat(column("step_up_tickets", "ticket_hash", "ticket_hash", TokenHashing.hash(stepUp))).isNull();
        assertThat(column("session_elevations", "id", "id",
                TokenHashing.hash(token) + "|" + StepUpAction.DELETE_ACCOUNT.wire())).isNull();
        assertThat(column("enrolment_challenges", "id", "id", user.value() + "|TOTP")).isNull();
        assertThat(column("spent_totp_steps", "factor_id", "factor_id", user.value() + "|TOTP")).isNull();
    }

    // ----------------------------------------------------------------- the adapters, around this clock

    private JdbcPendingAuthenticationRepository pendingStore() {
        return new JdbcPendingAuthenticationRepository(context.getBean(PendingAuthenticationJdbcRepository.class),
                factors(), transactionOperations(), clock);
    }

    private JdbcStepUpRepository stepUpStore(TotpSecretCipher cipher) {
        return new JdbcStepUpRepository(context.getBean(StepUpTicketJdbcRepository.class), factors(), cipher,
                transactionOperations(), clock);
    }

    private JdbcEnrolmentChallengeRepository enrolmentStore(TotpSecretCipher cipher) {
        return new JdbcEnrolmentChallengeRepository(context.getBean(EnrolmentChallengeJdbcRepository.class), cipher,
                clock, EnrolmentChallengeRepositoryContract.WINDOW_MINUTES);
    }

    private JdbcSessionElevation elevations() {
        return new JdbcSessionElevation(context.getBean(SessionElevationJdbcRepository.class), clock,
                SessionElevationContract.WINDOW_MINUTES);
    }

    private JdbcSpentTotpSteps spentSteps() {
        return new JdbcSpentTotpSteps(context.getBean(SpentTotpStepJdbcRepository.class), clock);
    }

    private static EnrolledFactorRepository factors() {
        return context.getBean(EnrolledFactorRepository.class);
    }

    private static TotpSecretCipher cipher() {
        return context.getBean(TotpSecretCipher.class);
    }

    @SuppressWarnings("unchecked")
    private static TransactionOperations<Connection> transactionOperations() {
        return context.getBean(Argument.of(TransactionOperations.class, Connection.class));
    }

    // ----------------------------------------------------------------- the rows, read past the adapters

    private static List<String> rowsOf(String table) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement select = connection.prepareStatement("SELECT CAST(t AS text) FROM " + table + " t");
             ResultSet result = select.executeQuery()) {
            while (result.next()) {
                rows.add(result.getString(1));
            }
        }
        return rows;
    }

    /** One column of the row whose key column holds this value, or null when there is no such row. */
    private static String column(String table, String column, String keyColumn, String key) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement select = connection.prepareStatement(
                     "SELECT " + column + " FROM " + table + " WHERE " + keyColumn + " = ?")) {
            select.setString(1, key);
            try (ResultSet result = select.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }
}
