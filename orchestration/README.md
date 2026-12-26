# orchestration

The orchestration layer of a service, as a library: the layer above the use cases that decides
what commits together. The plan and its verdicts are in the workspace `todo.md`.

```
domain → config → usecase → orchestration → application → infrastructure
```

## Packages

```
com.jrobertgardzinski.orchestration      what a scenario extends, and the one door
├── Orchestration                        sealed: the four kinds below, and no other
├── AllOrNothing, StepByStep, ResumableSteps, ReadOnly
├── OrchestrationRunner (+ Metrics)
├── transaction   Transactions, VersionConflict   the engine; Spring, Micronaut, JDBC implement it
├── once          Inbox, Progress                 what runOnce remembers about a message
└── listener      OrchestrationListener           how every run ended, for logs and metrics
```

The kinds and the runner share one package on purpose: `run` is package-private, so only the
runner calls it, and a sealed class's subclasses must sit in its own package. The sub-packages are
the ports infrastructure implements; their code needs nothing from the kinds.

## Four kinds

| Kind | Promise | What the kind's `final run` does around `execute` |
|---|---|---|
| `AllOrNothing` | the whole scenario is one transaction | opens it; runs it again on a `VersionConflict`, three times at most |
| `StepByStep` | every step commits alone; the scenario answers for its own consistency | nothing: the steps go through `Transactions` themselves |
| `ResumableSteps` | every step commits alone, and the scenario lists them, each with its compensation | nothing; its own `execute` takes the standing steps back when one cannot go on |
| `ReadOnly` | writes nothing | opens a read-only transaction |

The kind keeps its promise itself: a scenario writes only `execute` (a `ResumableSteps` only
`steps()`), and `run` is `final`. `run` is
package-private, so only `OrchestrationRunner` calls it, and the runner hands it the `Transactions`
engine as an argument, so the scenario never holds the engine. `execute` is protected, so only the
kind calls it (the compiler holds both lines).
It takes one argument; a scenario that needs several nests an `Input` record, the twin of its nested
`Result`:

```java
public final class RequestPasswordReset
        extends AllOrNothing<RequestPasswordReset.Input, RequestPasswordReset.Result> {

    public record Input(
            Supplier<Email> email,
            Supplier<IpAddress> ipAddress) {
    }

    public sealed interface Result { … }

    @Override
    protected Result execute(Input input) { … }
}

// application
return runner.run(
        requestPasswordReset,
        new RequestPasswordReset.Input(
                () -> Email.of(email),
                () -> IpAddress.of(ipAddress)));
```

## The runner

It measures every run for the `OrchestrationListener` (name, kind, time, result) and hands the
kind the engine. `runOnce(messageId, …)` runs what a message asked for, once per message:

- an `AllOrNothing`: the `Inbox` note is taken in the step's own transaction, so a second delivery
  of the message is skipped;
- a `ResumableSteps` (steps that commit one by one, listed with their compensations): the message
  is the process, and its `Progress` moves in every step's own transaction, so a second delivery
  goes on from the first step that did not commit, and is skipped once the process finished.

## ResumableSteps

```java
final class PublishInSteps extends ResumableSteps<String> {

    PublishInSteps(Transactions transactions, Progress progress) {
        super(transactions, progress);
    }

    @Override
    protected List<Step<String>> steps() {
        return List.of(reserveTitle, saveMeme, putInFeed);   // each: execute + compensate
    }
}

// infrastructure, the Kafka consumer
runner.runOnce(message.id(), publishInSteps, message.payload());
```

A step that cannot go on throws `CannotContinue` (checked): its transaction rolls back and the
standing steps are compensated, the last one first, each in a transaction of its own; the answer is
`Ending.Undone`. Any other exception is a crash, and the next delivery goes on where it stopped. The
database work of every step lands exactly once; an effect beyond the database (a request, an upload)
can still run twice and has to be idempotent. Run by `runner.run` instead, the same scenario has no
memory: it still takes itself back, but a crash is left to a clean-up.

## Sibling modules

- `orchestration-test`: `FakeTransactions` (joins like the real engine, breaks on request),
  `InMemoryTable` (rolls back), `InMemoryOutbox`, `InMemoryBroker`, `InMemoryInbox`,
  `InMemoryProgress`, and the contract
  tests `AllOrNothingContract`, `StepByStepContract`. Test scope only.
  `Architecture` says which part keeps its rows in which database: `Architecture.monolith()` gives every part
  one, `Architecture.microservices()` one each, `Architecture.sharing(Set.of("memes", "comments"))` anything
  between (two bounded contexts in one service, the rest apart), and
  `Architecture.everyArrangement("identity", "memes", "comments")` every grouping of the named parts. It refuses what one transaction cannot take back (a write
  or a transaction in one database while another's transaction is open, a call out of the process
  while any is open) with `Architecture.DistributedTransaction`, so the same scenarios run under both
  tell an `AllOrNothing` that only a monolith can keep from a saga that holds under both.
  The parts talk both ways the arrangement decides: `architecture.call(from, to, work)` is a method call
  inside one service and a network call between two, over a `Link` a test breaks (`down()`,
  `failNext(REFUSED | ANSWER_LOST)`, `unreliable(seed)`); a write in another service's database
  inside the caller's transaction is refused, a read is not. Asynchronously an `InMemoryOutbox`
  hands committed events to a `Broker`: `InMemoryBroker`, moved by hand, or `AnyBroker`, known only
  by its contract (`Delivery` at least / at most / exactly once, `Order` total / per key / none),
  whose seeded adversary does everything the contract allows. Test against the weakest contract
  you accept, over many seeds; the broker chosen later has only to keep it.
- `infrastructure-spring-transactions`: `SpringTransactions` on `TransactionTemplate`.
- `infrastructure-micronaut-transactions`: `MicronautTransactions` on `TransactionOperations`.
- `infrastructure-jdbc-transactions`: `JdbcTransactions` on plain JDBC, for a service with no
  transaction engine (Helidon SE); its `dataSource()` hands adapters the open transaction's connection.
