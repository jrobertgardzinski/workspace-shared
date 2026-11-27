package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Which part of the system keeps its rows in which database: the one decision a monolith and a set
 * of services differ by, made below the application so that the same scenarios can run under both.
 *
 * <ul>
 *   <li>{@link #monolith()}: every part shares one database, so one transaction takes back the
 *       writes of every part it touched.</li>
 *   <li>{@link #microservices()}: every part has a database of its own, and nothing takes back two
 *       of them together. Parts talk through an {@link InMemoryOutbox} and an
 *       {@link InMemoryBroker}, which the test wires itself.</li>
 * </ul>
 *
 * <p>A database is a {@link FakeTransactions}; a part's tables, outbox and inbox enlist in the one
 * {@link #database(String)} gives them. The estate then refuses, with {@link DistributedTransaction},
 * anything one transaction could not take back: a write to a database while a transaction is open in
 * another, a transaction opened in one database while another's is open, and a call out of the
 * process ({@link #remote(String)}) while any transaction is open. In the monolith the first two
 * cannot happen, since there is only one database; the third is refused in both.
 *
 * <p>So an {@code AllOrNothing} that reaches into several parts passes as a monolith and fails as
 * services, and the test says which of the two the code was written for. A saga, whose every step
 * stays in its own part's database, passes as both.
 *
 * <p>Not a dependency-injection container: it builds no objects but databases and runners, and the
 * test's own world wires the parts by hand.
 */
public final class Estate {

    /** Something one transaction cannot take back: it reaches past the database the transaction is open in. */
    public static final class DistributedTransaction extends IllegalStateException {

        DistributedTransaction(String message) {
            super(message);
        }
    }

    private final String name;
    private final UnaryOperator<String> databaseOfPart;
    private final Map<String, FakeTransactions> databases = new LinkedHashMap<>();
    private final Map<String, OrchestrationRunner> runners = new LinkedHashMap<>();

    private Estate(String name, UnaryOperator<String> databaseOfPart) {
        this.name = name;
        this.databaseOfPart = databaseOfPart;
    }

    /** One database for every part. */
    public static Estate monolith() {
        return new Estate("monolith", part -> "the monolith");
    }

    /** A database for each part. */
    public static Estate microservices() {
        return new Estate("microservices", part -> part);
    }

    /** The database this part keeps its rows in. Asking twice gives the same one. */
    public FakeTransactions database(String part) {
        return databases.computeIfAbsent(databaseOfPart.apply(part), database -> new FakeTransactions(this, database));
    }

    /** The runner of this part: its scenarios open their transactions in the part's database. */
    public OrchestrationRunner runner(String part) {
        return runners.computeIfAbsent(databaseOfPart.apply(part), database -> new OrchestrationRunner(database(part)));
    }

    /**
     * A call that leaves the process, made now: a fake of a port whose adapter talks to another
     * service calls this first. Refused while any transaction is open, because a rollback cannot
     * take the call back and a retried transaction makes it again.
     */
    public void remote(String service) {
        databases.values().stream()
                .filter(FakeTransactions::isOpen)
                .findFirst()
                .ifPresent(open -> {
                    throw new DistributedTransaction("a call to " + service + " while a transaction is open in "
                            + open.name() + ": a rollback cannot take the call back");
                });
    }

    /** The outermost transaction is about to open in {@code database}. */
    void opening(FakeTransactions database) {
        openOtherThan(database, "a transaction opened in " + database.name());
    }

    /** One of {@code database}'s participants is about to write. */
    void writing(FakeTransactions database) {
        openOtherThan(database, "a write to " + database.name());
    }

    private void openOtherThan(FakeTransactions database, String what) {
        databases.values().stream()
                .filter(other -> other != database && other.isOpen())
                .findFirst()
                .ifPresent(open -> {
                    throw new DistributedTransaction(what + " while a transaction is open in " + open.name()
                            + ": as " + name + " these are two databases, and no transaction takes back both");
                });
    }

    @Override
    public String toString() {
        return name;
    }
}
