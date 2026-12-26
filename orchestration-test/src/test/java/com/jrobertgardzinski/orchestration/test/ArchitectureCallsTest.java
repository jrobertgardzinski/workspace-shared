package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.orchestration.test.Architecture.CallFailed;
import com.jrobertgardzinski.orchestration.test.Architecture.DistributedTransaction;
import com.jrobertgardzinski.orchestration.test.Architecture.Link.Failure;
import com.jrobertgardzinski.orchestration.test.FakeTransactions.InjectedFailure;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Identity asks comments something and waits: a method call when they are one service, a network
 * call over a link when they are two.
 */
class ArchitectureCallsTest {

    private static final String ANNA = "anna";

    /** Comments, as identity's calls reach it: hide a person's comments, or count them. */
    private record Comments(Architecture architecture, InMemoryTable<String, String> rows) {

        static Comments in(Architecture architecture) {
            Comments comments = new Comments(architecture, new InMemoryTable<>(architecture.database("comments")));
            comments.rows.put(ANNA, "first!");
            return comments;
        }

        /** What comments does when asked to hide: one of its own scenarios, on its own runner. */
        String hide(String person) {
            return architecture.runner("comments").run(new Hide(rows), person);
        }

        boolean has(String person) {
            return architecture.runner("comments").run(new Has(rows), person);
        }
    }

    static final class Hide extends AllOrNothing<String, String> {

        private final InMemoryTable<String, String> rows;

        Hide(InMemoryTable<String, String> rows) {
            this.rows = rows;
        }

        @Override
        protected String execute(String person) {
            rows.remove(person);
            return "hidden";
        }
    }

    static final class Has extends ReadOnly<String, Boolean> {

        private final InMemoryTable<String, String> rows;

        Has(InMemoryTable<String, String> rows) {
            this.rows = rows;
        }

        @Override
        protected Boolean execute(String person) {
            return rows.find(person).isPresent();
        }
    }

    /** Identity's scenario: close the account, asking comments to hide on the way. */
    static final class CloseAndHide extends AllOrNothing<String, String> {

        private final Architecture architecture;
        private final InMemoryTable<String, String> accounts;
        private final Comments comments;

        CloseAndHide(Architecture architecture, InMemoryTable<String, String> accounts, Comments comments) {
            this.architecture = architecture;
            this.accounts = accounts;
            this.comments = comments;
        }

        @Override
        protected String execute(String person) {
            accounts.remove(person);
            return architecture.call("identity", "comments", () -> comments.hide(person));
        }
    }

    private static InMemoryTable<String, String> accountsIn(Architecture architecture) {
        InMemoryTable<String, String> accounts = new InMemoryTable<>(architecture.database("identity"));
        accounts.put(ANNA, "anna@example.com");
        return accounts;
    }

    @Test
    @DisplayName("one service: the call is a method call inside the caller's transaction, and a failure takes back both")
    void inside_one_service() {
        Architecture architecture = Architecture.sharing(Set.of("identity", "comments"));
        InMemoryTable<String, String> accounts = accountsIn(architecture);
        Comments comments = Comments.in(architecture);
        architecture.link("identity", "comments").down();

        architecture.database("identity").failBeforeCommit();
        assertThatThrownBy(() -> architecture.runner("identity").run(new CloseAndHide(architecture, accounts, comments), ANNA))
                .isInstanceOf(InjectedFailure.class);
        assertThat(accounts.find(ANNA)).isPresent();
        assertThat(comments.rows().find(ANNA)).isPresent();

        assertThat(architecture.runner("identity").run(new CloseAndHide(architecture, accounts, comments), ANNA)).isEqualTo("hidden");
        assertThat(comments.rows().find(ANNA)).isEmpty();
    }

    @Test
    @DisplayName("two services: a call that writes there inside the caller's transaction is a distributed transaction")
    void a_writing_call_inside_a_transaction() {
        Architecture architecture = Architecture.microservices();
        InMemoryTable<String, String> accounts = accountsIn(architecture);
        Comments comments = Comments.in(architecture);

        assertThatThrownBy(() -> architecture.runner("identity").run(new CloseAndHide(architecture, accounts, comments), ANNA))
                .isInstanceOf(DistributedTransaction.class)
                .hasMessageContaining("a transaction opened in comments while a transaction is open in identity");
        assertThat(accounts.find(ANNA)).isPresent();
        assertThat(comments.rows().find(ANNA)).isPresent();
    }

    @Test
    @DisplayName("two services: a reading call inside the caller's transaction is allowed, it has nothing to take back")
    void a_reading_call_inside_a_transaction() {
        Architecture architecture = Architecture.microservices();
        Comments comments = Comments.in(architecture);

        boolean answered = architecture.database("identity").inTransaction(() ->
                architecture.call("identity", "comments", () -> comments.has(ANNA)));

        assertThat(answered).isTrue();
    }

    @Test
    @DisplayName("two services: a refused call did nothing; a call whose answer was lost did everything, and the caller cannot tell which")
    void broken_links() {
        Architecture architecture = Architecture.microservices();
        Comments comments = Comments.in(architecture);

        architecture.link("identity", "comments").down();
        CallFailed refused = callHide(architecture, comments);
        assertThat(refused.failure()).isEqualTo(Failure.REFUSED);
        assertThat(comments.rows().find(ANNA)).isPresent();

        architecture.link("identity", "comments").up().failNext(Failure.ANSWER_LOST);
        CallFailed lost = callHide(architecture, comments);
        assertThat(lost.failure()).isEqualTo(Failure.ANSWER_LOST);
        assertThat(lost.getMessage()).isEqualTo(refused.getMessage());
        assertThat(comments.rows().find(ANNA)).isEmpty();

        assertThat(architecture.call("identity", "comments", () -> comments.has(ANNA))).isFalse();
    }

    @Test
    @DisplayName("an unreliable link answers, refuses or loses the answer, as its seed chooses")
    void an_unreliable_link() {
        Architecture architecture = Architecture.microservices();
        architecture.link("identity", "comments").unreliable(new Random(3));
        EnumSet<Failure> seen = EnumSet.noneOf(Failure.class);
        int answered = 0;
        for (int call = 0; call < 50; call++) {
            try {
                architecture.call("identity", "comments", () -> "ok");
                answered++;
            } catch (CallFailed failed) {
                seen.add(failed.failure());
            }
        }

        assertThat(answered).isPositive();
        assertThat(seen).containsExactlyInAnyOrder(Failure.REFUSED, Failure.ANSWER_LOST);
    }

    private static CallFailed callHide(Architecture architecture, Comments comments) {
        try {
            architecture.call("identity", "comments", () -> comments.hide(ANNA));
        } catch (CallFailed failed) {
            return failed;
        }
        throw new AssertionError("the call should have failed");
    }
}
