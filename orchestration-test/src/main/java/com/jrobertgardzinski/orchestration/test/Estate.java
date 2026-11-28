package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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

    /**
     * The parts of each group share one database, as bounded contexts deployed in one service do;
     * a part no group names has a database of its own. {@code sharing(Set.of("memes", "comments"))}
     * is memes and comments in one service and every other part alone.
     */
    @SafeVarargs
    public static Estate sharing(Set<String>... groups) {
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
        return new Estate(String.join(", ", names) + ", the rest apart",
                part -> databaseOf.getOrDefault(part, part));
    }

    /**
     * Every way these parts can be grouped into services, each grouping once: the monolith, one
     * service each, and everything between (for four parts, fifteen). Parts the test asks for
     * beyond these have a database of their own in every arrangement.
     */
    public static Stream<Estate> everyArrangement(String... parts) {
        return groupings(List.of(parts)).stream().map(groups -> {
            Map<String, String> databaseOf = new LinkedHashMap<>();
            groups.forEach(group -> group.forEach(part -> databaseOf.put(part, String.join("+", group))));
            String name = groups.stream().map(group -> "{" + String.join(", ", group) + "}")
                    .collect(Collectors.joining(" "));
            return new Estate(name, part -> databaseOf.getOrDefault(part, part));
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
                            + ": in " + name + " these are two databases, and no transaction takes back both");
                });
    }

    @Override
    public String toString() {
        return name;
    }
}
