package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;
import org.mockito.Mockito;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@Epic("Use case")
@Feature("Account deletion saga")
class AccountDeletionSagaTest {

    private static final Email LEAVER = Email.of("leaver@example.com");
    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(12);

    /** A clock the examples move, because the safety net only fires once time has passed. */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-09-12T12:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }

        void advance(Duration by) { now = now.plus(by); }
    }

    /** What the saga said to the outside, in order. */
    private static final class RecordingAnnouncer implements ClosureAnnouncer {
        private final List<UUID> announcedSagas = new ArrayList<>();
        private final List<Optional<UserId>> announcedLeavers = new ArrayList<>();
        private final List<Email> goodbyes = new ArrayList<>();
        private final List<Email> apologies = new ArrayList<>();

        @Override
        public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
            announcedSagas.add(sagaId);
            announcedLeavers.add(leaver);
        }

        @Override
        public void goodbye(Email to) {
            goodbyes.add(to);
        }

        @Override
        public void apology(Email to) {
            apologies.add(to);
        }
    }

    private MovableClock clock;
    private FakeAccountDeletionSagaStore sagaStore;
    private RecordingAnnouncer announcer;
    private DeleteAccount deleteAccount;
    private FakeUserRepository userRepository;
    private User leaver;

    @BeforeTry
    void init() {
        clock = new MovableClock();
        sagaStore = new FakeAccountDeletionSagaStore();
        announcer = new RecordingAnnouncer();
        deleteAccount = Mockito.mock(DeleteAccount.class);
        userRepository = new FakeUserRepository(clock);
        leaver = userRepository.save(new User(LEAVER, new HashedPassword("hash:old")));
        // what StartAccountDeletion has done by the time the saga begins
        userRepository.markPendingDeletion(LEAVER);
    }

    private AccountDeletionSaga saga(boolean awaitPortalPurge) {
        return new AccountDeletionSaga(
                sagaStore,
                announcer,
                deleteAccount,
                userRepository,
                new AccountDeletionConfig(PURGE_TIMEOUT, awaitPortalPurge),
                clock);
    }

    private AccountDeletionSaga saga() {
        return saga(true);
    }

    private static AccountClosure closure() {
        return AccountClosure.requestedByOwner(LEAVER);
    }

    @Example
    @Label("Beginning opens the saga and announces the deletion with the leaver's identity")
    void beginning_announces_the_deletion() {
        AccountDeletionSaga.Begun begun = saga().begin(closure());

        assertInstanceOf(AccountDeletionSaga.Begun.Announced.class, begun);
        assertTrue(sagaStore.isRunning(LEAVER.value()));
        assertEquals(List.of(Optional.of(leaver.id())), announcer.announcedLeavers);
        verify(deleteAccount, never()).execute(any());
    }

    @Example
    @Label("An account this service cannot find is still announced, without an identity")
    void an_unknown_account_is_announced_without_an_identity() {
        Email stranger = Email.of("stranger@example.com");

        saga().begin(AccountClosure.requestedByOwner(stranger));

        assertEquals(List.of(Optional.empty()), announcer.announcedLeavers);
    }

    @Example
    @Label("A second request for the same address joins the deletion under way instead of announcing another")
    void a_second_request_joins_the_one_under_way() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());

        AccountDeletionSaga.Begun again = saga.begin(closure());

        assertInstanceOf(AccountDeletionSaga.Begun.AlreadyUnderWay.class, again);
        assertEquals(1, announcer.announcedSagas.size(), "one fact for one deletion");
    }

    @Example
    @Label("A deployment with no content services deletes the account at once and says goodbye")
    void without_content_services_the_account_goes_at_once() {
        AccountDeletionSaga.Begun begun = saga(false).begin(closure());

        assertInstanceOf(AccountDeletionSaga.Begun.DeletedAtOnce.class, begun);
        verify(deleteAccount).execute(LEAVER);
        assertEquals(List.of(LEAVER), announcer.goodbyes);
        assertTrue(announcer.announcedSagas.isEmpty(), "there is nobody to announce it to");
        assertFalse(sagaStore.isRunning(LEAVER.value()), "and no saga to wait on");
    }

    @Example
    @Label("A confirmed purge deletes the account for good and says goodbye, once")
    void a_confirmed_purge_completes_the_deletion_once() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());
        UUID sagaId = announcer.announcedSagas.get(0);

        AccountDeletionSaga.Completion first = saga.completePurge(sagaId, () -> LEAVER);
        AccountDeletionSaga.Completion duplicate = saga.completePurge(sagaId, () -> LEAVER);

        assertInstanceOf(AccountDeletionSaga.Completion.Completed.class, first);
        assertInstanceOf(AccountDeletionSaga.Completion.NoRunningDeletion.class, duplicate);
        verify(deleteAccount, times(1)).execute(LEAVER);
        assertEquals(List.of(LEAVER), announcer.goodbyes);
    }

    @Example
    @Label("An outcome that names no saga settles the one running for the address")
    void an_uncorrelated_outcome_settles_by_address() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());

        assertInstanceOf(
                AccountDeletionSaga.Completion.Completed.class,
                saga.completePurge(null, () -> LEAVER));
    }

    @Example
    @Label("A failed purge unlocks the account and apologises, once")
    void a_failed_purge_compensates_once() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());
        UUID sagaId = announcer.announcedSagas.get(0);

        AccountDeletionSaga.Compensation first = saga.compensate(sagaId, () -> LEAVER);
        AccountDeletionSaga.Compensation duplicate = saga.compensate(sagaId, () -> LEAVER);

        assertInstanceOf(AccountDeletionSaga.Compensation.Compensated.class, first);
        assertInstanceOf(AccountDeletionSaga.Compensation.NoRunningDeletion.class, duplicate);
        assertFalse(userRepository.isPendingDeletion(LEAVER), "the lock is rolled back");
        assertEquals(List.of(LEAVER), announcer.apologies);
        verify(deleteAccount, never()).execute(any());
    }

    @Example
    @Label("A confirmation arriving after the deletion was given up on is named apart, and deletes nothing")
    void a_confirmation_after_compensation_is_not_a_duplicate() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());
        UUID sagaId = announcer.announcedSagas.get(0);
        saga.compensate(sagaId, () -> LEAVER);

        AccountDeletionSaga.Completion late = saga.completePurge(sagaId, () -> LEAVER);

        assertInstanceOf(AccountDeletionSaga.Completion.ContentErasedAfterCompensation.class, late);
        verify(deleteAccount, never()).execute(any());
        assertTrue(announcer.goodbyes.isEmpty(), "the account still exists: nobody is told it is gone");
    }

    @Example
    @Label("No outcome in time unlocks the account and apologises; a deletion still within its time is left alone")
    void an_overdue_deletion_is_compensated() {
        Email patient = Email.of("patient@example.com");
        userRepository.save(new User(patient, new HashedPassword("hash:old")));
        userRepository.markPendingDeletion(patient);
        AccountDeletionSaga saga = saga();
        saga.begin(closure());
        clock.advance(PURGE_TIMEOUT.minusMinutes(1));
        saga.begin(AccountClosure.requestedByOwner(patient));
        clock.advance(Duration.ofMinutes(2));

        List<Email> unlocked = saga.compensateOverdue();

        assertEquals(List.of(LEAVER), unlocked);
        assertFalse(userRepository.isPendingDeletion(LEAVER));
        assertTrue(userRepository.isPendingDeletion(patient), "its portal still has ten minutes");
        assertEquals(List.of(LEAVER), announcer.apologies);
    }

    @Example
    @Label("The outcome of a given-up deletion leaves the person's newer one running")
    void a_stale_outcome_does_not_settle_the_newer_saga() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());
        UUID sagaA = announcer.announcedSagas.get(0);
        clock.advance(PURGE_TIMEOUT.plusMinutes(1));
        saga.compensateOverdue();
        saga.begin(closure());
        UUID sagaB = announcer.announcedSagas.get(1);
        assertNotEquals(sagaA, sagaB, "a second request opens a second saga");

        AccountDeletionSaga.Completion stale = saga.completePurge(sagaA, () -> LEAVER);

        assertInstanceOf(AccountDeletionSaga.Completion.NoRunningDeletion.class, stale);
        verify(deleteAccount, never()).execute(any());
        assertTrue(sagaStore.isRunning(LEAVER.value()), "saga B is still owed its own outcome");
    }

    @Example
    @Label("An outcome naming an address nobody can read is a named refusal and settles nothing")
    void an_unreadable_address_settles_nothing() {
        AccountDeletionSaga saga = saga();
        saga.begin(closure());

        assertInstanceOf(
                AccountDeletionSaga.Completion.UnreadableEmail.class,
                saga.completePurge(null, () -> Email.of("null")));
        assertInstanceOf(
                AccountDeletionSaga.Compensation.UnreadableEmail.class,
                saga.compensate(null, () -> Email.of("null")));
        assertTrue(sagaStore.isRunning(LEAVER.value()));
    }
}
