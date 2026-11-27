package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The safety net of the deletion saga: no outcome AT ALL in time (a dead orchestrator) unlocks the
 * account too, and the user is apologised to. The clock starts it, not a message.
 *
 * <p>All or nothing: every overdue saga latched, every account unlocked and every apology (an
 * outbox row) commit together, so a tick that fails halfway leaves the next tick the whole job.
 */
public final class CompensateOverduePurges
        extends AllOrNothing<Void, CompensateOverduePurges.Unlocked> {

    private final AccountDeletionSagaRepository accountDeletionSagaRepository;
    private final UserRepository userRepository;
    private final ClosureAnnouncer closureAnnouncer;
    private final AccountDeletionConfig config;
    private final Clock clock;

    public CompensateOverduePurges(
                    AccountDeletionSagaRepository accountDeletionSagaRepository,
                    UserRepository userRepository,
                    ClosureAnnouncer closureAnnouncer,
                    AccountDeletionConfig config,
                    Clock clock) {
        this.accountDeletionSagaRepository = accountDeletionSagaRepository;
        this.userRepository = userRepository;
        this.closureAnnouncer = closureAnnouncer;
        this.config = config;
        this.clock = clock;
    }

    /** The accounts this tick unlocked, none when nothing was overdue. */
    public record Unlocked(List<Email> emails) {
    }

    @Override
    protected Unlocked execute(Void nothing) {

        Instant now = Instant.now(clock);
        List<Email> unlocked = new ArrayList<>();

        for (String overdue : accountDeletionSagaRepository.compensateOverdue(now.minus(config.purgeTimeout()), now)) {
            Email email = Email.of(overdue);
            userRepository.clearPendingDeletion(email);
            closureAnnouncer.apology(email);
            unlocked.add(email);
        }

        return new Unlocked(unlocked);
    }
}
