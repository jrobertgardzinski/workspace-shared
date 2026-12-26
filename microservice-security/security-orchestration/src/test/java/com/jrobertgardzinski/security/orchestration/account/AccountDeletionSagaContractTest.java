package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryInbox;
import com.jrobertgardzinski.orchestration.test.contract.StepByStepContract;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.FakeAccountDeletionSagaRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The deletion saga as a whole keeps the StepByStep contract (todo.md 9.F): its steps commit apart
 * and are joined by a message, so whichever commit the process dies after, what infrastructure does
 * next (the portal's outcome delivered again, the clock's sweep once the timeout passed) leaves the
 * account deleted for good with a goodbye, or standing and unlocked; never locked for ever, never
 * deleted twice. And every step run twice ends where one run ends.
 *
 * <p>The two steps are the ones production runs: the request's transaction, in which the account
 * locks and {@link BeginAccountDeletion} announces the fact; then the portal's confirmation, which
 * the runner starts once per message as {@link CompletePurge}. Only the portal itself is played
 * here: it answers every fact with a purge.
 */
class AccountDeletionSagaContractTest extends StepByStepContract<AccountClosure, Void> {

    private static final Email LEAVER = Email.of("leaver@example.com");
    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(12);
    /** The portal derives an outcome's id from (saga, type), so every announcement of it carries this one. */
    private static final String OUTCOME_ID = "outcome-of-the-leavers-purge";

    /** A clock the repair moves, because the safety net only fires once time has passed. */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-09-12T12:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }

        void advance(Duration by) { now = now.plus(by); }
    }

    /** What the saga said to the outside. */
    private static final class RecordingAnnouncer implements ClosureAnnouncer {
        private final List<UUID> announced = new ArrayList<>();
        private final List<Email> goodbyes = new ArrayList<>();
        private final List<String> answers = new ArrayList<>();
        private final List<Email> apologies = new ArrayList<>();

        @Override
        public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
            announced.add(sagaId);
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

    /** One world: an account, the saga's steps, and the runner with its inbox. */
    private static final class TheWorld implements World<AccountClosure, Void> {

        private final FakeTransactions transactions = new FakeTransactions();
        private final MovableClock clock = new MovableClock();
        private final FakeUserRepository users = new FakeUserRepository(clock);
        private final FakeAccountDeletionSagaRepository sagas = new FakeAccountDeletionSagaRepository();
        private final RecordingAnnouncer announcer = new RecordingAnnouncer();
        private final OrchestrationRunner runner = new OrchestrationRunner(
                transactions,
                OrchestrationListener.NONE,
                new InMemoryInbox(transactions));
        private final AccountDeletionConfig config = new AccountDeletionConfig(PURGE_TIMEOUT, true);
        private final DeleteAccount deleteAccount = new DeleteAccount(
                users,
                new FakeSessionRepository(clock),
                new FakeEnrolledFactorRepository(),
                new FakeMailedLinkRepository(clock));
        private final BeginAccountDeletion beginAccountDeletion =
                new BeginAccountDeletion(sagas, announcer, deleteAccount, users, config, clock);
        private final CompletePurge completePurge = new CompletePurge(sagas, users, deleteAccount, announcer, clock);
        private final CompensateOverduePurges compensateOverduePurges =
                new CompensateOverduePurges(sagas, users, announcer, config, clock);

        TheWorld() {
            users.save(new User(LEAVER, new HashedPassword("hash:old")));
        }

        /** The portal's confirmation of the purge it was announced, delivered (again: at least once). */
        void deliverTheOutcome() {
            if (announcer.announced.isEmpty()) {
                return;
            }
            UUID saga = announcer.announced.getLast();
            runner.runOnce(OUTCOME_ID, completePurge, new CompletePurge.Input(Optional.of(saga), () -> LEAVER));
        }

        @Override
        public FakeTransactions transactions() {
            return transactions;
        }

        @Override
        public StepByStep<AccountClosure, Void> orchestration() {
            return new TheSaga(this);
        }

        @Override
        public AccountClosure input() {
            return AccountClosure.requestedByOwner(LEAVER);
        }

        @Override
        public void repair(OrchestrationRunner unused) {
            // the portal's outcome comes again: the broker redelivers what nobody acknowledged
            deliverTheOutcome();
            // and the clock's sweep comes round once the timeout has passed
            clock.advance(PURGE_TIMEOUT.plusMinutes(1));
            runner.run(compensateOverduePurges, null);
        }

        @Override
        public boolean allDone() {
            return users.findBy(LEAVER).isEmpty()
                    && !sagas.isRunning(LEAVER.value())
                    && announcer.goodbyes.size() == 1;
        }

        @Override
        public boolean noneDone() {
            return users.findBy(LEAVER).isPresent()
                    && !users.isPendingDeletion(LEAVER)
                    && !sagas.isRunning(LEAVER.value())
                    && announcer.goodbyes.isEmpty();
        }

        @Override
        public Object state() {
            // no saga ids and no clock readings: two fresh worlds must compare equal
            return List.of(
                    users.findBy(LEAVER).isPresent(),
                    users.findBy(LEAVER).isPresent() && users.isPendingDeletion(LEAVER),
                    sagas.isRunning(LEAVER.value()),
                    announcer.announced.size(),
                    announcer.goodbyes.size(),
                    announcer.apologies.size());
        }
    }

    /**
     * The saga's steps in the order production commits them, in one place for the contract to
     * break: the request's transaction, then the portal's outcome through the runner.
     */
    private static final class TheSaga extends StepByStep<AccountClosure, Void> {

        private final TheWorld world;

        TheSaga(TheWorld world) {
            this.world = world;
        }

        @Override
        protected Void execute(AccountClosure closure) {
            // StartAccountDeletion's transaction: the account locks and the saga begins, together
            world.transactions.inTransaction(() -> {
                world.users.markPendingDeletion(closure.target());
                world.beginAccountDeletion.execute(closure);
                return null;
            });
            // minutes later the portal confirms its purge, and the message starts the next step
            world.deliverTheOutcome();
            return null;
        }
    }

    @Override
    protected World<AccountClosure, Void> world() {
        return new TheWorld();
    }
}
