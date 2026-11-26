# orchestration

The orchestration layer of a service, as a library: the layer above the use cases that decides
what commits together. The plan and its verdicts are in the workspace `todo.md`.

```
domain → config → usecase → orchestration → application → infrastructure
```

## Three kinds

| Kind | Promise | What the runner does around it |
|---|---|---|
| `AllOrNothing` | the whole scenario is one transaction | opens it; runs it again on a `VersionConflict` |
| `StepByStep` | every step commits alone; the scenario answers for its own consistency | nothing: the steps go through `Transactions` themselves |
| `ReadOnly` | writes nothing | opens a read-only transaction |

`execute` is protected, so only `OrchestrationRunner` calls it (and the compiler holds that line).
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

## The runner's links

Outermost first: metrics (`OrchestrationListener`), retry on `VersionConflict`, the transaction, and,
for `runOnce(messageId, …)` only, the `Inbox` that skips a message's step the second time.

## Sibling modules

- `orchestration-test`: `FakeTransactions` (joins like the real engine, breaks on request),
  `InMemoryStore` (rolls back), `InMemoryOutbox`, `InMemoryBroker`, `InMemoryInbox`, and the contract
  tests `AllOrNothingContract`, `StepByStepContract`. Test scope only.
- `infrastructure-spring-transactions`: `SpringTransactions` on `TransactionTemplate`.
- `infrastructure-micronaut-transactions`: `MicronautTransactions` on `TransactionOperations`.
