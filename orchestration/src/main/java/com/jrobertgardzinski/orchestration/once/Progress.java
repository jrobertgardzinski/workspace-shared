package com.jrobertgardzinski.orchestration.once;

import com.jrobertgardzinski.orchestration.ResumableSteps;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;

/**
 * Where each process of a {@link ResumableSteps} stands (Memento): how many of its steps stand, and
 * whether it is going forward or being taken back. It moves in the same transaction as the step it
 * counts, so after a crash it says exactly how far the process got, and a step that committed is
 * never done again.
 *
 * <p>The twin of {@link Inbox}: an inbox note commits with the whole of an {@code AllOrNothing},
 * while here every step commits on its own, and its count with it.
 */
public interface Progress {

    /** For a scenario run without memory: nothing to read, nowhere to write. */
    Progress NONE = new Progress() {
        @Override
        public Position of(String process) {
            return Position.START;
        }

        @Override
        public void move(String process, Position from, Position to) {
        }
    };

    /** Where the process stands; one never seen before stands at {@link Position#START}. */
    Position of(String process);

    /**
     * Moves the process on, in the transaction that is open. A process that no longer stands where
     * it was read (another delivery of the same message moved it first) is a {@link VersionConflict}:
     * the step that raced rolls back with the move, and the next delivery reads where it got to.
     */
    void move(String process, Position from, Position to);

    /**
     * @param standing how many steps are done and not taken back: the first {@code standing} of them
     * @param undoing  whether a step could not go on, so the standing ones are being taken back
     */
    record Position(int standing, boolean undoing) {

        public static final Position START = new Position(0, false);

        public Position {
            if (standing < 0) {
                throw new IllegalArgumentException("a process cannot have " + standing + " steps standing");
            }
        }
    }
}
