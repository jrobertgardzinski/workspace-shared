package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The first step of closing an account whose content lives in other services: identity's side of
 * the deletion saga opens, and the FACT that deletion was requested is announced. The fact ferries
 * the leaver's purge choices without knowing their vocabulary. The purge itself is orchestrated
 * with the content ({@code microservice-offboarding} in the portal), which answers with ONE outcome
 * minutes later; settling it is a scenario of its own ({@code CompletePurge} or
 * {@code CompensatePurge} in security-orchestration), and so is the safety net for an outcome that
 * never comes ({@code CompensateOverduePurges}). The steps are joined by events, never by a call.
 *
 * <p>Called from {@code StartAccountDeletion} through {@link ContentPurge}, inside its transaction:
 * the lock, the saga row and the announcement commit together.
 *
 * <p>An identity-only deployment (no portal, for example security and the F1 game) does not wait
 * ({@link AccountDeletionConfig#awaitPortalPurge()} is false): there is no content to purge
 * anywhere, so the account is deleted at once.
 *
 * <p>Nothing here writes a log line or knows a topic. It answers with what happened, named, and
 * whoever called decides what an operator should read about it.
 */
public class BeginAccountDeletion {

    private final AccountDeletionSagaRepository accountDeletionSagaRepository;
    private final ClosureAnnouncer closureAnnouncer;
    private final DeleteAccount deleteAccount;
    private final UserRepository userRepository;
    private final AccountDeletionConfig config;
    private final Clock clock;

    public BeginAccountDeletion(
                    AccountDeletionSagaRepository accountDeletionSagaRepository,
                    ClosureAnnouncer closureAnnouncer,
                    DeleteAccount deleteAccount,
                    UserRepository userRepository,
                    AccountDeletionConfig config,
                    Clock clock) {
        this.accountDeletionSagaRepository = accountDeletionSagaRepository;
        this.closureAnnouncer = closureAnnouncer;
        this.deleteAccount = deleteAccount;
        this.userRepository = userRepository;
        this.config = config;
        this.clock = clock;
    }

    public sealed interface Result {

        /** The saga is open and the fact is out: the content services have it from here. */
        record Announced() implements Result {}

        /**
         * A deletion for this address is already running: the account is locked, the fact is out
         * and the content side is working on it. This request joins the one under way.
         */
        record AlreadyUnderWay() implements Result {}

        /** This deployment has no content services to wait for: the account is gone already. */
        record DeletedAtOnce() implements Result {}
    }

    public Result execute(AccountClosure closure) {

        Email email = closure.target();

        if (
                !config.awaitPortalPurge()
        ) {
            // identity-only deployment: no portal, no content, nothing to wait for
            deleteAccount.execute(email);
            closureAnnouncer.goodbye(email);

            return new Result.DeletedAtOnce();
        }

        UUID sagaId = UUID.randomUUID();

        // announcing a deletion that is already running would fork a second saga whose outcome
        // settles the first one's row, so the store admits one per address and says which call
        // opened it
        if (
                !accountDeletionSagaRepository.start(sagaId, email.value(), Instant.now(clock))
        ) {
            return new Result.AlreadyUnderWay();
        }

        // the leaver by identity, beside the address: what the content side keys its rows on.
        // Absent only for an account this service cannot find
        Optional<User> leaver = userRepository.findBy(email);
        closureAnnouncer.announce(
                closure,
                sagaId,
                leaver.map(User::id));

        return new Result.Announced();
    }
}
