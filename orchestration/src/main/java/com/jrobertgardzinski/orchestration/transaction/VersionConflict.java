package com.jrobertgardzinski.orchestration.transaction;

import com.jrobertgardzinski.orchestration.AllOrNothing;

/**
 * Somebody changed the data between this transaction's read and its write (optimistic locking).
 *
 * <p>The {@link Transactions} adapter translates the framework's own exception into this one, so
 * the orchestration layer never learns what Spring or JPA call it. The runner runs an
 * {@link AllOrNothing} again when it meets one, a limited number of times.
 *
 * <p>Not {@code ConcurrentModificationException}: {@code java.util} has one, meaning something else.
 */
public class VersionConflict extends RuntimeException {

    public VersionConflict(String message, Throwable cause) {
        super(message, cause);
    }

    public VersionConflict(String message) {
        super(message);
    }
}
