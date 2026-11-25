package com.jrobertgardzinski;

import java.util.function.Supplier;

/**
 * Runs a unit of work within a transaction boundary. A use case may touch several repositories
 * (e.g. refresh rotates a session: delete + create; a brute-force trip clears failures + writes a
 * block), and those writes must commit or roll back together.
 *
 * <p>Nothing outside this module sees it. A controller method that fires a use case is marked
 * {@link InTransaction}, and the interceptor behind that mark runs it through here; the three
 * callers that are not a request (the offboarding listener, the deletion timeouts, the
 * unverified-account reaper) call it themselves, because each has something of its own to put
 * inside or to keep outside the unit of work. It exists as an interface so that the transaction
 * manager is needed only when a datasource is configured: with none (in-memory tests) a
 * pass-through implementation is used, keeping that path free of any transaction machinery.
 */
public interface TransactionBoundary {
    <T> T execute(Supplier<T> work);
}
