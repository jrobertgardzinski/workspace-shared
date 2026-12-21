package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behaviour BOTH {@link AccountDeletionSagaRepository} implementations must show (poz. 26).
 *
 * <p>They used to differ, and the difference was not cosmetic: the JDBC store settles a saga with
 * {@code UPDATE ... WHERE email = ? AND state = 'STARTED'} — every matching row — while the
 * in-memory double changed only the first one it found. Nothing anywhere stopped a second STARTED
 * row from existing, so the tests rode a store that behaved unlike the one in production precisely
 * in the situation that hurts: one portal outcome settling two deletions of one address.
 *
 * <p>Running the same assertions through both stores is the point. If one of them drifts again,
 * this fails for that one — which now includes WHICH saga an outcome settles, not only how many
 * can be running at once.
 */
final class AccountDeletionSagaRepositoryContract {

    private AccountDeletionSagaRepositoryContract() {
    }

    static void oneRunningSagaPerAddress(AccountDeletionSagaRepository store, String leaver, String other) {
        Instant t0 = Instant.parse("2026-07-30T10:00:00Z");
        UUID first = UUID.randomUUID();
        UUID others = UUID.randomUUID();

        assertTrue(store.start(first, leaver, t0),
                "the first request opens the saga");
        assertFalse(store.start(UUID.randomUUID(), leaver, t0.plusSeconds(30)),
                "a second request must NOT open a second saga while one is running");
        assertTrue(store.start(others, other, t0.plusSeconds(30)),
                "another person's deletion is none of this address's business");

        assertTrue(store.complete(Optional.of(first), leaver, t0.plusSeconds(60)),
                "the portal's outcome settles the running saga");
        assertFalse(store.complete(Optional.of(first), leaver, t0.plusSeconds(61)),
                "and settles it exactly once — a duplicate outcome latches nothing");
        assertTrue(store.compensate(Optional.of(others), other, t0.plusSeconds(62)),
                "the other person's saga was still running: one address's outcome settled only its own");

        UUID second = UUID.randomUUID();
        assertTrue(store.start(second, leaver, t0.plusSeconds(90)),
                "a settled saga releases the address, so a later deletion can be requested again");
        assertFalse(store.complete(Optional.of(first), leaver, t0.plusSeconds(120)),
                "the outcome of the SETTLED saga names that saga; settling the one running now on it"
                        + " deletes an account while the portal is still purging for the newer case");
        assertTrue(store.complete(Optional.of(second), leaver, t0.plusSeconds(150)),
                "and the running saga's own outcome still settles it");
    }
}
