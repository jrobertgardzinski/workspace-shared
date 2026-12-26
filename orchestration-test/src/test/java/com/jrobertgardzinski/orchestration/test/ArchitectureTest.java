package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.Architecture.DistributedTransaction;
import com.jrobertgardzinski.orchestration.test.FakeTransactions.InjectedFailure;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One person leaving two parts, identity and comments, written two ways: as one
 * {@code AllOrNothing} over both, and as a saga of two, one per part, joined by an event. The same
 * code under both architectures: the first is honest only as a monolith, the second as either.
 */
class ArchitectureTest {

    private static final String ANNA = "anna";

    /** The leaving in one go: the account and the comments, in one transaction. */
    static final class LeaveAtOnce extends AllOrNothing<String, Void> {

        private final InMemoryTable<String, String> accounts;
        private final InMemoryTable<String, String> comments;

        LeaveAtOnce(InMemoryTable<String, String> accounts, InMemoryTable<String, String> comments) {
            this.accounts = accounts;
            this.comments = comments;
        }

        @Override
        protected Void execute(String person) {
            accounts.remove(person);
            comments.remove(person);
            return null;
        }
    }

    /** Identity's share: the account goes, and the news leaves through identity's outbox. */
    static final class CloseAccount extends AllOrNothing<String, Void> {

        private final InMemoryTable<String, String> accounts;
        private final InMemoryOutbox<String> outbox;

        CloseAccount(InMemoryTable<String, String> accounts, InMemoryOutbox<String> outbox) {
            this.accounts = accounts;
            this.outbox = outbox;
        }

        @Override
        protected Void execute(String person) {
            accounts.remove(person);
            outbox.append(person);
            return null;
        }
    }

    /** Comments' share, when the news arrives. */
    static final class EraseComments extends AllOrNothing<String, Void> {

        private final InMemoryTable<String, String> comments;

        EraseComments(InMemoryTable<String, String> comments) {
            this.comments = comments;
        }

        @Override
        protected Void execute(String person) {
            comments.remove(person);
            return null;
        }
    }

    /** Identity's share with a text message to the leaver, sent from inside the transaction. */
    static final class CloseAccountAndText extends AllOrNothing<String, Void> {

        private final InMemoryTable<String, String> accounts;
        private final Architecture architecture;

        CloseAccountAndText(InMemoryTable<String, String> accounts, Architecture architecture) {
            this.accounts = accounts;
            this.architecture = architecture;
        }

        @Override
        protected Void execute(String person) {
            accounts.remove(person);
            architecture.remote("sms");
            return null;
        }
    }

    /** Two parts of one architecture, each with Anna's row in its table. */
    private record World(Architecture architecture, InMemoryTable<String, String> accounts, InMemoryTable<String, String> comments) {

        static World of(Architecture architecture) {
            World world = new World(
                    architecture,
                    new InMemoryTable<>(architecture.database("identity")),
                    new InMemoryTable<>(architecture.database("comments")));
            world.accounts.put(ANNA, "anna@example.com");
            world.comments.put(ANNA, "first!");
            return world;
        }
    }

    static Stream<Architecture> architectures() {
        return Stream.of(Architecture.monolith(), Architecture.microservices());
    }

    @Test
    @DisplayName("a monolith keeps every part in one database; services keep one each")
    void how_many_databases() {
        Architecture monolith = Architecture.monolith();
        Architecture services = Architecture.microservices();

        assertThat(monolith.database("identity")).isSameAs(monolith.database("comments"));
        assertThat(services.database("identity")).isNotSameAs(services.database("comments"));
        assertThat(services.database("identity")).isSameAs(services.database("identity"));
    }

    @Test
    @DisplayName("as a monolith, an AllOrNothing over two parts is one transaction: both go, or a failure takes back both")
    void across_parts_in_a_monolith() {
        World world = World.of(Architecture.monolith());
        LeaveAtOnce leave = new LeaveAtOnce(world.accounts, world.comments);

        world.architecture.database("identity").failBeforeCommit();
        assertThatThrownBy(() -> world.architecture.runner("identity").run(leave, ANNA)).isInstanceOf(InjectedFailure.class);
        assertThat(world.accounts.find(ANNA)).isPresent();
        assertThat(world.comments.find(ANNA)).isPresent();

        world.architecture.runner("identity").run(leave, ANNA);
        assertThat(world.accounts.find(ANNA)).isEmpty();
        assertThat(world.comments.find(ANNA)).isEmpty();
    }

    @Test
    @DisplayName("as services, the same AllOrNothing is a distributed transaction: refused, and nothing changes")
    void across_parts_as_services() {
        World world = World.of(Architecture.microservices());
        LeaveAtOnce leave = new LeaveAtOnce(world.accounts, world.comments);

        assertThatThrownBy(() -> world.architecture.runner("identity").run(leave, ANNA))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a write to comments while a transaction is open in identity");
        assertThat(world.accounts.find(ANNA)).isPresent();
        assertThat(world.comments.find(ANNA)).isPresent();
    }

    @ParameterizedTest(name = "as {0}")
    @MethodSource("architectures")
    @DisplayName("a saga, one AllOrNothing per part joined by an event, holds under both")
    void a_saga_holds_under_both(Architecture architecture) {
        World world = World.of(architecture);
        InMemoryBroker<String> broker = new InMemoryBroker<>(person -> person);
        InMemoryOutbox<String> identityOutbox = new InMemoryOutbox<>(architecture.database("identity"), broker);
        broker.subscribe(String.class, message ->
                architecture.runner("comments").run(new EraseComments(world.comments), message.payload()));

        architecture.runner("identity").run(new CloseAccount(world.accounts, identityOutbox), ANNA);
        assertThat(world.accounts.find(ANNA)).isEmpty();
        assertThat(world.comments.find(ANNA)).isPresent();

        broker.deliverAll();
        assertThat(world.comments.find(ANNA)).isEmpty();
    }

    @ParameterizedTest(name = "as {0}")
    @MethodSource("architectures")
    @DisplayName("a call out of the process inside a transaction is refused under both: a rollback cannot take it back")
    void a_call_out_inside_a_transaction(Architecture architecture) {
        World world = World.of(architecture);

        assertThatThrownBy(() -> architecture.runner("identity").run(new CloseAccountAndText(world.accounts, architecture), ANNA))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a call to sms while a transaction is open");
        assertThat(world.accounts.find(ANNA)).isPresent();

        architecture.remote("sms");
    }

    @Test
    @DisplayName("between the two: parts deployed as one service share a database, the rest have one each")
    void parts_sharing_a_service() {
        World together = World.of(Architecture.sharing(Set.of("identity", "comments")));
        together.architecture.runner("identity").run(new LeaveAtOnce(together.accounts, together.comments), ANNA);
        assertThat(together.accounts.find(ANNA)).isEmpty();
        assertThat(together.comments.find(ANNA)).isEmpty();

        World apart = World.of(Architecture.sharing(Set.of("comments", "memes")));
        assertThatThrownBy(() -> apart.architecture.runner("identity").run(new LeaveAtOnce(apart.accounts, apart.comments), ANNA))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("in comments+memes, the rest apart these are two databases");
        assertThat(apart.accounts.find(ANNA)).isPresent();
    }

    @Test
    @DisplayName("a part keeps its rows in one database, so it cannot be in two groups")
    void a_part_in_two_groups() {
        assertThatThrownBy(() -> Architecture.sharing(Set.of("identity", "comments"), Set.of("comments", "memes")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("comments is in two groups");
    }

    @Test
    @DisplayName("every arrangement of three parts, once each; the AllOrNothing over two of them holds only where they share")
    void every_arrangement() {
        List<String> holds = new ArrayList<>();
        List<String> all = new ArrayList<>();
        Architecture.everyArrangement("identity", "comments", "memes").forEach(architecture -> {
            all.add(architecture.toString());
            World world = World.of(architecture);
            try {
                architecture.runner("identity").run(new LeaveAtOnce(world.accounts, world.comments), ANNA);
                holds.add(architecture.toString());
            } catch (DistributedTransaction refused) {
                assertThat(world.accounts.find(ANNA)).isPresent();
            }
        });

        assertThat(all).containsExactlyInAnyOrder(
                "{identity} {comments} {memes}",
                "{identity, comments} {memes}",
                "{comments} {identity, memes}",
                "{identity} {comments, memes}",
                "{identity, comments, memes}");
        assertThat(holds).containsExactlyInAnyOrder("{identity, comments} {memes}", "{identity, comments, memes}");
    }

    @Test
    @DisplayName("the saga holds in every arrangement")
    void the_saga_holds_in_every_arrangement() {
        Architecture.everyArrangement("identity", "comments", "memes").forEach(this::a_saga_holds_under_both);
    }

    @Test
    @DisplayName("as services, a transaction opened in one part while another's is open is refused; as a monolith it joins")
    void a_transaction_inside_another() {
        Architecture services = Architecture.microservices();
        assertThatThrownBy(() -> services.database("identity").inTransaction(() ->
                services.database("comments").inTransaction(() -> "nested")))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a transaction opened in comments while a transaction is open in identity");

        Architecture monolith = Architecture.monolith();
        assertThat(monolith.database("identity").inTransaction(() ->
                monolith.database("comments").inTransaction(() -> "nested"))).isEqualTo("nested");
    }
}
