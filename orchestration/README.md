# orchestration

The orchestration layer of a service, as a library: the layer above the use cases that decides
what commits together. The plan and its verdicts are in the workspace `todo.md`.

```
domain → config → usecase → orchestration → application → infrastructure
```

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
kind the engine. `runOnce(messageId, …)` takes an `AllOrNothing` only: the `Inbox` note is taken in
the step's own transaction, so a second delivery of the message is skipped.

## Sibling modules

- `orchestration-test`: `FakeTransactions` (joins like the real engine, breaks on request),
  `InMemoryStore` (rolls back), `InMemoryOutbox`, `InMemoryBroker`, `InMemoryInbox`, and the contract
  tests `AllOrNothingContract`, `StepByStepContract`. Test scope only.
- `infrastructure-spring-transactions`: `SpringTransactions` on `TransactionTemplate`.
- `infrastructure-micronaut-transactions`: `MicronautTransactions` on `TransactionOperations`.
