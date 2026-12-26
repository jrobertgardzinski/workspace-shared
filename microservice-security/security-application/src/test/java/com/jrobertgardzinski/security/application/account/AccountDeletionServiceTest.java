package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryInbox;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.OneShotElevations;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.domain.vo.DeletionInitiator;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;
import com.jrobertgardzinski.security.orchestration.account.DeleteNeverVerifiedAccount;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.FakeAccountDeletionSagaRepository;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.usecase.roles.BootstrapAdmins;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is which of the
 * two roads a request is on, your own account or somebody else's, and what each road asks for
 * before the account is locked. The saga's later steps it only hands on: it builds the address and
 * the saga answers.
 */
class AccountDeletionServiceTest {

    private static final String OWNER = "owner@example.com";
    private static final String ADMIN = "admin@example.com";
    private static final String PASSWORD = "StrongPassword1!";
    private static final String ACCESS_TOKEN = "the-access-token";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeTransactions transactions = new FakeTransactions();
    private final FakeUserRepository users = new FakeUserRepository(transactions, clock);
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    private final OneShotElevations elevations = new OneShotElevations();
    /** What the content services were asked to purge. */
    private final List<AccountClosure> begun = new ArrayList<>();
    /** Who was told their account is gone, and who was apologised to. */
    private final List<String> goodbyes = new ArrayList<>();
    private final List<String> apologies = new ArrayList<>();
    /** What the content services were told about the account. */
    private final List<String> answers = new ArrayList<>();
    private boolean deletionBreaks;

    private final DeleteAccount deleteAccount = new DeleteAccount(
            users,
            new FakeSessionRepository(clock),
            new FakeEnrolledFactorRepository(),
            new FakeMailedLinkRepository(clock));

    private final FakeAccountDeletionSagaRepository sagaRepository = new FakeAccountDeletionSagaRepository(transactions);
    private final AccountDeletionConfig config = new AccountDeletionConfig(Duration.ofMinutes(12), true);
    private final ClosureAnnouncer announcer = new ClosureAnnouncer() {
        @Override
        public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
        }

        @Override
        public void accountGone(UUID portalCase, Email account) {
            answers.add("gone " + portalCase);
        }

        @Override
        public void accountStays(UUID portalCase, Email account) {
            answers.add("stays " + portalCase);
        }

        @Override
        public void goodbye(Email to) {
            if (deletionBreaks) {
                throw new IllegalStateException("the deletion breaks on its way to the commit");
            }
            goodbyes.add(to.value());
        }

        @Override
        public void apology(Email to) {
            apologies.add(to.value());
        }
    };
    private final BeginAccountDeletion beginAccountDeletion = new BeginAccountDeletion(
            sagaRepository, announcer, deleteAccount, users, config, clock);

    private final AccountDeletionService service = new AccountDeletionService(
            new StartAccountDeletion(
                    users,
                    new com.jrobertgardzinski.security.usecase.account.CloseAccount(
                            users, new FakeSessionRepository(clock), begun::add),
                    new RequireRole(
                            BootstrapAdmins.of(List.of(ADMIN)),
                            email -> users.findBy(email).map(User::roles).orElse(Set.of())),
                    elevations),
            new DeleteNeverVerifiedAccount(deleteAccount),
            new OrchestrationRunner(transactions, OrchestrationListener.NONE, new InMemoryInbox(transactions)),
            new CompletePurge(sagaRepository, users, deleteAccount, announcer, clock),
            new CompensatePurge(sagaRepository, users, announcer, clock),
            new CompensateOverduePurges(sagaRepository, users, announcer, config, clock));

    private void anAccountOf(String email) {
        users.save(new User(Email.of(email), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
    }

    @Test
    void closing_your_own_account_needs_a_fresh_elevation_and_then_locks_it() {
        anAccountOf(OWNER);

        StartAccountDeletion.Result.StepUpRequired refused = assertInstanceOf(
                StartAccountDeletion.Result.StepUpRequired.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), OWNER, Optional.empty()));
        assertEquals(StepUpAction.DELETE_ACCOUNT, refused.action());
        assertFalse(users.isPendingDeletion(Email.of(OWNER)));

        elevations.elevate(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT);
        assertInstanceOf(
                StartAccountDeletion.Result.OwnAccountClosing.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), OWNER, Optional.empty()));

        assertTrue(users.isPendingDeletion(Email.of(OWNER)));
        assertEquals(DeletionInitiator.SELF, begun.get(0).requestedBy());
    }

    @Test
    void a_request_to_be_forgotten_states_no_conditions_even_when_it_sends_some() {
        anAccountOf(OWNER);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT);

        // not even an over-wide map is looked at: nothing in it could change the outcome
        assertInstanceOf(
                StartAccountDeletion.Result.OwnAccountClosing.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), OWNER, Optional.of(anOverWidePurgeMap())));

        assertEquals(PurgeChoices.serviceDefaults(), begun.get(0).choices());
    }

    @Test
    void the_same_account_spelled_differently_is_still_your_own_and_travels_under_the_tokens_spelling() {
        anAccountOf(OWNER);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT);

        assertInstanceOf(
                StartAccountDeletion.Result.OwnAccountClosing.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), "OWNER@EXAMPLE.COM", Optional.empty()));

        assertEquals(OWNER, begun.get(0).target().value());
    }

    @Test
    void closing_somebody_elses_account_is_an_administrators_and_a_non_admin_learns_only_that() {
        anAccountOf(OWNER);
        anAccountOf("stranger@example.com");
        elevations.elevate(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_DELETE_ACCOUNT);

        assertInstanceOf(
                StartAccountDeletion.Result.NotAnAdmin.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), "stranger@example.com", Optional.empty()));
        // not even whether the address they named exists
        assertInstanceOf(
                StartAccountDeletion.Result.NotAnAdmin.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), "nobody@example.com", Optional.empty()));

        assertTrue(begun.isEmpty());
        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_DELETE_ACCOUNT));
    }

    @Test
    void an_administrator_steps_up_for_that_very_action_and_may_say_what_happens_to_the_content() {
        anAccountOf(ADMIN);
        anAccountOf(OWNER);
        // the elevation for closing one's OWN account does not open somebody else's
        elevations.elevate(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT);

        StartAccountDeletion.Result.StepUpRequired refused = assertInstanceOf(
                StartAccountDeletion.Result.StepUpRequired.class,
                service.start(ADMIN, Optional.of(ACCESS_TOKEN), OWNER, Optional.empty()));
        assertEquals(StepUpAction.ADMIN_DELETE_ACCOUNT, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_DELETE_ACCOUNT);
        StartAccountDeletion.Result.SomebodyElsesClosing closing = assertInstanceOf(
                StartAccountDeletion.Result.SomebodyElsesClosing.class,
                service.start(ADMIN, Optional.of(ACCESS_TOKEN), OWNER, Optional.of(Map.of("memes", "KEEP_POPULAR_ANONYMIZED:100"))));

        assertEquals(OWNER, closing.user().value());
        assertEquals(ADMIN, closing.administrator().value());
        assertTrue(users.isPendingDeletion(Email.of(OWNER)));
        assertEquals(DeletionInitiator.ADMIN, begun.get(0).requestedBy());
        assertEquals(Map.of("memes", "KEEP_POPULAR_ANONYMIZED:100"), begun.get(0).choices().rules());
    }

    @Test
    void a_purge_map_too_wide_to_travel_is_refused_before_the_elevation_is_spent() {
        anAccountOf(ADMIN);
        anAccountOf(OWNER);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_DELETE_ACCOUNT);

        assertInstanceOf(
                StartAccountDeletion.Result.InvalidPurgeChoices.class,
                service.start(ADMIN, Optional.of(ACCESS_TOKEN), OWNER, Optional.of(anOverWidePurgeMap())));

        assertTrue(begun.isEmpty());
        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.ADMIN_DELETE_ACCOUNT));
    }

    @Test
    void an_address_nobody_holds_starts_no_saga() {
        anAccountOf(ADMIN);
        elevations.elevate(ACCESS_TOKEN, StepUpAction.ADMIN_DELETE_ACCOUNT);

        assertInstanceOf(
                StartAccountDeletion.Result.NoSuchUser.class,
                service.start(ADMIN, Optional.of(ACCESS_TOKEN), "nobody@example.com", Optional.empty()));

        assertTrue(begun.isEmpty());
    }

    @Test
    void an_address_that_cannot_be_constructed_is_said_before_anything_else() {
        anAccountOf(OWNER);

        assertInstanceOf(
                StartAccountDeletion.Result.InvalidEmail.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), "not-an-address", Optional.empty()));
    }

    /** The account is locked and its deletion announced, as a start leaves it. */
    private void aDeletionUnderWayFor(String email) {
        anAccountOf(email);
        users.markPendingDeletion(Email.of(email));
        beginAccountDeletion.execute(AccountClosure.requestedByOwner(Email.of(email)));
    }

    @Test
    void the_content_services_confirmation_deletes_the_account_and_a_repeat_settles_nothing() {
        aDeletionUnderWayFor(OWNER);

        assertInstanceOf(
                CompletePurge.Result.Completed.class,
                service.completePurge(Optional.empty(), Optional.of(OWNER)));
        assertInstanceOf(
                CompletePurge.Result.NoRunningDeletion.class,
                service.completePurge(Optional.empty(), Optional.of(OWNER)));

        assertTrue(users.findBy(Email.of(OWNER)).isEmpty());
        assertEquals(List.of(OWNER), goodbyes);
    }

    @Test
    void an_outcome_message_delivered_twice_is_acted_on_once() {
        aDeletionUnderWayFor(OWNER);

        assertEquals(
                new OrchestrationRunner.Delivery.Handled<>(new CompletePurge.Result.Completed()),
                service.completePurgeOnce("outcome-1", Optional.empty(), Optional.of(OWNER)));
        assertEquals(
                new OrchestrationRunner.Delivery.Duplicate<>(),
                service.completePurgeOnce("outcome-1", Optional.empty(), Optional.of(OWNER)));

        assertEquals(List.of(OWNER), goodbyes, "one goodbye for one outcome");
    }

    @Test
    void with_the_content_hidden_the_account_goes_and_the_content_services_hear_it() {
        aDeletionUnderWayFor(OWNER);
        UUID portalCase = UUID.randomUUID();

        service.deleteOrKeep("hidden-1", portalCase, Optional.empty(), Optional.of(OWNER));

        assertTrue(users.findBy(Email.of(OWNER)).isEmpty());
        assertEquals(List.of("gone " + portalCase), answers);
        assertEquals(List.of(OWNER), goodbyes);
    }

    @Test
    void an_account_that_cannot_be_deleted_is_unlocked_and_the_content_services_hear_that_it_stays() {
        aDeletionUnderWayFor(OWNER);
        UUID portalCase = UUID.randomUUID();
        deletionBreaks = true;

        assertInstanceOf(
                OrchestrationRunner.Attempt.FellBack.class,
                service.deleteOrKeep("hidden-1", portalCase, Optional.empty(), Optional.of(OWNER)));

        assertTrue(users.findBy(Email.of(OWNER)).isPresent());
        assertFalse(users.isPendingDeletion(Email.of(OWNER)));
        assertEquals(List.of("stays " + portalCase), answers);
        assertEquals(List.of(OWNER), apologies);
        assertTrue(goodbyes.isEmpty());
    }

    @Test
    void content_hidden_after_the_deletion_was_given_up_on_comes_back() {
        aDeletionUnderWayFor(OWNER);
        clock.advance(Duration.ofMinutes(13));
        service.compensateOverdue();
        UUID portalCase = UUID.randomUUID();

        service.deleteOrKeep("hidden-1", portalCase, Optional.empty(), Optional.of(OWNER));

        assertTrue(users.findBy(Email.of(OWNER)).isPresent());
        assertEquals(List.of("stays " + portalCase), answers);
    }

    @Test
    void the_content_services_failure_unlocks_the_account() {
        aDeletionUnderWayFor(OWNER);

        assertInstanceOf(
                CompensatePurge.Result.Compensated.class,
                service.compensate(Optional.empty(), Optional.of(OWNER)));

        assertFalse(users.isPendingDeletion(Email.of(OWNER)));
        assertEquals(List.of(OWNER), apologies);
    }

    @Test
    void an_outcome_whose_address_is_not_one_is_a_refusal_not_an_exception() {
        aDeletionUnderWayFor(OWNER);

        // "null" is what a missing field becomes on its way out of the listener
        assertInstanceOf(
                CompletePurge.Result.UnreadableEmail.class,
                service.completePurge(Optional.empty(), Optional.of("null")));
        assertInstanceOf(
                CompensatePurge.Result.UnreadableEmail.class,
                service.compensate(Optional.empty(), Optional.of("null")));

        assertTrue(users.isPendingDeletion(Email.of(OWNER)), "nothing was settled");
    }

    @Test
    void deletions_nobody_answered_for_come_back_as_their_addresses() {
        aDeletionUnderWayFor(OWNER);
        clock.advance(Duration.ofMinutes(13));

        assertEquals(List.of(Email.of(OWNER)), service.compensateOverdue().emails());
        assertEquals(List.of(), service.compensateOverdue().emails(), "each is unlocked once");

        assertFalse(users.isPendingDeletion(Email.of(OWNER)));
    }

    @Test
    void an_account_never_verified_is_deleted_outright_and_nobody_is_written_to() {
        anAccountOf(OWNER);

        service.deleteNeverVerified(OWNER);

        assertTrue(users.findBy(Email.of(OWNER)).isEmpty());
        assertTrue(goodbyes.isEmpty());
    }

    private static Map<String, String> anOverWidePurgeMap() {
        Map<String, String> purge = new HashMap<>();
        for (int axis = 0; axis <= PurgeChoices.MAX_AXES; axis++) {
            purge.put("axis-" + axis, "KEEP");
        }
        return purge;
    }
}
