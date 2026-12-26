package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
 *   <li>{@link #sharing(Set[])}: anything in between. The parts of one group share a database, as
 *       two bounded contexts deployed as one service do; every part no group names has its own.</li>
 *   <li>{@link #everyArrangement(String...)}: every way the named parts can be grouped, from the
 *       monolith to one service each, so one test says in which arrangements a scenario holds.</li>
 * </ul>
 *
 * <p>A database is a {@link FakeTransactions}; a part's tables, outbox and inbox enlist in the one
 * {@link #database(String)} gives them. The architecture then refuses, with {@link DistributedTransaction},
 * anything one transaction could not take back: a write to a database while a transaction is open in
 * another, a transaction opened in one database while another's is open, and a call out of the
 * process ({@link #remote(String)}) while any transaction is open. In the monolith the first two
 * cannot happen, since there is only one database; the third is refused in both.
 *
 * <p>So an {@code AllOrNothing} that reaches into several parts passes as a monolith and fails as
 * services, and the test says which of the two the code was written for. A saga, whose every step
 * stays in its own part's database, passes as both.
 *
 * <p>The parts talk two ways, and both depend on the arrangement. Synchronously through
 * {@link #call(String, String, Supplier)}: a method call inside one service, a network call between
 * two, over a {@link Link} a test can break (refused, or the answer lost after the work was done).
 * Asynchronously through an {@link InMemoryOutbox} into a {@link Broker}: {@link AnyBroker} keeps
 * only a contract of guarantees and does everything that contract allows, so the code is tested
 * against what it assumes of a broker, not against Kafka or Redis.
 *
 * <p>Not a dependency-injection container: it builds no objects but databases and runners, and the
 * test's own world wires the parts by hand.
 */
public final class Architecture {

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
    private final Map<String, Link> links = new LinkedHashMap<>();

    private Architecture(String name, UnaryOperator<String> databaseOfPart) {
        this.name = name;
        this.databaseOfPart = databaseOfPart;
    }

    /** One database for every part. */
    public static Architecture monolith() {
        return new Architecture("monolith", part -> "the monolith");
    }

    /** A database for each part. */
    public static Architecture microservices() {
        return new Architecture("microservices", part -> part);
    }

    /**
     * The parts of each group share one database, as bounded contexts deployed in one service do;
     * a part no group names has a database of its own. {@code sharing(Set.of("memes", "comments"))}
     * is memes and comments in one service and every other part alone.
     */
    @SafeVarargs
    public static Architecture sharing(Set<String>... groups) {
        Map<String, String> databaseOf = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        for (Set<String> group : groups) {
            String database = String.join("+", new TreeSet<>(group));
            for (String part : group) {
                if (databaseOf.putIfAbsent(part, database) != null) {
                    throw new IllegalArgumentException(part + " is in two groups: a part keeps its rows in one database");
                }
            }
            names.add(database);
        }
        return new Architecture(String.join(", ", names) + ", the rest apart",
                part -> databaseOf.getOrDefault(part, part));
    }

    /**
     * Every way these parts can be grouped into services, each grouping once: the monolith, one
     * service each, and everything between (for four parts, fifteen). Parts the test asks for
     * beyond these have a database of their own in every arrangement.
     */
    public static Stream<Architecture> everyArrangement(String... parts) {
        return groupings(List.of(parts)).stream().map(groups -> {
            Map<String, String> databaseOf = new LinkedHashMap<>();
            groups.forEach(group -> group.forEach(part -> databaseOf.put(part, String.join("+", group))));
            String name = groups.stream().map(group -> "{" + String.join(", ", group) + "}")
                    .collect(Collectors.joining(" "));
            return new Architecture(name, part -> databaseOf.getOrDefault(part, part));
        });
    }

    /** The set partitions of {@code parts}: the first part joins each group of a grouping of the rest, or stands alone. */
    private static List<List<List<String>>> groupings(List<String> parts) {
        if (parts.isEmpty()) {
            return List.of(List.of());
        }
        String first = parts.getFirst();
        List<List<List<String>>> all = new ArrayList<>();
        for (List<List<String>> rest : groupings(parts.subList(1, parts.size()))) {
            List<List<String>> alone = new ArrayList<>();
            alone.add(List.of(first));
            alone.addAll(rest);
            all.add(alone);
            for (int i = 0; i < rest.size(); i++) {
                List<List<String>> joined = new ArrayList<>(rest);
                List<String> group = new ArrayList<>();
                group.add(first);
                group.addAll(rest.get(i));
                joined.set(i, List.copyOf(group));
                all.add(joined);
            }
        }
        return all;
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

    /**
     * Whether these two parts are one service in this architecture: then a call between them is a method
     * call, and their rows lie in one database.
     */
    public boolean sameService(String part, String other) {
        return databaseOfPart.apply(part).equals(databaseOfPart.apply(other));
    }

    /**
     * {@code from} asks {@code to} and waits for the answer: the synchronous half of the parts'
     * conversation. Inside one service it is a method call, and the work joins whatever transaction
     * the caller has open. Between services it crosses a {@link Link}, which may refuse or lose the
     * answer ({@link CallFailed}), and the work runs in {@code to}'s database: if it writes there
     * while the caller's transaction is open, that is a distributed transaction and it is refused,
     * while a read-only transaction there is allowed, since it has nothing to take back.
     *
     * <p>{@code work} is what {@code to} does on receiving the call, typically handing one of its
     * scenarios to {@code runner(to)}.
     */
    public <T> T call(String from, String to, Supplier<T> work) {
        if (sameService(from, to)) {
            return work.get();
        }
        Link link = links.get(from + "->" + to);
        Link.Failure failure = link == null ? null : link.next();
        if (failure == Link.Failure.REFUSED) {
            throw new CallFailed(from, to, failure);
        }
        T answer = work.get();
        if (failure == Link.Failure.ANSWER_LOST) {
            throw new CallFailed(from, to, failure);
        }
        return answer;
    }

    /**
     * The way from {@code from} to {@code to} for synchronous calls, to break on purpose. Inside one
     * service there is no network: whatever is set on such a link never happens, so the same test
     * runs over {@link #everyArrangement(String...)} unchanged.
     */
    public Link link(String from, String to) {
        return links.computeIfAbsent(from + "->" + to, ignored -> new Link());
    }

    /** One direction of the network between two services, as a synchronous call sees it. */
    public static final class Link {

        /** What can go wrong with a call; the caller sees both as the same {@link CallFailed}. */
        public enum Failure {
            /** Nobody took the call: the service is down, unreachable or turned it away. Nothing was done. */
            REFUSED,
            /** The work was done and committed, and the answer never came back: a timeout's worst case. */
            ANSWER_LOST
        }

        private final ArrayDeque<Failure> queued = new ArrayDeque<>();
        private boolean down;
        private Random unreliable;

        private Link() {
        }

        /** Every call is refused until {@link #up()}. */
        public Link down() {
            down = true;
            return this;
        }

        public Link up() {
            down = false;
            return this;
        }

        /** The next call fails this way; several calls queue up in order. */
        public Link failNext(Failure failure) {
            queued.addLast(failure);
            return this;
        }

        /** From now on each call goes through, is refused or loses its answer, as the seeded adversary chooses. */
        public Link unreliable(Random adversary) {
            unreliable = adversary;
            return this;
        }

        private Failure next() {
            if (down) {
                return Failure.REFUSED;
            }
            if (!queued.isEmpty()) {
                return queued.removeFirst();
            }
            if (unreliable != null) {
                return switch (unreliable.nextInt(4)) {
                    case 0 -> Failure.REFUSED;
                    case 1 -> Failure.ANSWER_LOST;
                    default -> null;
                };
            }
            return null;
        }
    }

    /**
     * A synchronous call that did not bring an answer back. The caller cannot tell whether the work
     * was done ({@link Link.Failure}): only a test asks {@link #failure()}.
     */
    public static final class CallFailed extends RuntimeException {

        private final Link.Failure failure;

        CallFailed(String from, String to, Link.Failure failure) {
            super("the call from " + from + " to " + to + " brought no answer back");
            this.failure = failure;
        }

        public Link.Failure failure() {
            return failure;
        }
    }

    /**
     * The outermost transaction is about to open in {@code database}. A read-only one is allowed while
     * another database has a transaction open: it writes nothing, so there is nothing two would have
     * to take back together.
     */
    void opening(FakeTransactions database, boolean readOnly) {
        if (!readOnly) {
            openOtherThan(database, "a transaction opened in " + database.name());
        }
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
                            + ": in " + name + " these are two databases, and no transaction takes back both");
                });
    }

    @Override
    public String toString() {
        return name;
    }
}
