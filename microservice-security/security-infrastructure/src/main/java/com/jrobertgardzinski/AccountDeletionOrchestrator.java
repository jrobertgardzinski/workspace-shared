package com.jrobertgardzinski;

import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.AccountDeletionSaga;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.jrobertgardzinski.MaskedEmail.masked;

/**
 * Assigns the production answer to {@link ContentPurge}: the content lives in other services, so
 * getting rid of it is {@link AccountDeletionSaga}. A one-process deployment would implement the
 * same port with a transaction and need none of the saga.
 *
 * <p>What is left here is the line an operator reads when the purge did not simply begin. Until
 * 2026-11-25 this class WAS the saga, state machine, outbox payloads and all; the state machine is
 * a use case now and the payloads are {@link OutboxClosureAnnouncer}'s.
 */
@Singleton
class AccountDeletionOrchestrator implements ContentPurge {

    private static final Logger LOG = LoggerFactory.getLogger(AccountDeletionOrchestrator.class);

    private final AccountDeletionSaga accountDeletionSaga;

    AccountDeletionOrchestrator(AccountDeletionSaga accountDeletionSaga) {
        this.accountDeletionSaga = accountDeletionSaga;
    }

    @Override
    public void begin(AccountClosure closure) {
        String email = closure.target().value();
        switch (accountDeletionSaga.begin(closure)) {
            case AccountDeletionSaga.Begun.Announced _ -> { }
            case AccountDeletionSaga.Begun.AlreadyUnderWay _ ->
                    LOG.info("account deletion already under way for {}; joining it instead of announcing"
                            + " a second one", masked(email));
            case AccountDeletionSaga.Begun.DeletedAtOnce _ ->
                    LOG.info("account deleted immediately (no portal configured) for {}", masked(email));
        }
    }
}
