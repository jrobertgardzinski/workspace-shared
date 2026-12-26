# orchestration

The orchestration layer of a service, as a library: the layer above the use cases that decides
what commits together. The plan and its verdicts are in the workspace `todo.md`.

```
domain → config → usecase → orchestration → application → infrastructure
```

## Packages

```
com.jrobertgardzinski.orchestration      what a scenario extends, and the one door
├── Orchestration                        sealed: the three kinds below, and no other
├── AllOrNothing, StepByStep, ReadOnly
├── OrchestrationRunner (+ Metrics)
├── transaction   Transactions, VersionConflict   the engine; Spring, Micronaut, JDBC implement it
├── once          Inbox                           what runOnce remembers about a message
└── listener      OrchestrationListener           how every run ended, for logs and metrics
```

The kinds and the runner share one package on purpose: `run` is package-private, so only the
runner calls it, and a sealed class's subclasses must sit in its own package. The sub-packages are
the ports infrastructure implements; their code needs nothing from the kinds.

## Three kinds

| Kind | Promise | What the kind's `final run` does around `execute` |
|---|---|---|
| `AllOrNothing` | the whole scenario is one transaction | opens it; runs it again on a `VersionConflict`, three times at most |
| `StepByStep` | every step commits alone; the scenario answers for its own consistency | nothing: the steps go through `Transactions` themselves |
| `ReadOnly` | writes nothing | opens a read-only transaction |

The kind keeps its promise itself: a scenario writes only `execute`, and `run` is `final`. `run` is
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
kind the engine. `runOnce(messageId, …)` runs an `AllOrNothing` a message asked for, once per
message: the `Inbox` note is taken in the step's own transaction, so a second delivery is skipped.
`runOnceOrElse(…)` does the same and, when the step fails, runs the one that settles the message the
other way.

## Sibling modules

- `orchestration-test`, test scope only, in three packages:
  - `database`: `FakeTransactions` (joins like the real engine, breaks on request) and
    `InMemoryTable` (rolls back with it);
  - `messaging`: `InMemoryOutbox`, `InMemoryBroker` (a queue the test delivers by hand),
    `InMemoryInbox`;
  - `contract`: `AllOrNothingContract` and `StepByStepContract`, which a scenario's test extends.
- `infrastructure-spring-transactions`: `SpringTransactions` on `TransactionTemplate`.
- `infrastructure-micronaut-transactions`: `MicronautTransactions` on `TransactionOperations`.
- `infrastructure-jdbc-transactions`: `JdbcTransactions` on plain JDBC, for a service with no
  transaction engine (Helidon SE); its `dataSource()` hands adapters the open transaction's connection.
