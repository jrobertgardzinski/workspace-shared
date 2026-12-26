package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.security.domain.entity.RejectedAuthentication;
import com.jrobertgardzinski.security.domain.vo.FailuresCount;
import com.jrobertgardzinski.security.domain.vo.LockoutSubject;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.domain.vo.RejectedAuthenticationDetails;
import com.jrobertgardzinski.security.domain.vo.RejectedAuthenticationId;

import java.time.LocalDateTime;
import java.util.function.Predicate;

/**
 * The application layer's own twin of the rejected-authentication register, kept in step with the
 * port after the lockout stopped being keyed by the source alone.
 *
 * <p>Both counts match on the same fields the domain says they should — the whole
 * {@link LockoutSubject} for the tight per-victim count, the {@link Source} alone for the ceiling
 * that catches spraying — so this twin cannot quietly disagree with the JDBC adapter and the
 * infrastructure twin about what "the same subject" means. Two implementations of one port drifting
 * on exactly that question is how a green test came to prove the wrong thing before.
 *
 * <p>It rolls back with the database it is given: its rows lie in an {@link InMemoryTable}. The id
 * sequence does not roll back, as a database sequence does not, so an id is never handed out twice.
 */
public final class FakeRejectedAuthenticationRepository implements RejectedAuthenticationRepository {

    private final InMemoryTable<RejectedAuthenticationId, RejectedAuthentication> records;
    private long sequence = 0;

    public FakeRejectedAuthenticationRepository(FakeTransactions database) {
        this.records = new InMemoryTable<>(database);
    }

    public FakeRejectedAuthenticationRepository() {
        this(new FakeTransactions());
    }

    @Override
    public RejectedAuthentication create(RejectedAuthenticationDetails details) {
        RejectedAuthentication record = new RejectedAuthentication(details, new RejectedAuthenticationId(++sequence));
        records.put(record.id(), record);
        return record;
    }

    @Override
    public FailuresCount countFailuresOnAccount(LockoutSubject subject, LocalDateTime since) {
        long count = records.all().stream()
                .map(RejectedAuthentication::details)
                .filter(details -> details.subject().equals(subject) && details.time().isAfter(since))
                .count();
        return new FailuresCount((int) count);
    }

    @Override
    public FailuresCount countFailuresFromSource(Source source, LocalDateTime since) {
        long count = records.all().stream()
                .map(RejectedAuthentication::details)
                .filter(details -> details.source().equals(source) && details.time().isAfter(since))
                .count();
        return new FailuresCount((int) count);
    }

    @Override
    public void removeAllFor(LockoutSubject subject) {
        // ONLY this pair, never the whole source: wiping everything an address ever did is what
        // made one known-good credential a reset button for every account behind it
        removeIf(record -> record.details().subject().equals(subject));
    }

    @Override
    public void removeAllFor(Source source) {
        removeIf(record -> record.details().subject().source().equals(source));
    }

    private void removeIf(Predicate<RejectedAuthentication> doomed) {
        records.all().stream().filter(doomed).forEach(record -> records.remove(record.id()));
    }
}
