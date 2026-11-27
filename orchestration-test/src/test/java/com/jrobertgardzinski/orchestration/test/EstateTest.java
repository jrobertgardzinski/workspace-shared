package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.Estate.DistributedTransaction;
import com.jrobertgardzinski.orchestration.test.FakeTransactions.InjectedFailure;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One person leaving two parts, identity and comments, written two ways: as one
 * {@code AllOrNothing} over both, and as a saga of two, one per part, joined by an event. The same
 * code under both estates: the first is honest only as a monolith, the second as either.
 */
class EstateTest {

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
        private final Estate estate;

        CloseAccountAndText(InMemoryTable<String, String> accounts, Estate estate) {
            this.accounts = accounts;
            this.estate = estate;
        }

        @Override
        protected Void execute(String person) {
            accounts.remove(person);
            estate.remote("sms");
            return null;
        }
    }

    /** Two parts of one estate, each with Anna's row in its table. */
    private record World(Estate estate, InMemoryTable<String, String> accounts, InMemoryTable<String, String> comments) {

        static World of(Estate estate) {
            World world = new World(
                    estate,
                    new InMemoryTable<>(estate.database("identity")),
                    new InMemoryTable<>(estate.database("comments")));
            world.accounts.put(ANNA, "anna@example.com");
            world.comments.put(ANNA, "first!");
            return world;
        }
    }

    static Stream<Estate> estates() {
        return Stream.of(Estate.monolith(), Estate.microservices());
    }

    @Test
    @DisplayName("a monolith keeps every part in one database; services keep one each")
    void how_many_databases() {
        Estate monolith = Estate.monolith();
        Estate services = Estate.microservices();

        assertThat(monolith.database("identity")).isSameAs(monolith.database("comments"));
        assertThat(services.database("identity")).isNotSameAs(services.database("comments"));
        assertThat(services.database("identity")).isSameAs(services.database("identity"));
    }

    @Test
    @DisplayName("as a monolith, an AllOrNothing over two parts is one transaction: both go, or a failure takes back both")
    void across_parts_in_a_monolith() {
        World world = World.of(Estate.monolith());
        LeaveAtOnce leave = new LeaveAtOnce(world.accounts, world.comments);

        world.estate.database("identity").failBeforeCommit();
        assertThatThrownBy(() -> world.estate.runner("identity").run(leave, ANNA)).isInstanceOf(InjectedFailure.class);
        assertThat(world.accounts.find(ANNA)).isPresent();
        assertThat(world.comments.find(ANNA)).isPresent();

        world.estate.runner("identity").run(leave, ANNA);
        assertThat(world.accounts.find(ANNA)).isEmpty();
        assertThat(world.comments.find(ANNA)).isEmpty();
    }

    @Test
    @DisplayName("as services, the same AllOrNothing is a distributed transaction: refused, and nothing changes")
    void across_parts_as_services() {
        World world = World.of(Estate.microservices());
        LeaveAtOnce leave = new LeaveAtOnce(world.accounts, world.comments);

        assertThatThrownBy(() -> world.estate.runner("identity").run(leave, ANNA))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a write to comments while a transaction is open in identity");
        assertThat(world.accounts.find(ANNA)).isPresent();
        assertThat(world.comments.find(ANNA)).isPresent();
    }

    @ParameterizedTest(name = "as {0}")
    @MethodSource("estates")
    @DisplayName("a saga, one AllOrNothing per part joined by an event, holds under both")
    void a_saga_holds_under_both(Estate estate) {
        World world = World.of(estate);
        InMemoryBroker<String> broker = new InMemoryBroker<>(person -> person);
        InMemoryOutbox<String> identityOutbox = new InMemoryOutbox<>(estate.database("identity"), broker);
        broker.subscribe(String.class, message ->
                estate.runner("comments").run(new EraseComments(world.comments), message.payload()));

        estate.runner("identity").run(new CloseAccount(world.accounts, identityOutbox), ANNA);
        assertThat(world.accounts.find(ANNA)).isEmpty();
        assertThat(world.comments.find(ANNA)).isPresent();

        broker.deliverAll();
        assertThat(world.comments.find(ANNA)).isEmpty();
    }

    @ParameterizedTest(name = "as {0}")
    @MethodSource("estates")
    @DisplayName("a call out of the process inside a transaction is refused under both: a rollback cannot take it back")
    void a_call_out_inside_a_transaction(Estate estate) {
        World world = World.of(estate);

        assertThatThrownBy(() -> estate.runner("identity").run(new CloseAccountAndText(world.accounts, estate), ANNA))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a call to sms while a transaction is open");
        assertThat(world.accounts.find(ANNA)).isPresent();

        estate.remote("sms");
    }

    @Test
    @DisplayName("as services, a transaction opened in one part while another's is open is refused; as a monolith it joins")
    void a_transaction_inside_another() {
        Estate services = Estate.microservices();
        assertThatThrownBy(() -> services.database("identity").inTransaction(() ->
                services.database("comments").inTransaction(() -> "nested")))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a transaction opened in comments while a transaction is open in identity");

        Estate monolith = Estate.monolith();
        assertThat(monolith.database("identity").inTransaction(() ->
                monolith.database("comments").inTransaction(() -> "nested"))).isEqualTo("nested");
    }
}
