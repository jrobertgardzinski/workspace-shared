package com.jrobertgardzinski.closure;

import com.jrobertgardzinski.orchestration.transaction.Transactions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The contract for a participant that confirms through an outbox: the confirmation must be made inside the mark's transaction. */
public abstract class AtomicParticipantContractTest extends ClosureParticipantContractTest {

    // Single-threaded on purpose, not thread-safe by omission: this whole fixture runs on the
    // JUnit test thread, synchronously, so `inside` only ever needs to answer "is confirm() being
    // called FROM WITHIN transactions.inTransaction()'s work, right now, on this same call stack" —
    // a call-ordering question, not a concurrency one. Transactions is the real port's promise of
    // DATABASE atomicity (the mark and the confirmation commit together or not at all); nothing here
    // is guarding against a second thread, because nothing here has one.
    private boolean inside;
    private int confirmedCount = -1;
    private final List<String> confirmedInside = new ArrayList<>();

    protected final Transactions transactions = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            inside = true;
            try {
                return work.get();
            } finally {
                inside = false;
            }
        }

        /** A mark is a write: a confirmation made in a read-only transaction is not made inside it. */
        @Override
        public <T> T inReadOnlyTransaction(Supplier<T> work) {
            return work.get();
        }
    };

    protected final ClosureConfirmations confirmations = (sagaId, leaver, reserved) -> {
        if (inside) {
            confirmedInside.add(sagaId);
        }
        confirmedCount = reserved;
    };

    @Override
    protected final int confirmed() {
        return confirmedCount;
    }

    @Test
    @DisplayName("the confirmation is made inside the same transaction as the mark")
    void the_confirmation_is_made_inside_the_transaction() {
        givenLeaverHolds(3);
        handle(command(ClosureMessages.PURGE_USER_CONTENT));
        assertEquals(List.of(SAGA), confirmedInside);
    }
}
