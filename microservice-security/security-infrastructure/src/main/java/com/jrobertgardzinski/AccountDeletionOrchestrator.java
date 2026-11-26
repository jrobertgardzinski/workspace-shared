package com.jrobertgardzinski;

import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.jrobertgardzinski.MaskedEmail.masked;

/**
 * Assigns the production answer to {@link ContentPurge}: the content lives in other services, so
 * getting rid of it is a saga, and this is its first step, {@link BeginAccountDeletion}. A
 * one-process deployment would implement the same port with a transaction and need none of the
 * saga.
 *
 * <p>What is left here is the line an operator reads when the purge did not simply begin. Until
 * 2026-11-25 this class WAS the saga, state machine, outbox payloads and all; the state machine is
 * a use case now and the payloads are {@link OutboxClosureAnnouncer}'s.
 */
@Singleton
class AccountDeletionOrchestrator implements ContentPurge {

    private static final Logger LOG = LoggerFactory.getLogger(AccountDeletionOrchestrator.class);

    private final BeginAccountDeletion beginAccountDeletion;

    AccountDeletionOrchestrator(BeginAccountDeletion beginAccountDeletion) {
        this.beginAccountDeletion = beginAccountDeletion;
    }

    @Override
    public void begin(AccountClosure closure) {
        String email = closure.target().value();
        switch (beginAccountDeletion.execute(closure)) {
            case BeginAccountDeletion.Result.Announced _ -> { }
            case BeginAccountDeletion.Result.AlreadyUnderWay _ ->
                    LOG.info("account deletion already under way for {}; joining it instead of announcing"
                            + " a second one", masked(email));
            case BeginAccountDeletion.Result.DeletedAtOnce _ ->
                    LOG.info("account deleted immediately (no portal configured) for {}", masked(email));
        }
    }
}
