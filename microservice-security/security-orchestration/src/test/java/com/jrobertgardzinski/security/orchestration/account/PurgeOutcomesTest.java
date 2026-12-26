package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.FakeAccountDeletionSagaRepository;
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

/**
 * The steps of the deletion saga that settle it: the two outcomes the content side can announce,
 * and the safety net for an outcome that never comes. The saga is opened by
 * {@link BeginAccountDeletion}, the way {@code StartAccountDeletion} opens it.
 */
@Epic("Orchestration")
@Feature("Account deletion saga")
class PurgeOutcomesTest {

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
        private final List<Email> goodbyes = new ArrayList<>();
        private final List<String> answers = new ArrayList<>();
        private final List<Email> apologies = new ArrayList<>();

        @Override
        public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
            announcedSagas.add(sagaId);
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
            goodbyes.add(to);
        }

        @Override
        public void apology(Email to) {
            apologies.add(to);
        }
    }

    private MovableClock clock;
    private FakeAccountDeletionSagaRepository sagaRepository;
    private RecordingAnnouncer announcer;
    private DeleteAccount deleteAccount;
    private FakeUserRepository userRepository;
    private BeginAccountDeletion beginAccountDeletion;
    private CompletePurge completePurge;
    private CompensatePurge compensatePurge;
    private CompensateOverduePurges compensateOverduePurges;

    @BeforeTry
    void init() {
        clock = new MovableClock();
        sagaRepository = new FakeAccountDeletionSagaRepository();
        announcer = new RecordingAnnouncer();
        deleteAccount = Mockito.mock(DeleteAccount.class);
        userRepository = new FakeUserRepository(clock);
        userRepository.save(new User(LEAVER, new HashedPassword("hash:old")));
        // what StartAccountDeletion has done by the time the saga begins
        userRepository.markPendingDeletion(LEAVER);
        AccountDeletionConfig config = new AccountDeletionConfig(PURGE_TIMEOUT, true);
        beginAccountDeletion = new BeginAccountDeletion(
                sagaRepository, announcer, deleteAccount, userRepository, config, clock);
        completePurge = new CompletePurge(sagaRepository, userRepository, deleteAccount, announcer, clock);
        compensatePurge = new CompensatePurge(sagaRepository, userRepository, announcer, clock);
        compensateOverduePurges = new CompensateOverduePurges(
                sagaRepository, userRepository, announcer, config, clock);
    }

    private void begin() {
        beginAccountDeletion.execute(AccountClosure.requestedByOwner(LEAVER));
    }

    private CompletePurge.Result completePurge(UUID sagaId, Email email) {
        return completePurge.execute(new CompletePurge.Input(Optional.of(sagaId), () -> email));
    }

    private CompensatePurge.Result compensatePurge(UUID sagaId, Email email) {
        return compensatePurge.execute(new CompensatePurge.Input(Optional.of(sagaId), () -> email));
    }

    @Example
    @Label("A confirmed purge deletes the account for good and says goodbye, once")
    void a_confirmed_purge_completes_the_deletion_once() {
        begin();
        UUID sagaId = announcer.announcedSagas.get(0);

        CompletePurge.Result first = completePurge(sagaId, LEAVER);
        CompletePurge.Result duplicate = completePurge(sagaId, LEAVER);

        assertInstanceOf(CompletePurge.Result.Completed.class, first);
        assertInstanceOf(CompletePurge.Result.NoRunningDeletion.class, duplicate);
        verify(deleteAccount, times(1)).execute(LEAVER);
        assertEquals(List.of(LEAVER), announcer.goodbyes);
    }

    @Example
    @Label("An outcome that names no saga settles the one running for the address")
    void an_uncorrelated_outcome_settles_by_address() {
        begin();

        assertInstanceOf(
                CompletePurge.Result.Completed.class,
                completePurge.execute(new CompletePurge.Input(Optional.empty(), () -> LEAVER)));
    }

    @Example
    @Label("A failed purge unlocks the account and apologises, once")
    void a_failed_purge_compensates_once() {
        begin();
        UUID sagaId = announcer.announcedSagas.get(0);

        CompensatePurge.Result first = compensatePurge(sagaId, LEAVER);
        CompensatePurge.Result duplicate = compensatePurge(sagaId, LEAVER);

        assertInstanceOf(CompensatePurge.Result.Compensated.class, first);
        assertInstanceOf(CompensatePurge.Result.NoRunningDeletion.class, duplicate);
        assertFalse(userRepository.isPendingDeletion(LEAVER), "the lock is rolled back");
        assertEquals(List.of(LEAVER), announcer.apologies);
        verify(deleteAccount, never()).execute(any());
    }

    @Example
    @Label("A confirmation arriving after the deletion was given up on is named apart, and deletes nothing")
    void a_confirmation_after_compensation_is_not_a_duplicate() {
        begin();
        UUID sagaId = announcer.announcedSagas.get(0);
        compensatePurge(sagaId, LEAVER);

        CompletePurge.Result late = completePurge(sagaId, LEAVER);

        assertInstanceOf(CompletePurge.Result.ContentErasedAfterCompensation.class, late);
        verify(deleteAccount, never()).execute(any());
        assertTrue(announcer.goodbyes.isEmpty(), "the account still exists: nobody is told it is gone");
    }

    @Example
    @Label("No outcome in time unlocks the account and apologises; a deletion still within its time is left alone")
    void an_overdue_deletion_is_compensated() {
        Email patient = Email.of("patient@example.com");
        userRepository.save(new User(patient, new HashedPassword("hash:old")));
        userRepository.markPendingDeletion(patient);
        begin();
        clock.advance(PURGE_TIMEOUT.minusMinutes(1));
        beginAccountDeletion.execute(AccountClosure.requestedByOwner(patient));
        clock.advance(Duration.ofMinutes(2));

        CompensateOverduePurges.Unlocked unlocked = compensateOverduePurges.execute(null);

        assertEquals(List.of(LEAVER), unlocked.emails());
        assertFalse(userRepository.isPendingDeletion(LEAVER));
        assertTrue(userRepository.isPendingDeletion(patient), "its portal still has ten minutes");
        assertEquals(List.of(LEAVER), announcer.apologies);
    }

    @Example
    @Label("The outcome of a given-up deletion leaves the person's newer one running")
    void a_stale_outcome_does_not_settle_the_newer_saga() {
        begin();
        UUID sagaA = announcer.announcedSagas.get(0);
        clock.advance(PURGE_TIMEOUT.plusMinutes(1));
        compensateOverduePurges.execute(null);
        begin();
        UUID sagaB = announcer.announcedSagas.get(1);
        assertNotEquals(sagaA, sagaB, "a second request opens a second saga");

        CompletePurge.Result stale = completePurge(sagaA, LEAVER);

        assertInstanceOf(CompletePurge.Result.NoRunningDeletion.class, stale);
        verify(deleteAccount, never()).execute(any());
        assertTrue(sagaRepository.isRunning(LEAVER.value()), "saga B is still owed its own outcome");
    }

    @Example
    @Label("An outcome naming an address nobody can read is a named refusal and settles nothing")
    void an_unreadable_address_settles_nothing() {
        begin();

        assertInstanceOf(
                CompletePurge.Result.UnreadableEmail.class,
                completePurge.execute(new CompletePurge.Input(Optional.empty(), () -> Email.of("null"))));
        assertInstanceOf(
                CompensatePurge.Result.UnreadableEmail.class,
                compensatePurge.execute(new CompensatePurge.Input(Optional.empty(), () -> Email.of("null"))));
        assertTrue(sagaRepository.isRunning(LEAVER.value()));
    }
}
